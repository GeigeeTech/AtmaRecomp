#!/usr/bin/env python3
"""Write config/exclude.txt: catalog "alias" entries that are only switch case labels.

pcrecomp's discovery keeps every jump-table target it finds as an entry of kind "alias" (a label
inside another function's body). run_lift lifts each entry as a complete function: every block
reachable from it. In FF6.exe one 217 KB interpreter-style function (0x005DC9C6-0x00612F43,
1,151 blocks) has hundreds of case labels, and each became a 5.4 MB copy of the whole function:
~1.8 GB of the first lift's 2.48 GB of C (docs/NOTES.md, 2026-11-30).

The containing function already reaches those labels: lift32 turns its `jmp [table]` into a C
switch over the known targets. An alias is excluded when ALL of these hold:
  - it is a block of some other catalogued function (that function reaches it internally);
  - no function calls it (it is in no catalog function's calls_to);
  - no pointer to it is stored outside executable sections (not a function pointer / vtable slot);
  - no relocated pointer to it sits inside an instruction (`push offset X`, `mov r, offset X`:
    a callback); pointers in .text outside any instruction are jump-table entries;
  - every catalog function with a direct jump to it also contains it as one of its blocks
    (a cross-function tail jump would need the entry).
A "start" entry is excluded as a false start when the prologue scan matched bytes inside another
function's instructions: it begins inside an instruction of every catalogued block around it, and
nothing reaches it (no call, no jump or fall-through from another function, no stored or
relocated pointer). Its lift decodes a few junk instructions until it falls back into the real
instruction stream, then copies the whole function it landed in: seven of them were 5.6 MB copies
of the interpreter above, a quarter of the device build's compile time.

An excluded entry is lifted as a stub that stops with RECOMP_UNIMPL("excluded: not code"), so a
wrong exclusion fails loudly with its address instead of misbehaving.

  ff6_exclusions.py <FF6.exe> <catalog.json[.gz]> [config/exclude.txt]
"""
import bisect
import gzip
import json
import os
import struct
import sys
from collections import defaultdict

