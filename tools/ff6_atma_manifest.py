#!/usr/bin/env python3
"""Atma Weapon's code patches to ff6.exe -> patch manifests for run_lift.py lift --manifests.

Atma Weapon patches the game's exe in place: `.dif` files (dif_patcher.py: lines
"FILEOFFSET: OLD NEW" in hex, IDA's format) and `.ips` files (ips.py). A recompiled exe does not
run its x86 bytes, so:
  - writes to data sections (.rdata, .data) need nothing at build time: the game process applies
    them to the mapped image (src/host/ff6_mods.c) and the lifted code reads that memory;
  - writes to .text change instructions: each becomes a lifted VARIANT of the code it replaces,
    chosen at run time by comparing the bytes in guest memory (RECOMP_CODE_MATCH). One lift holds
    the variants of every known patch, so enabling or disabling one needs no rebuild.

This writes one manifest per patch with its .text writes as FFNx-style "code_writes" (VAs), the
format run_lift.py's manifest_patches reads:
  {"patch": name, "code_writes": [{"offset": "0x...", "bytes": "..", "kind": "atma_code"}],
   "data_bytes": N}
Every patch is checked against the exe first: an OLD byte that does not match means the patch
was made for another build of FF6.exe, and the patch is refused.

  ff6_atma_manifest.py <FF6.exe> <out dir> <patch.dif|patch.ips>...

The manifests hold the patches' bytes (third-party mod data): keep them in analysis/.
"""
import json
import os
import struct
import sys


def read_dif(path):
    """IDA .dif: 'OFFSET: OLD NEW' per byte (optional header lines are skipped)."""
    out = []
    for line in open(path, encoding="latin-1"):
        line = line.strip()
        if ":" not in line:
            continue
        off, rest = line.split(":", 1)
        b = rest.split()
        try:
            if len(b) == 2:
                out.append((int(off, 16), int(b[0], 16), int(b[1], 16)))
        except ValueError:
            continue                                   # a header line ("This difference file ...")
    return out


def read_ips(path):
    """IPS: records (24-bit offset, 16-bit size, data) or RLE (size 0, 16-bit count, byte)."""
    d = open(path, "rb").read()
    if d[:5] != b"PATCH":
        raise ValueError(path + ": not an IPS patch")
    i, out = 5, []
    while d[i:i + 3] != b"EOF":
        off = int.from_bytes(d[i:i + 3], "big")
        n = int.from_bytes(d[i + 3:i + 5], "big")
        i += 5
        if n == 0:
            count, val = int.from_bytes(d[i:i + 2], "big"), d[i + 2]
            i += 3
            out += [(off + k, None, val) for k in range(count)]
        else:
            out += [(off + k, None, d[i + k]) for k in range(n)]
            i += n
    return out


def read_patch(path):
    return read_dif(path) if path.lower().endswith(".dif") else read_ips(path)


def sections(exe_bytes):
    u16 = lambda o: struct.unpack_from("<H", exe_bytes, o)[0]
    u32 = lambda o: struct.unpack_from("<I", exe_bytes, o)[0]
    pe = u32(0x3C)
    nsec, osz, opt = u16(pe + 6), u16(pe + 20), pe + 24
    base = u32(opt + 28)
    out = []
    for i in range(nsec):
        o = opt + osz + 40 * i
        name = exe_bytes[o:o + 8].rstrip(b"\0").decode()
        vs, va, rs, ra = struct.unpack_from("<IIII", exe_bytes, o + 8)
        out.append((name, va, rs, ra, u32(o + 36)))
    return base, out


def patch_manifest(data, path):
    name = os.path.basename(path)
    writes = read_patch(path)
    bad = [off for off, old, _ in writes if off < 0 or off >= len(data)
           or (old is not None and data[off] != old)]
    if bad:
        raise ValueError(f"{name}: {len(bad)} bytes do not match FF6.exe (first at 0x{bad[0]:X})")
    base, secs = sections(data)
    code, ndata = {}, 0
    for off, _old, new in writes:
        sec = next((s for s in secs if s[3] <= off < s[3] + s[2]), None)
        if sec is None:
            continue
        va = base + sec[1] + off - sec[3]
        if sec[4] & 0x20000000:                         # IMAGE_SCN_MEM_EXECUTE
            code[va] = new
        else:
            ndata += 1
    runs = []
    for va in sorted(code):
        if runs and va == runs[-1][0] + len(runs[-1][1]):
            runs[-1][1].append(code[va])
        else:
            runs.append((va, [code[va]]))
    return {"patch": name, "data_bytes": ndata,
            "code_writes": [{"offset": "0x%08X" % va, "bytes": bytes(b).hex(), "kind": "atma_code"}
                            for va, b in runs]}


def main(exe, outdir, patches):
    with open(exe, "rb") as source:
        data = source.read()
    os.makedirs(outdir, exist_ok=True)
    for p in patches:
        name = os.path.basename(p)
        try:
            manifest = patch_manifest(data, p)
        except ValueError as error:
            print(f"[!] {error}: refused")
            continue
        out = os.path.join(outdir, os.path.splitext(name)[0] + ".json")
        with open(out, "w") as dest:
            json.dump(manifest, dest, indent=1)
        count = len(manifest["code_writes"])
        print(f"[*] {name}: {count} code runs, {manifest['data_bytes']} data bytes -> {out}")


if __name__ == "__main__":
    if len(sys.argv) < 4:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2], sys.argv[3:])
