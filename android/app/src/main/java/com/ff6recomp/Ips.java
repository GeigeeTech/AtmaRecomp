package com.ff6recomp;

import java.io.IOException;
import java.util.Arrays;

/** IPS patches (what Atma Weapon's ips.py applies): records of (24-bit offset, data) or RLE runs. */
final class Ips {
    private Ips() {}

    static byte[] apply(byte[] target, byte[] patch) throws IOException {
        if (patch.length < 8 || patch[0] != 'P' || patch[1] != 'A' || patch[2] != 'T' || patch[3] != 'C' || patch[4] != 'H')
            throw new IOException("not an IPS patch");
        byte[] out = target;
        int i = 5;
        while (i + 3 <= patch.length && !(patch[i] == 'E' && patch[i + 1] == 'O' && patch[i + 2] == 'F')) {
            int off = (patch[i] & 0xFF) << 16 | (patch[i + 1] & 0xFF) << 8 | (patch[i + 2] & 0xFF);
            int n = (patch[i + 3] & 0xFF) << 8 | (patch[i + 4] & 0xFF);
            i += 5;
            int len = n != 0 ? n : ((patch[i] & 0xFF) << 8 | (patch[i + 1] & 0xFF));
            if (off + len > out.length) out = Arrays.copyOf(out, off + len);   // IPS may grow the file
            if (n != 0) {
                System.arraycopy(patch, i, out, off, n);
                i += n;
            } else {
                Arrays.fill(out, off, off + len, patch[i + 2]);
                i += 3;
            }
        }
        return out;
    }
}
