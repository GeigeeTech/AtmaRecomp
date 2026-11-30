#!/usr/bin/env python3
"""M0 exit test: compile every generated file (gen/recomp_*.c) for aarch64-linux-android with the
NDK's clang and the flags the real build uses (FF7Recomp cmake/ff7core.cmake), in parallel.

  compile_check.py [--jobs N] [--limit N] [--ndk DIR] [--api N]

Objects go to build/compile_check/ (gitignored); errors to analysis/compile_check.log.
"""
import argparse
import concurrent.futures as cf
import os
import subprocess
import sys
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--jobs", type=int, default=os.cpu_count() or 4)
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--api", type=int, default=29)
    ap.add_argument("--ndk", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk",
                                                  "ndk", "28.2.13676358"))
    a = ap.parse_args()
    clang = os.path.join(a.ndk, "toolchains", "llvm", "prebuilt", "windows-x86_64", "bin", "clang.exe")
    gen = os.path.join(ROOT, "gen")
    out = os.path.join(ROOT, "build", "compile_check")
    log = os.path.join(ROOT, "analysis", "compile_check.log")
    os.makedirs(out, exist_ok=True)
    os.makedirs(os.path.dirname(log), exist_ok=True)
    files = sorted(f for f in os.listdir(gen) if f.startswith("recomp_") and f.endswith(".c"))
    if a.limit:
        files = files[:a.limit]
    flags = [f"--target=aarch64-linux-android{a.api}", "-c", "-O1", "-w", "-fno-strict-aliasing",
             "-ffp-contract=off", "-fPIC", "-DRECOMP_FLAT_MEMORY", "-DRECOMP_STRICT_ICALL",
             "-I", os.path.join(ROOT, "external", "pcrecomp", "runtime", "recomp32"), "-I", gen,
             "-include", os.path.join(ROOT, "src", "host", "portable_guest.h")]

    def one(name):
        t = time.time()
        p = subprocess.run([clang, *flags, os.path.join(gen, name), "-o",
                            os.path.join(out, name[:-2] + ".o")], capture_output=True, text=True)
        return name, p.returncode == 0, time.time() - t, p.stderr

    t0 = time.time()
    with cf.ThreadPoolExecutor(a.jobs) as ex:
        res = list(ex.map(one, files))
    fails = [r for r in res if not r[1]]
    with open(log, "w", encoding="utf-8") as fh:
        for name, _, _, err in fails:
            fh.write(f"=== {name}\n{err}\n")
    slow = sorted(res, key=lambda r: -r[2])[:3]
    objs = sum(os.path.getsize(os.path.join(out, r[0][:-2] + ".o")) for r in res if r[1])
    print(f"files: {len(res)}  ok: {len(res) - len(fails)}  failed: {len(fails)}  wall: {time.time() - t0:.0f}s"
          f"  objects: {objs / 1e6:.0f} MB  slowest: {', '.join(f'{n} {s:.0f}s' for n, _, s, _ in slow)}")
    for name, _, _, err in fails[:3]:
        print(f"--- {name}\n" + "\n".join(err.splitlines()[:6]))
    sys.exit(1 if fails else 0)


if __name__ == "__main__":
    main()
