#!/usr/bin/env python3
"""Lift the verified Steam files and link the game inside FF6Recomp's private Android storage."""

from collections import deque
from concurrent.futures import ThreadPoolExecutor, as_completed
import fcntl
import hashlib
import heapq
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
from threading import Condition, Event, Lock, Thread
from time import monotonic

from ff6_atma_manifest import patch_manifest
from ff6_rebase import main as rebase


MODULES = {
    "FF6.exe": ("", "235bc6bfaa4950c3fb2e8c1ab70509fd6258e359"),
    "msvcp120.dll": ("msvcp120_", "efd1e306c1092c17f6944cc6bf9a1bfad4d14613"),
    "ftgl.dll": ("ftgl_", "554c35d5d7f28f391704e4582ad2ec85710e21d7"),
}
# The only changes to FF6.exe's code the build lifts: Atma Weapon's code patches, by the SHA-256
# of their code writes (code_key). An exe patch's code becomes native code in the game, so a
# patch from anywhere else (an imported file, a swapped download) is never lifted: its code bytes
# match no lifted variant and do nothing. Data-only patches have no code writes and need no entry.
ALLOWED_CODE_WRITES = {
    "7ca2aaa9c82b1d1a5330ebdd3a4d96b35656ab587253c3a32f242c597c9c8f19": "Defilter.dif",
    "9b83ef295e7fd4f3a650cd07f4ee5aae9e9181cd1eafa68780cbfec63682b75c": "DEFILTER_SANEUI.dif",
    "a16d569503ce16c47461b7bcb9ed6f6cec591b18f5d5c15368627a8f53db279c": "AUTORUNSPRINTSHOES.dif",
}
# Machine CSE and CodeGenPrepare dominate Clang's time on FF6's largest lifted functions, and the
# two instruction schedulers take a tenth of the rest with little benefit on out-of-order cores.
# Keep -O1 for the remaining passes and use the regular Release flags for the host engine.
COMPILE_OPTIONS = ("--target=aarch64-none-linux-android29", "-DRECOMP_FLAT_MEMORY", "-DRECOMP_STRICT_ICALL",
                   "-fdata-sections", "-ffunction-sections", "-funwind-tables", "-fstack-protector-strong",
                   "-D_FORTIFY_SOURCE=2", "-fPIC", "-O1", "-mllvm", "-disable-machine-cse", "-mllvm",
                   "-disable-cgp", "-mllvm", "-enable-misched=false", "-mllvm", "-enable-post-misched=false",
                   "-w", "-fno-strict-aliasing", "-ffp-contract=off")
# Android already uses addresses the game needs in this app's process (the launcher says so,
# DeviceBuild.shifted): the same lifted C compiled with guest memory at 64 GiB (guest_shift.h).
SHIFTED = os.environ.get("FF6_GUEST_SHIFT") == "1"
# Each module's C files end about every CHUNK_BYTES (run_lift.py file_plan), the unit lifted and
# compiled at once: small enough that slower cores do not hold up the end of the build.
CHUNK_BYTES = 3 << 20
# The kit leaves this script out of its cache keys (tools/prepare_device_kit.py). Raise LIFT_FORMAT
# when a change here alters the lifted C, e.g. the lifter's arguments or the ftgl.dll rebase.
LIFT_FORMAT = "1"
RUN_LIFT = Path(__file__).with_name("run_lift.py")
AVAILABLE_MEMORY_RESERVE = 512 << 20
AVAILABLE_MEMORY_PER_WORKER = 640 << 20
WORKER_KILLED = 75  # DeviceBuild.WORKER_KILLED
children = set()
lift_servers = set()
stopping = Event()


class BuildWorkerKilled(RuntimeError):
    """A build child was killed by the OS. The launcher can try again with one worker."""


def key(*items):
    return hashlib.sha256("\n".join(items).encode()).hexdigest()


