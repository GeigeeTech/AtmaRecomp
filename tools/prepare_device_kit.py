#!/usr/bin/env python3
"""Prepare the Android build kit from the pinned open-source tools and FF6 host archives."""

import argparse
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.request
import zipfile


ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "build"
RELEASE = "https://github.com/bhuiyah/ff7-recomp-android/releases/download/v2.0.10/FF7Recomp-2.0.10.apk"
RELEASE_SHA256 = "166ed9623e9472ebaf5272312d39a2f4f21c0302cfd2c2d5ecd35b77a8d39000"
TOOL_LIBS = ("libllvm.so", "libpyrun.so", "libpython3.14.so", "libcapstone.so")
LIFT_SCRIPTS = ("build_on_device.py", "run_lift.py", "gen_extents.py", "ff6_rebase.py", "ff6_atma_manifest.py")
PCRECOMP_TOOLS = {
    "pe": ("pe_analyze.py", "stdcall_argc.py"),
    "disasm": ("disasm32.py",),
    "lift": ("lift32.py", "simd32.py"),
}
# Second lifts for devices where Android already uses 0x10000000 (ART's Java heap). They go in the
# gap between FF6.exe's end (0x01E14000) and 0x02000000: the game needs FF6.exe's range free
# anyway, and the lowest ART heap start seen is 0x02000000, which also covers 0x04000000.
DLL_FALLBACKS = {"msvcp120_": 0x01E20000, "ftgl_": 0x01EA0000}


def fallback_catalog(module, base):
    old = module["image_base"]
    delta = base - old

    def moved(address):
        # Each DLL occupies less than 1 MiB. Ignore out-of-image targets from discovery.
        return address + delta if old <= address < old + 0x100000 else address

    functions = []
    for fn in module["functions"]:
        functions.append(dict(fn, address=moved(fn["address"]), end=moved(fn["end"]),
                              calls_to=[moved(a) for a in fn["calls_to"]],
                              jump_targets=[moved(a) for a in fn["jump_targets"]],
                              blocks=[[moved(s), moved(e), [moved(a) for a in successors], exits]
                                      for s, e, successors, exits in fn["blocks"]]))
    return dict(module, image_base=base, code_start=moved(module["code_start"]),
                code_end=moved(module["code_end"]), functions=functions)


