package com.ff6recomp;

import java.io.IOException;
import java.util.Arrays;

/** IPS patches (what Atma Weapon's ips.py applies): records of (24-bit offset, data) or RLE runs. */
final class Ips {
    private Ips() {}

    static byte[] apply(byte[] target, byte[] patch) throws IOException {
        return read(target, patch);
    }

    static void validate(byte[] patch) throws IOException {
        read(null, patch);
    }

    private static byte[] read(byte[] target, byte[] patch) throws IOException {
        if (patch.length < 8 || patch[0] != 'P' || patch[1] != 'A' || patch[2] != 'T' || patch[3] != 'C' || patch[4] != 'H')
            throw new IOException("not an IPS patch");
        byte[] out = target;
        int i = 5;
        while (i + 3 <= patch.length) {
            if (patch[i] == 'E' && patch[i + 1] == 'O' && patch[i + 2] == 'F') {
                if (patch.length == i + 3) return out;
                if (patch.length == i + 6) {
                    int size = (patch[i + 3] & 0xFF) << 16 | (patch[i + 4] & 0xFF) << 8 | (patch[i + 5] & 0xFF);
                    return out == null ? null : Arrays.copyOf(out, size);
                }
                throw new IOException("Unexpected data after the IPS end marker.");
            }
            if (i + 5 > patch.length) break;
            int off = (patch[i] & 0xFF) << 16 | (patch[i + 1] & 0xFF) << 8 | (patch[i + 2] & 0xFF);
            int n = (patch[i + 3] & 0xFF) << 8 | (patch[i + 4] & 0xFF);
            i += 5;
            int recordSize = n == 0 ? 3 : n;
            if (i + recordSize > patch.length) break;
            int len = n != 0 ? n : ((patch[i] & 0xFF) << 8 | (patch[i + 1] & 0xFF));
            if (out != null) {
                if (off + len > out.length) out = Arrays.copyOf(out, off + len);
                if (n != 0) System.arraycopy(patch, i, out, off, n);
                else Arrays.fill(out, off, off + len, patch[i + 2]);
            }
            i += recordSize;
        }
        throw new IOException("Incomplete IPS patch.");
    }
}
