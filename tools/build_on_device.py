#!/usr/bin/env python3
"""Lift the verified Steam files and link the game inside FF6Recomp's private Android storage."""

from concurrent.futures import ThreadPoolExecutor, as_completed
import fcntl
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
from threading import Event
from time import monotonic

from ff6_atma_manifest import patch_manifest
from ff6_rebase import main as rebase
from run_lift import cmd_lift


MODULES = {
    "FF6.exe": ("", "235bc6bfaa4950c3fb2e8c1ab70509fd6258e359"),
    "msvcp120.dll": ("msvcp120_", "efd1e306c1092c17f6944cc6bf9a1bfad4d14613"),
    "ftgl.dll": ("ftgl_", "554c35d5d7f28f391704e4582ad2ec85710e21d7"),
}
# These two backend passes dominate Clang's time on FF6's largest lifted functions.
# Keep -O1 for the remaining passes and use the regular Release flags for the host engine.
COMPILE_OPTIONS = ("--target=aarch64-none-linux-android29", "-DRECOMP_FLAT_MEMORY", "-DRECOMP_STRICT_ICALL",
                   "-fdata-sections", "-ffunction-sections", "-funwind-tables", "-fstack-protector-strong",
                   "-D_FORTIFY_SOURCE=2", "-fPIC", "-O1", "-mllvm", "-disable-machine-cse", "-mllvm",
                   "-disable-cgp", "-w", "-fno-strict-aliasing", "-ffp-contract=off")
children = set()
stopping = Event()


def key(*items):
    return hashlib.sha256("\n".join(items).encode()).hexdigest()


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
            if child.wait():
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
            if manifest["code_writes"]:
                content = json.dumps(manifest, sort_keys=True)
                manifests.mkdir(exist_ok=True)
                path = manifests / (key(content) + ".json")
                if not path.is_file():
                    publish(path, content)
                output.append(path)
    return output


def lift(game, cfg, work, variants, version, report, on_source):
    sources = []
    for name, (prefix, sha1) in MODULES.items():
        exe = game / name
        patches = variants if not prefix else ()
        module_key = key(version, sha1, *(p.stem for p in patches))
        directory = work / (prefix or "ff6")
        directory.mkdir(exist_ok=True)
        gen = directory / "gen"
        stamp = directory / "lifted"
        if read(stamp) != module_key or not (gen / (prefix + "recomp_dispatch.c")).is_file():
            report(f"Lifting {name}…")
            if name == "ftgl.dll":
                rebased = directory / "ftgl.dll"
                rebase(exe, 0x10100000, rebased)
                exe = rebased
            catalog = cfg / f"{prefix}catalog.json.gz"
            cmd_lift(str(exe), str(catalog), str(gen), prefix=prefix,
                     manifests=[str(path) for path in patches], chunk_bytes=4 << 20,
                     on_source=on_source)
            stats = json.loads(read(gen / (prefix + "lift_stats.json")))
            if stats["lift_failures"]:
                raise RuntimeError(f"Could not lift {name}. See the build log for the failed functions.")
            publish(stamp, module_key)
        sources.extend(sorted(gen.glob(prefix + "recomp_*.c")))
    return sources


def objects_dir(kit, work):
    # One folder per compiler and options: a kit that changes neither keeps its objects.
    return work / "obj" / key(read(kit / "compile.version"), *COMPILE_OPTIONS)


def build_objects(kit, llvm, game, work, variants, report):
    objects = objects_dir(kit, work)
    objects.mkdir(parents=True, exist_ok=True)
    base = [llvm, "clang", f"--sysroot={kit / 'sysroot'}", f"-resource-dir={kit / 'clang'}",
            f"-I{kit / 'include'}", "-include", kit / "include/portable_guest.h", *COMPILE_OPTIONS]

    def compile_one(source, obj):
        tmp = obj.with_suffix(f".{os.getpid()}.tmp")
        try:
            run([*base, f"-I{source.parent}", "-c", source, "-o", tmp])
            tmp.replace(obj)
        finally:
            tmp.unlink(missing_ok=True)

    jobs = {}
    with ThreadPoolExecutor(max_workers=min(4, os.cpu_count() or 1)) as executor:
        def enqueue(path):
            source = Path(path)
            if source in jobs:
                return
            obj = objects / (source.stem + ".o")
            jobs[source] = (executor.submit(compile_one, source, obj)
                            if not obj.is_file() or obj.stat().st_mtime_ns < source.stat().st_mtime_ns else None)

        try:
            # The lifter publishes complete C files after writing the module's declarations.
            sources = lift(game, kit / "lift/config", work, variants, read(kit / "lift.version"), report, enqueue)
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


def link(kit, native, objects, output):
    sysroot = kit / "sysroot"
    libs = sysroot / "usr/lib/aarch64-linux-android"
    api = libs / "29"
    builtins = kit / "clang/lib/linux/libclang_rt.builtins-aarch64-android.a"
    run([native / "libllvm.so", "ld.lld", "--threads=1", "-shared", "-m", "aarch64linux", "--no-undefined",
         "--hash-style=gnu", "--eh-frame-hdr", "--build-id=sha1", "--exclude-libs", "libGL.a",
         "-z", "relro", "-z", "now", "-z", "max-page-size=16384", "-soname", "libff6game.so",
         f"--sysroot={sysroot}", f"-L{api}", f"-L{libs}", api / "crtbegin_so.o", *objects,
         "--whole-archive", kit / "rt/libff6engine.a", "--no-whole-archive", kit / "rt/libGL.a",
         native / "libSDL2.so", "-landroid", "-llog", "-laaudio", "-lm", "-ldl", "-lc", builtins,
         api / "crtend_so.o", "-o", output])


def build(kit, native, game, work, profile):
    started = monotonic()

    def report(message):
        publish(work / "progress", message)
        print(f"[{monotonic() - started:.1f}s] {message}", flush=True)

    report("Verifying game files…")
    game = game.resolve()
    print(f"Using Steam folder {game}", flush=True)
    for filename, (_, expected) in MODULES.items():
        path = game / filename
        if path.resolve().parent != game:
            raise ValueError(f"{filename} must be a file in the selected Steam folder")
        if not path.is_file() or digest(path, "sha1") != expected:
            raise ValueError(f"{filename} must match the supported 2015 Steam release")
    selected = patch_variants(game, profile, work)
    # Keep previously lifted variants when switching presets. The game's profile still decides
    # which patches apply. A new code patch re-lifts FF6 and reuses identical C chunks.
    known = sorted((work / "variants").glob("*.json"))
    version = key(kit.name, digest(native / "libSDL2.so"), *(path.stem for path in known))
    output = work / f"libff6game-{version}.so"
    if not output.is_file():
        compiled = build_objects(kit, native / "libllvm.so", game, work, known, report)
        report("Linking game…")
        temp = output.with_suffix(f".{os.getpid()}.tmp")
        try:
            link(kit, native, compiled, temp)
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
        except Exception as error:
            publish(work / "error", str(error))
            raise


if __name__ == "__main__":
    main()