def digest(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def release_apk(path):
    if not path.is_file():
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(".download")
        try:
            with urllib.request.urlopen(RELEASE, timeout=45) as source, tmp.open("wb") as dest:
                shutil.copyfileobj(source, dest)
            if digest(tmp) != RELEASE_SHA256:
                raise ValueError("Android toolchain release checksum mismatch")
            tmp.replace(path)
        finally:
            tmp.unlink(missing_ok=True)
    if digest(path) != RELEASE_SHA256:
        raise ValueError(f"Invalid Android toolchain release: {path}")
    return zipfile.ZipFile(path)


def build_archives(sdk):
    suffix = ".exe" if os.name == "nt" else ""
    cmake_bin = sdk / "cmake/3.31.6/bin"
    cmake = cmake_bin / ("cmake" + suffix)
    build = BUILD / "device-kit-native"
    toolchain = sdk / "ndk/28.2.13676358/build/cmake/android.toolchain.cmake"
    subprocess.run([cmake, "-S", ROOT / "android/app/src/main/cpp", "-B", build, "-G", "Ninja",
                    f"-DCMAKE_MAKE_PROGRAM={cmake_bin / ('ninja' + suffix)}",
                    f"-DCMAKE_TOOLCHAIN_FILE={toolchain}", "-DANDROID_ABI=arm64-v8a",
                    "-DANDROID_PLATFORM=android-29", "-DCMAKE_BUILD_TYPE=Release", "-DFF6_DESKTOP_LIFT=OFF"], check=True)
    subprocess.run([cmake, "--build", build, "--target", "ff6engine", "--parallel", "8"], check=True)
    return build / "libff6engine.a", build / "gl4es/lib/libGL.a"


def package(apk, output, archives):
    assets = output / "assets"
    libs = output / "jniLibs/arm64-v8a"
    assets.mkdir(parents=True, exist_ok=True)
    libs.mkdir(parents=True, exist_ok=True)
    for name in TOOL_LIBS:
        (libs / name).write_bytes(apk.read("lib/arm64-v8a/" + name))

    compile_key = hashlib.sha256((libs / "libllvm.so").read_bytes())
    lift_key = hashlib.sha256(RELEASE_SHA256.encode())
    path = assets / "ff6-device-kit.zip"
    pcrecomp = ROOT / "external/pcrecomp"
    with zipfile.ZipFile(io.BytesIO(apk.read("assets/kit.zip"))) as upstream, \
            zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as kit:
        def add(name, data, key=None):
            entry = zipfile.ZipInfo(name)
            entry.compress_type = zipfile.ZIP_DEFLATED
            kit.writestr(entry, data)
            if key is not None:
                key.update(name.encode() + b"\0" + hashlib.sha256(data).digest())

        for name in upstream.namelist():
            if not name.endswith("/") and name.startswith(("clang/", "sysroot/", "py/", "lift/site/")):
                key = compile_key if name.startswith(("clang/", "sysroot/")) else lift_key
                add(name, upstream.read(name), key)
        # build_on_device.py drives the build but is in neither key: editing it rebuilds nothing.
        # Its compiler options name the objects folder, and its LIFT_FORMAT goes into each module's
        # lift stamp, so only a change to those redoes the compile or the lift.
        for name in LIFT_SCRIPTS:
            data = (ROOT / "tools" / name).read_bytes()
            add("lift/tools/" + name, data, None if name == "build_on_device.py" else lift_key)
        for subdir, files in PCRECOMP_TOOLS.items():
            for name in files:
                source = pcrecomp / "tools" / subdir / name
                add(f"lift/pcrecomp/tools/{subdir}/{name}", source.read_bytes(), lift_key)
        config = ROOT / "config"
        for prefix in ("", "msvcp120_", "ftgl_"):
            for name in ("exclude.txt", "hooks.txt", "overrides.txt"):
                source = config / (prefix + name)
                if source.is_file():
                    add("lift/config/" + source.name, source.read_bytes(), lift_key)
        # The source catalog keeps the function and block addresses for all three Steam binaries.
        # Split the catalogs in the kit so the device can read one module at a time.
        with gzip.open(config / "catalog.json.gz", "rt", encoding="utf-8") as source:
            catalog = json.load(source)
        dlls = catalog.pop("dlls")
        for prefix, module in (("", catalog), ("msvcp120_", dlls["msvcp120.dll"]), ("ftgl_", dlls["ftgl.dll"])):
            data = json.dumps(module, separators=(",", ":")).encode()
            add(f"lift/config/{prefix}catalog.json.gz", gzip.compress(data, compresslevel=6, mtime=0), lift_key)
            if prefix in DLL_FALLBACKS:
                # The alternate lift has its own stamp. Preserve cached preferred-address lifts.
                base = DLL_FALLBACKS[prefix]
                alt = f"lift/config/fallback_{prefix}"
                data = json.dumps(fallback_catalog(module, base), separators=(",", ":")).encode()
                add(f"{alt}catalog.json.gz", gzip.compress(data, compresslevel=6, mtime=0))
                add(f"{alt}base", f"0x{base:08X}".encode("ascii"))
                for name in ("exclude.txt", "hooks.txt", "overrides.txt"):
                    source = config / (prefix + name)
                    if source.is_file():
                        delta = base - module["image_base"]
                        lines = []
                        for line in source.read_text(encoding="utf-8").splitlines():
                            parts = line.split("#", 1)[0].split(None, 1)
                            if parts:
                                lines.append(f"{int(parts[0], 16) + delta:08X} " + " ".join(parts[1:]))
                        add(alt + name, "\n".join(lines).encode())
        for source in sorted((pcrecomp / "runtime/recomp32").glob("*.h")):
            add("include/" + source.name, source.read_bytes(), compile_key)
        add("include/portable_guest.h", (ROOT / "src/host/portable_guest.h").read_bytes(), compile_key)
        # Only the shifted build includes it, and names its objects by this file's digest.
        add("include/guest_shift.h", (ROOT / "src/host/guest_shift.h").read_bytes())
        for source in archives:
            add("rt/" + source.name, source.read_bytes())
        add("compile.version", compile_key.hexdigest().encode())
        add("lift.version", lift_key.hexdigest().encode())
        add("toolchain-source.txt", (f"{RELEASE}\nSHA-256 {RELEASE_SHA256}\n"
                                     "https://github.com/bhuiyah/ff7-recomp-android/tree/v2.0.10\n"
                                     "LLVM (Apache-2.0 with LLVM exceptions), CPython (PSF), "
                                     "Capstone (BSD-3-Clause), pefile (MIT).\n").encode())
    (assets / "ff6-device-kit.version").write_text(digest(path), encoding="ascii")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain-apk", type=Path, default=BUILD / "toolchain/android-toolchain.zip")
    args = parser.parse_args()
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        parser.error("Set ANDROID_HOME to the Android SDK folder")
    BUILD.mkdir(exist_ok=True)
    with release_apk(args.toolchain_apk) as apk:
        archives = build_archives(Path(sdk))
        with tempfile.TemporaryDirectory(dir=BUILD) as stage:
            package(apk, Path(stage), archives)
            shutil.copytree(stage, BUILD / "device-kit", dirs_exist_ok=True)


if __name__ == "__main__":
    main()
