#!/usr/bin/env python3
"""Read FF6 (2015 PC)'s main.obb: the "XBB\\x01" container the game reads its data from.

Format, from FF6.exe's own reader (2026-11-30):
  header   "XBB\\x01", u32 count, u32 kind, u32 seed, 16 bytes more            (0x00-0x1F)
  entries  count x {u32 offset, u32 size, u32 0, u32 name hash}                (from 0x20)
  lookup   count x {u32 name hash, u32 entry index}, sorted by hash            (after them)
Names are not stored: a file is found by the hash of its name (0x0055EE40, seeded with the
header's seed), by binary search in the lookup table (0x0055EEA0). The data of each entry is
XORed with a keystream (0x004400A0): a 32-bit LCG s = s * 0x012FCF0A + 0x00BA53A7 starting at
0x0060BDCB for every entry; whole dwords first (dword ^= s), then the remaining bytes
(byte ^= s >> 24), one step per dword or byte. The game reads an entry in one piece, so this
matches it.

Names are relative to obb/ ("misc/rom.bin.gz", "Graphic/Ui/Font/BattleNumeric.bmp.gz"): the game
asks main.obb first and opens obb/<name> from disk only when main.obb has no such entry
(0x0043F960).

  ff6_obb.py info    <main.obb>
  ff6_obb.py has     <main.obb> <name>...
  ff6_obb.py extract <main.obb> <name> <out file>

Extracted files are the game's data: keep them out of the repository.
"""
import struct
import sys

MUL, ADD, SEED0 = 0x012FCF0A, 0x00BA53A7, 0x0060BDCB


def name_hash(name, seed):
    """0x0055EE40: over the name's (signed) chars."""
    h, acc, rot = 0, 0, seed & 0xFFFFFFFF
    for ch in name.encode("utf-8"):
        c = ch - 256 if ch >= 128 else ch                      # movsx
        acc = (acc + c) & 0xFFFFFFFF
        k = acc & 31
        r = c & 31
        rot = ((rot << r) | (rot >> (32 - r))) & 0xFFFFFFFF if r else rot
        # sar al, (32 - k): an 8-bit arithmetic shift, count masked to 5 bits
        cnt = (32 - k) & 31
        sar = c >> cnt if cnt < 8 else (-1 if c < 0 else 0)
        sar &= 0xFFFFFFFF
        h = (h + (sar | ((c << k) & 0xFFFFFFFF)) + rot) & 0xFFFFFFFF
    return h


def decode(data):
    out = bytearray(data)
    s = SEED0
    n4 = len(out) // 4
    words = struct.unpack_from("<%dI" % n4, out)
    dec = []
    for w in words:
        s = (s * MUL + ADD) & 0xFFFFFFFF
        dec.append(w ^ s)
    struct.pack_into("<%dI" % n4, out, 0, *dec)
    for i in range(n4 * 4, len(out)):
        s = (s * MUL + ADD) & 0xFFFFFFFF
        out[i] ^= (s >> 24) & 0xFF
    return bytes(out)


class Obb:
    def __init__(self, path):
        self.f = open(path, "rb")
        hdr = self.f.read(0x20)
        if hdr[:4] != b"XBB\x01":
            raise ValueError("not an XBB container")
        self.count, self.kind, self.seed = struct.unpack_from("<III", hdr, 4)
        raw = self.f.read(16 * self.count)
        self.entries = [struct.unpack_from("<IIII", raw, 16 * i) for i in range(self.count)]
        raw = self.f.read(8 * self.count)
        self.lookup = dict(struct.unpack_from("<II", raw, 8 * i) for i in range(self.count))

    def index_of(self, name):
        return self.lookup.get(name_hash(name, self.seed))

    def read(self, name):
        i = self.index_of(name)
        if i is None:
            return None
        off, size = self.entries[i][0], self.entries[i][1]
        self.f.seek(off)
        return decode(self.f.read(size))


def main(a):
    if len(a) >= 2 and a[0] == "info":
        o = Obb(a[1])
        print("entries %d, kind %d, seed 0x%08X" % (o.count, o.kind, o.seed))
    elif len(a) >= 3 and a[0] == "has":
        o = Obb(a[1])
        for n in a[2:]:
            i = o.index_of(n)
            print("%-48s %s" % (n, "entry %d, %d bytes" % (i, o.entries[i][1]) if i is not None else "-"))
    elif len(a) == 4 and a[0] == "extract":
        data = Obb(a[1]).read(a[2])
        if data is None:
            sys.exit("%s: not in main.obb" % a[2])
        open(a[3], "wb").write(data)
        print("%s: %d bytes -> %s" % (a[2], len(data), a[3]))
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