from capstone import CS_ARCH_X86, CS_MODE_32, Cs

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def image_pointers(exe):
    """(targets stored in non-executable sections, [(location, target)] of relocs in executable ones,
    read(va, n): the image's bytes at va)."""
    d = open(exe, "rb").read()
    u16 = lambda o: struct.unpack_from("<H", d, o)[0]
    u32 = lambda o: struct.unpack_from("<I", d, o)[0]
    pe = u32(0x3C)
    nsec, osz, opt = u16(pe + 6), u16(pe + 20), pe + 24
    base = u32(opt + 28)
    secs = []
    for i in range(nsec):
        o = opt + osz + 40 * i
        vs, va, rs, ra = struct.unpack_from("<IIII", d, o + 8)
        secs.append((va, max(vs, rs), ra, rs, bool(u32(o + 36) & 0x20000000)))

    def sec(rva):
        for s in secs:
            if s[0] <= rva < s[0] + s[1]:
                return s

    stored = set()
    for va, _sz, ra, rs, ex in secs:
        if not ex:
            blob = d[ra:ra + rs]
            stored.update(struct.unpack_from(f"<{len(blob) // 4}I", blob[:len(blob) // 4 * 4]))
    in_code = []
    rrva, rsize = struct.unpack_from("<II", d, opt + 96 + 8 * 5)
    s = sec(rrva)
    p = rrva - s[0] + s[2]
    end = p + rsize
    while p < end:
        page, block = struct.unpack_from("<II", d, p)
        if block < 8:
            break
        for k in range((block - 8) // 2):
            e = u16(p + 8 + 2 * k)
            if e >> 12 != 3:
                continue
            rva = page + (e & 0xFFF)
            s2 = sec(rva)
            if s2 and s2[4] and rva - s2[0] < s2[3]:
                in_code.append((base + rva, u32(rva - s2[0] + s2[2])))
        p += block

    def read(va, n):
        s = sec(va - base)
        off = va - base - s[0]
        return d[s[2] + off:s[2] + min(off + n, s[3])]
    return stored, in_code, read


def main(exe, catalog, out=os.path.join(ROOT, "config", "exclude.txt")):
    fs = json.load(gzip.open(catalog, "rt") if catalog.endswith(".gz") else open(catalog))["functions"]
    called, owners = set(), defaultdict(list)
    jumpers = defaultdict(list)
    reached = defaultdict(set)          # block successors: who jumps or falls through to an address
    blockstarts, intervals = {}, []
    for f in fs:
        called.update(f["calls_to"])
        bs = set()
        for b in f["blocks"]:
            bs.add(b[0])
            owners[b[0]].append(f["address"])
            intervals.append((b[0], b[1]))
            for t in b[2]:
                reached[t].add(f["address"])
        blockstarts[f["address"]] = bs
        for t in f["jump_targets"]:
            jumpers[t].append(f["address"])
    intervals = sorted(set(intervals))
    starts = [a for a, _ in intervals]
    longest = max(e - s for s, e in intervals)

    def inside_instruction_stream(loc):
        i = bisect.bisect_right(starts, loc) - 1
        return i >= 0 and intervals[i][0] <= loc < intervals[i][1]

    stored, code_relocs, read = image_pointers(exe)
    callback = {t for loc, t in code_relocs if inside_instruction_stream(loc)}
    md = Cs(CS_ARCH_X86, CS_MODE_32)

    def mid_instruction(a):
        """Whether a lies inside an instruction of every catalogued block that spans it (and some
        block does)."""
        around = []
        i = bisect.bisect_left(starts, a) - 1
        while i >= 0 and starts[i] > a - longest:
            s, e = intervals[i]
            if s < a < e:
                around.append((s, e))
            i -= 1
        return bool(around) and all(a not in {x[0] for x in md.disasm_lite(read(s, e - s), s)} for s, e in around)

    rows = []
    kept = defaultdict(int)
    for f in fs:
        a = f["address"]
        if f["entry_kind"] == "start":
            if a in called or a in stored or a in callback or reached[a] - {a} \
                    or any(j != a for j in jumpers.get(a, [])) or not mid_instruction(a):
                continue
            host = next(o for s, e in intervals[:bisect.bisect_left(starts, a)][::-1] if s < a < e
                        for o in owners[s] if o != a)
            rows.append((a, f"false start inside an instruction of sub_{host:08X}", len(f["blocks"])))
            continue
        if f["entry_kind"] != "alias":
            continue
        others = [o for o in owners.get(a, []) if o != a]
        if not others:
            kept["not inside another function"] += 1; continue
        if a in called:
            kept["called"] += 1; continue
        if a in stored:
            kept["data pointer"] += 1; continue
        if a in callback:
            kept["pointer in an instruction"] += 1; continue
        js = [j for j in jumpers.get(a, []) if j != a]
        if not all(a in blockstarts[j] for j in js):
            kept["cross-function jump"] += 1; continue
        rows.append((a, f"case label inside sub_{min(others):08X}", len(f["blocks"])))

    with open(out, "w", encoding="utf-8") as fh:
        fh.write("# Generated by tools/ff6_exclusions.py: switch case labels lifted inside their function,\n"
                 "# and false starts inside another function's instructions.\n")
        fh.write("# VA  reason\n")
        for a, reason, nb in sorted(rows):
            fh.write(f"{a:08X} {reason} ({nb} reachable blocks)\n")
    false = sum(1 for _, reason, _ in rows if reason.startswith("false"))
    big = sum(1 for _, _, nb in rows if nb > 800)
    print(f"excluded: {len(rows) - false} aliases and {false} false starts ({big} with > 800 reachable blocks);"
          f" kept aliases: {dict(kept)}; -> {out}")


if __name__ == "__main__":
    main(*sys.argv[1:4])
