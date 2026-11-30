#!/usr/bin/env python3
"""Rebase a 32-bit PE DLL to a new ImageBase (apply its HIGHLOW relocations, rewrite the header).

Two of the DLLs FF6 ships want the same base: msvcp120.dll and ftgl.dll both ask for
0x10000000. Lifted code holds absolute guest addresses, so a module that cannot sit at its
preferred base is lifted from a copy rebased to where it will be mapped, and the runtime loader
(src/host/ff6_modules.c) applies the same relocations to the user's original file when it maps
it there.

  ff6_rebase.py <in.dll> <0xNEWBASE> <out.dll>

The output is derived from the game's file: keep it in analysis/ (gitignored).
"""
import struct
import sys


def main(src, new_base, dst):
    d = bytearray(open(src, "rb").read())
    u16 = lambda o: struct.unpack_from("<H", d, o)[0]
    u32 = lambda o: struct.unpack_from("<I", d, o)[0]
    pe = u32(0x3C)
    nsec, osz, opt = u16(pe + 6), u16(pe + 20), pe + 24
    if u16(opt) != 0x10B:
        sys.exit("not a PE32 image")
    old_base = u32(opt + 28)
    delta = (new_base - old_base) & 0xFFFFFFFF
    secs = []
    for i in range(nsec):
        o = opt + osz + 40 * i
        vs, va, rs, ra = struct.unpack_from("<IIII", d, o + 8)
        secs.append((va, max(vs, rs), ra, rs))

    def file_off(rva):
        for va, size, ra, rs in secs:
            if va <= rva < va + size and rva - va < rs:
                return rva - va + ra
        return None

    reloc_rva, reloc_size = struct.unpack_from("<II", d, opt + 96 + 8 * 5)
    if not reloc_rva:
        sys.exit("no base relocations: cannot rebase")
    p, end, fixed = file_off(reloc_rva), file_off(reloc_rva) + reloc_size, 0
    while p < end:
        page, size = struct.unpack_from("<II", d, p)
        if size < 8:
            break
        for i in range((size - 8) // 2):
            e = u16(p + 8 + 2 * i)
            if e >> 12 == 3:                                  # IMAGE_REL_BASED_HIGHLOW
                fo = file_off(page + (e & 0xFFF))
                if fo is not None:
                    struct.pack_into("<I", d, fo, (u32(fo) + delta) & 0xFFFFFFFF)
                    fixed += 1
        p += size
    struct.pack_into("<I", d, opt + 28, new_base)
    open(dst, "wb").write(d)
    print("rebased 0x%08X -> 0x%08X: %d relocations applied -> %s" % (old_base, new_base, fixed, dst))


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    main(sys.argv[1], int(sys.argv[2], 0), sys.argv[3])