def code_key(code_writes):
    return hashlib.sha256(json.dumps(code_writes, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def allowed_variant(path):
    try:
        return code_key(json.loads(read(path))["code_writes"]) in ALLOWED_CODE_WRITES
    except (OSError, ValueError, KeyError, TypeError):
        return False


def digest(path, algorithm="sha256"):
    with path.open("rb") as source:
        return hashlib.file_digest(source, algorithm).hexdigest()


def read(path):
    return path.read_text(encoding="utf-8").strip() if path.is_file() else ""


def publish(path, value):
    temp = path.with_suffix(path.suffix + f".{os.getpid()}.tmp")
    temp.write_text(value, encoding="utf-8")
    temp.replace(path)


def terminate(signal_number, frame):
    stopping.set()
    for child in children.copy():
        child.kill()
    for server in lift_servers.copy():
        try:
            os.killpg(server.pid, signal.SIGKILL)   # its forked workers too
        except OSError:
            pass
    if signal_number is not None:
        raise SystemExit(130)


def run(args):
    if stopping.is_set():
        raise InterruptedError("Build canceled")
    with subprocess.Popen(args) as child:
        children.add(child)
        try:
            if stopping.is_set():
                child.kill()
            status = child.wait()
            if status in (-signal.SIGKILL, 128 + signal.SIGKILL):
                raise BuildWorkerKilled(f"Android stopped {args[1]} while building. Available memory may be low.")
            if status:
                raise RuntimeError(f"{args[1]} failed while building {Path(args[-1]).name}")
        finally:
            children.discard(child)


def patch_variants(game, profile, work):
    if not profile:
        return []
    base = None
    output = []
    manifests = work / "variants"
    for line in read(Path(profile)).splitlines():
        if line.startswith("exe_patch "):
            if base is None:
                base = (game / "FF6.exe").read_bytes()
            manifest = patch_manifest(base, line[len("exe_patch "):])
            if manifest["code_writes"] and code_key(manifest["code_writes"]) not in ALLOWED_CODE_WRITES:
                print(f"Refused {manifest['patch']}: it changes the game's code and is not a known "
                      "Atma Weapon code patch", flush=True)
                continue
            if manifest["code_writes"]:
                content = json.dumps(manifest, sort_keys=True)
                manifests.mkdir(exist_ok=True)
                path = manifests / (key(content) + ".json")
                if not path.is_file():
                    publish(path, content)
                output.append(path)
    return output


class Slots:
    """The build's CPU slots, shared by lift workers and compiles: as many as job_limit says, read
    again as the build goes. Files waiting to be lifted go first, the largest first: every
    compile needs a lifted file, and the lift is the longer part."""

    def __init__(self, work):
        self.work = work
        self.cond = Condition()
        self.running = 0
        self.lifts = []
        self.order = 0
        self.next_memory_check = 0
        self.memory_limit = None

    def limit(self):
        now = monotonic()
        if now >= self.next_memory_check:
            self.next_memory_check = now + 1
            available = available_memory()
            if available is not None:
                extra = max(0, (available - AVAILABLE_MEMORY_RESERVE) // AVAILABLE_MEMORY_PER_WORKER)
                self.memory_limit = max(1, self.running + extra)
        requested = job_limit(self.work)
        return min(requested, self.memory_limit) if self.memory_limit is not None else requested

    def budget(self):
        with self.cond:
            return self.limit()

    def add(self, server, costs):
        with self.cond:
            for k, cost in enumerate(costs):
                heapq.heappush(self.lifts, (-cost, self.order, k, server))
                self.order += 1
            self._pump()

    def pump(self):
        with self.cond:
            self._pump()

    def _pump(self):
        limit = self.limit()
        while self.lifts and self.running < limit and not stopping.is_set():
            _, _, k, server = heapq.heappop(self.lifts)
            self.running += 1
            server.send(f"lift {k}")
        self.cond.notify_all()

    def take(self):
        with self.cond:
            while not stopping.is_set() and (self.lifts or self.running >= self.limit()):
                self.cond.wait(1)
            if stopping.is_set():
                raise InterruptedError("Build canceled")
            self.running += 1

    def give(self):
        with self.cond:
            self.running -= 1
            self._pump()


class LiftServer:
    """run_lift.py serve for one module: it loads the module once and lifts each file the build
    hands it in a worker of its own."""

    def __init__(self, name, prefix, gen, args, slots, on_source, changed):
        self.name, self.prefix, self.gen, self.slots = name, prefix, gen, slots
        self.total = self.left = None
        self.error = None
        self.killed = False
        self.finished = self.exited = False
        self.lock = Lock()
        self.process = subprocess.Popen([str(arg) for arg in args], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        text=True, bufsize=1, start_new_session=True)
        lift_servers.add(self.process)
        Thread(target=self.read, args=(on_source, changed), daemon=True).start()

    def send(self, line):
        with self.lock:
            try:
                self.process.stdin.write(line + "\n")
                self.process.stdin.flush()
            except OSError as error:
                self.error = self.error or f"stopped taking work ({error})"

    def read(self, on_source, changed):
        try:
            for line in self.process.stdout:
                if line.startswith("@plan "):
                    costs = [int(word) for word in line.split()[2:]]
                    self.total = self.left = len(costs)
                    if costs:
                        self.slots.add(self, costs)
                    else:
                        self.send("finish")
                elif line.startswith("@done "):
                    self.left -= 1
                    self.slots.give()
                    on_source(self.gen / f"{self.prefix}recomp_{int(line.split()[1]):04d}.c")
                    if not self.left:
                        self.send("finish")
                elif line.startswith("@fail "):
                    self.killed |= line.strip().endswith(f"worker ended with signal {signal.SIGKILL}")
                    self.error = self.error or line[6:].strip()
                elif line.startswith("@finished"):
                    self.finished = True
                else:
                    print(line, end="", flush=True)
                changed.set()
        except Exception as error:  # noqa: BLE001
            self.error = self.error or repr(error)
        finally:
            self.killed |= self.process.wait() == -signal.SIGKILL
            lift_servers.discard(self.process)
            self.exited = True
            changed.set()


def lift_modules(cfg):
    for name, (prefix, sha1) in MODULES.items():
        yield name, prefix, sha1, 0x10100000 if name == "ftgl.dll" else None, ()
        if prefix:
            fallback = "fallback_" + prefix
            base = int(read(cfg / (fallback + "base")), 0)
            inputs = ("base", "catalog.json.gz", "exclude.txt", "hooks.txt", "overrides.txt")
            stamp = tuple(digest(path) for kind in inputs if (path := cfg / (fallback + kind)).is_file())
            yield name, fallback, sha1, base, stamp


def lift(game, cfg, work, variants, version, native, slots, report, on_source):
    """Lift every module and address variant with an outdated stamp, then return their C files."""
    pending = deque()
    active = []
    changed = Event()
    modules = list(lift_modules(cfg))
    try:
        for name, prefix, sha1, base, fallback_stamp in modules:
            exe = game / name
            patches = variants if not prefix else ()
            module_key = key(version, LIFT_FORMAT, str(CHUNK_BYTES), sha1, *fallback_stamp,
                             *(p.stem for p in patches))
            directory = work / (prefix or "ff6")
            directory.mkdir(exist_ok=True)
            gen = directory / "gen"
            stamp = directory / "lifted"
            if fallback_stamp:
                gen.mkdir(exist_ok=True)
                layout = gen / (prefix + "recomp_layout.c")
                source = f"#include <stdint.h>\nconst uint32_t {prefix}image_base = 0x{base:08X}u;"
                if read(layout) != source:
                    publish(layout, source + "\n")
            if read(stamp) == module_key and (gen / (prefix + "recomp_dispatch.c")).is_file():
                continue
            reference = exe if fallback_stamp else None
            if reference and name == "ftgl.dll":
                reference = directory / "reference.dll"
                rebase(exe, 0x10100000, reference)
            if base is not None:
                rebased = directory / name
                rebase(exe, base, rebased)
                exe = rebased
            args = [native / "libpyrun.so", "-u", "-B", RUN_LIFT, "serve", exe, cfg / f"{prefix}catalog.json.gz", gen,
                    "--chunk-bytes", CHUNK_BYTES]
            if prefix:
                args += ["--prefix", prefix]
            if reference:
                args += ["--reference-exe", reference]
            if patches:
                args += ["--manifests", ",".join(str(path) for path in patches)]
            label = f"{name} fallback" if fallback_stamp else name
            pending.append((label, prefix, gen, args, stamp, module_key))

        finished_parts = 0
        last_progress = None
        while pending or active:
            if stopping.is_set():
                raise InterruptedError("Build canceled")
            for server, stamp, module_key in active[:]:
                if server.killed:
                    raise BuildWorkerKilled(f"Android stopped translation of {server.name}. Available memory may be low.")
                if server.error or server.exited and not server.finished:
                    raise RuntimeError(f"Could not lift {server.name}: {server.error or 'the lifter stopped'}."
                                       " See the build log.")
                if server.exited:
                    stats = json.loads(read(server.gen / (server.prefix + "lift_stats.json")))
                    if stats["lift_failures"]:
                        raise RuntimeError(f"Could not lift {server.name}. See the build log for the failed functions.")
                    publish(stamp, module_key)
                    finished_parts += server.total
                    active.remove((server, stamp, module_key))
            # Each server retains a decoded catalog in memory in addition to its workers.
            catalog_limit = max(1, slots.budget() // 2)
            while pending and len(active) < catalog_limit:
                label, prefix, gen, args, stamp, module_key = pending.popleft()
                server = LiftServer(label, prefix, gen, args, slots, on_source, changed)
                active.append((server, stamp, module_key))
            if active:
                servers = [server for server, _, _ in active]
                what = "FF6.exe" if any(server.name == "FF6.exe" for server in servers) else \
                    " and ".join(server.name for server in servers)
                message = f"Translating {what}…"
                if all(server.total is not None for server in servers):
                    total = finished_parts + sum(server.total for server in servers)
                    message = f"Translating {what} ({total - sum(server.left for server in servers)}/{total})"
                if message != last_progress:
                    report(message)
                    last_progress = message
                slots.pump()
                changed.wait(1)
                changed.clear()
    except BaseException:
        terminate(None, None)
        raise
    sources = []
    for _, prefix, _, _, _ in modules:
        sources.extend(sorted((work / (prefix or "ff6") / "gen").glob(prefix + "recomp_*.c")))
    return sources


def job_limit(work):
    if os.environ.get("FF6_BUILD_SERIAL") == "1":
        return 1
    try:
        wanted = int(read(work / "jobs"))
    except (OSError, ValueError):
        wanted = 1
    return max(1, min(os.process_cpu_count() or 1, wanted))


def available_memory():
    try:
        with open("/proc/meminfo", encoding="ascii") as info:
            for line in info:
                if line.startswith("MemAvailable:"):
                    return int(line.split()[1]) << 10
    except (OSError, ValueError):
        pass
    return None


def compile_options():
    if SHIFTED:
        return tuple(option for option in COMPILE_OPTIONS if option != "-DRECOMP_FLAT_MEMORY")
    return COMPILE_OPTIONS


def objects_dir(kit, work):
    # One folder per compiler and options: a kit that changes neither keeps its objects.
    shift = (digest(kit / "include/guest_shift.h"),) if SHIFTED else ()
    return work / "obj" / key(read(kit / "compile.version"), *compile_options(), *shift)


def build_objects(kit, native, game, work, variants, report):
    objects = objects_dir(kit, work)
    objects.mkdir(parents=True, exist_ok=True)
    base = [native / "libllvm.so", "clang", f"--sysroot={kit / 'sysroot'}", f"-resource-dir={kit / 'clang'}",
            f"-I{kit / 'include'}", "-include", kit / "include/portable_guest.h",
            *(("-include", kit / "include/guest_shift.h") if SHIFTED else ()), *compile_options()]
    slots = Slots(work)
    # Lifted files wait here, and each free slot compiles the largest of them. Taken in the order
    # the lifter finished them, msvcp120's largest files (estimated at a third of their real C)
    # once came last and kept four cores busy for 18 s after the rest had finished.
    waiting, waiting_lock = [], Lock()

    def compile_largest():
        slots.take()
        try:
            with waiting_lock:
                _, source, obj = heapq.heappop(waiting)
            tmp = obj.with_suffix(f".{os.getpid()}.tmp")
            try:
                run([*base, f"-I{source.parent}", "-c", source, "-o", tmp])
                tmp.replace(obj)
            finally:
                tmp.unlink(missing_ok=True)
        finally:
            slots.give()

    jobs = {}
    with ThreadPoolExecutor(max_workers=os.process_cpu_count() or 1) as executor:
        def enqueue(path):
            source = Path(path)
            if source in jobs or stopping.is_set():
                return
            obj = objects / (source.stem + ".o")
            if obj.is_file() and obj.stat().st_mtime_ns >= source.stat().st_mtime_ns:
                jobs[source] = None
                return
            with waiting_lock:
                heapq.heappush(waiting, (-source.stat().st_size, source, obj))
            jobs[source] = executor.submit(compile_largest)

        try:
            # The lifter publishes complete C files after writing the module's declarations.
            sources = lift(game, kit / "lift/config", work, variants, read(kit / "lift.version"), native, slots,
                           report, enqueue)
            for source in sorted(sources, key=lambda path: path.stat().st_size, reverse=True):
                enqueue(source)
            pending = [job for job in jobs.values() if job is not None]
            done = len(sources) - len(pending)
            report(f"Compiling game ({done}/{len(sources)})")
            for done, result in enumerate(as_completed(pending), done + 1):
                result.result()
                report(f"Compiling game ({done}/{len(sources)})")
        except BaseException:
            terminate(None, None)
            raise
    return [objects / (source.stem + ".o") for source in sources]


def link(kit, native, objects, output, threads):
    sysroot = kit / "sysroot"
    libs = sysroot / "usr/lib/aarch64-linux-android"
    api = libs / "29"
    builtins = kit / "clang/lib/linux/libclang_rt.builtins-aarch64-android.a"
    run([native / "libllvm.so", "ld.lld", f"--threads={threads}", "-shared", "-m", "aarch64linux", "--no-undefined",
         "--hash-style=gnu", "--eh-frame-hdr", "--build-id=sha1", "--exclude-libs", "libGL.a",
         "-z", "relro", "-z", "now", "-z", "max-page-size=16384", "-soname", "libff6game.so",
         f"--sysroot={sysroot}", f"-L{api}", f"-L{libs}", api / "crtbegin_so.o", *objects,
         "--whole-archive", kit / "rt/libff6engine.a", "--no-whole-archive", kit / "rt/libGL.a",
         native / "libSDL2.so", "-landroid", "-llog", "-laaudio", "-lm", "-ldl", "-lc", builtins,
         api / "crtend_so.o", "-o", output])


def build(kit, native, game, work, profile):
    started = monotonic()

    reporting = Lock()

    def report(message):
        with reporting:   # the lift servers' threads report too
            publish(work / "progress", message)
            print(f"[{monotonic() - started:.1f}s] {message}", flush=True)

    report("Verifying game files…")
    game = game.resolve()
    print(f"Using Steam folder {game}", flush=True)
    if SHIFTED:
        print("Shifted build: guest memory at 64 GiB, because Android uses the game's own addresses", flush=True)
    for filename, (_, expected) in MODULES.items():
        path = game / filename
        if path.resolve().parent != game:
            raise ValueError(f"{filename} must be a file in the selected Steam folder")
        if not path.is_file() or digest(path, "sha1") != expected:
            raise ValueError(f"{filename} must match the supported 2015 Steam release")
    selected = patch_variants(game, profile, work)
    # Keep previously lifted variants when switching presets. The game's profile still decides
    # which patches apply. A new code patch re-lifts FF6 and reuses identical C chunks.
    known = sorted(path for path in (work / "variants").glob("*.json") if allowed_variant(path))
    version = key(kit.name, digest(native / "libSDL2.so"), *(path.stem for path in known),
                  *(("shifted",) if SHIFTED else ()))
    output = work / f"libff6game-{version}.so"
    if not output.is_file():
        print(f"Build worker limit: {Slots(work).limit()} (CPU and memory budget)", flush=True)
        compiled = build_objects(kit, native, game, work, known, report)
        report("Linking game…")
        temp = output.with_suffix(f".{os.getpid()}.tmp")
        try:
            link(kit, native, compiled, temp, Slots(work).limit())
            temp.chmod(0o400)
            temp.replace(output)
        finally:
            temp.unlink(missing_ok=True)
    publish(work / "result", output.name)
    print(f"[{monotonic() - started:.1f}s] Game ready ({len(selected)} selected executable code patches)", flush=True)
    for previous in work.glob("libff6game-*.so"):
        if previous != output:
            previous.unlink(missing_ok=True)
    # Objects from another compiler or option set (about 450 MB each) are never linked again.
    current = objects_dir(kit, work)
    for previous in (work / "obj").glob("*"):
        if previous != current:
            try:
                shutil.rmtree(previous)
            except OSError as error:
                print(f"Could not remove old objects {previous.name}: {error}", flush=True)


def main():
    kit, native, game, work = map(Path, sys.argv[1:5])
    profile = sys.argv[5]
    signal.signal(signal.SIGTERM, terminate)
    work.mkdir(parents=True, exist_ok=True)
    with (work / "lock").open("ab") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise SystemExit("Another game build is running") from None
        try:
            build(kit, native, game, work, profile)
        except BuildWorkerKilled as error:
            publish(work / "error", str(error))
            print(error, flush=True)
            raise SystemExit(WORKER_KILLED) from None
        except Exception as error:
            publish(work / "error", str(error))
            raise


if __name__ == "__main__":
    main()
