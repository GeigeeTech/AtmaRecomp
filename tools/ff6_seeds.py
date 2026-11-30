#!/usr/bin/env python3
"""Function-discovery seeds for FF6.exe (2015 Steam, x86-32), for run_lift.py catalog.

FF6.exe keeps its base relocations, so every absolute pointer the program holds is listed.
A pointer that lives in a DATA section and points into .text is almost always a function
entry: a C++ vtable slot (493 RTTI classes), a function-pointer table, a C++ EH unwind
funclet or SEH filter/handler. Those entries are seeds; pcrecomp's own call-target and
prologue scans find the rest. Pointers stored in .text (switch jump tables, `push offset`)
are NOT seeds: jump-table targets are case labels inside a function.

  ff6_seeds.py <FF6.exe> <seeds.json>

Output holds addresses only (no game bytes).
"""
import json
import struct
import sys


def main(exe, out, mode=None):
    # mode "--all-pointers": for a DLL whose read-only data is merged into .text (msvcp120.dll),
    # pointers stored in .text are not only jump tables but vtables and the CRT's initializer
    # tables, which cannot be told apart from code reliably (data there also decodes as bogus
    # code). Every relocated code pointer is seeded; the jump-table targets among them are case
    # labels that tools/ff6_exclusions.py then excludes. (In FF6.exe .text holds only code and
    # jump tables, and .rdata is its own section.)
    all_pointers = mode == "--all-pointers"

    d = open(exe, "rb").read()
    u16 = lambda o: struct.unpack_from("<H", d, o)[0]
    u32 = lambda o: struct.unpack_from("<I", d, o)[0]
    pe = u32(0x3C)
    nsec, osz, opt = u16(pe + 6), u16(pe + 20), pe + 24
    base, entry = u32(opt + 28), u32(opt + 16)
    secs = []
    for i in range(nsec):
        o = opt + osz + 40 * i
        name = d[o:o + 8].rstrip(b"\0").decode()
        vs, va, rs, ra = struct.unpack_from("<IIII", d, o + 8)
        ch = u32(o + 36)
        secs.append((name, va, max(vs, rs), ra, rs, ch))

    def sec_of(rva):
        for s in secs:
            if s[1] <= rva < s[1] + s[2]:
                return s
        return None

    def file_off(rva):
        s = sec_of(rva)
        if s and rva - s[1] < s[4]:
            return rva - s[1] + s[3]
        return None

    text = [s for s in secs if s[5] & 0x20000000]          # IMAGE_SCN_MEM_EXECUTE
    lo = min(base + s[1] for s in text)
    hi = max(base + s[1] + s[2] for s in text)

    reloc_rva, reloc_size = struct.unpack_from("<II", d, opt + 96 + 8 * 5)
    p, end = file_off(reloc_rva), file_off(reloc_rva) + reloc_size
    seeds, from_text, total, data_in_text = set(), 0, 0, 0
    while p < end:
        page, block = struct.unpack_from("<II", d, p)
        if block < 8:
            break
        for k in range((block - 8) // 2):
            e = u16(p + 8 + 2 * k)
            if e >> 12 != 3:                                 # IMAGE_REL_BASED_HIGHLOW
                continue
            rva = page + (e & 0xFFF)
            fo = file_off(rva)
            if fo is None:
                continue
            target = u32(fo)
            if not (lo <= target < hi):
                continue
            total += 1
            s = sec_of(rva)
            if s and s[5] & 0x20000000:                       # pointer stored in code
                if all_pointers:                              # a DLL with data merged into .text
                    seeds.add(target)
                    data_in_text += 1
                    continue
                from_text += 1
                continue
            seeds.add(target)
        p += block
    seeds.add(base + entry)
    # A DLL (a second module such as msvcp120.dll): every exported FUNCTION is an entry.
    # Data exports (vtables, static members) point outside .text and are skipped.
    exp_rva, exp_size = struct.unpack_from("<II", d, opt + 96)
    n_exp = 0
    if exp_rva:
        eo = file_off(exp_rva)
        nfuncs, funcs_rva = u32(eo + 20), u32(eo + 28)
        fo = file_off(funcs_rva)
        for i in range(nfuncs):
            rva = u32(fo + 4 * i)
            if rva and not (exp_rva <= rva < exp_rva + exp_size) and lo <= base + rva < hi:   # not a forwarder
                seeds.add(base + rva)
                n_exp += 1
    json.dump([f"0x{a:08X}" for a in sorted(seeds)], open(out, "w"), indent=0)
    print(f"code pointers: {total} ({from_text} stored in .text, not seeded; {data_in_text} stored in .text, "
          f"seeded with --all-pointers); exported functions: {n_exp}; seeds written: {len(seeds)} -> {out}")


if __name__ == "__main__":
    main(*sys.argv[1:4])
