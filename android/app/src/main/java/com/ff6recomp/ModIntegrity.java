package com.ff6recomp;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What keeps a mod from running code it shouldn't.
 *
 * <ul>
 *   <li><b>Recorded hashes.</b> Every mod file's SHA-256 is written down when it is downloaded or
 *   imported, in the app's private storage, and checked again before the file is extracted or
 *   applied. The downloads may sit in a folder other apps can write to (Settings → Storage), so a
 *   file changed there afterwards is refused instead of used. A file with no record yet (from an
 *   older version, or a folder picked with "Use these files") is recorded the first time.</li>
 *   <li><b>Code patches.</b> A patch to FF6.exe that changes code becomes native code in the game
 *   (tools/build_on_device.py lifts it). Only Atma Weapon's own code patches, by SHA-256, may do
 *   that; any other patch that touches code is refused. Patches that change only data are allowed.
 *   The build has the same list, by the code the patches write (ALLOWED_CODE_WRITES).</li>
 *   <li><b>Private copies.</b> An accepted exe patch is copied into the app's internal storage and
 *   the game reads that copy, so the file can't be swapped between the check and the game.</li>
 * </ul>
 */
final class ModIntegrity {
    /** Atma Weapon 2026.2.2's patches that change FF6.exe's code, as its catalog serves them. */
    private static final Set<String> CODE_PATCHES = Set.of(
            "e923b81374c1da46696d5977c6d9569793a3bc5146d04edd22b2b54b7727f5dc",    // Defilter.dif
            "22ff306c5191e2fa8a58fdb000989819b42ac60caadc6922f088e4e11f4bdbe6",    // DEFILTER_SANEUI.dif
            "c40ab9843206a6c599b7e17cd6f75733df5f613a4c65f92d725d05a445128ad6");   // AUTORUNSPRINTSHOES.dif
    private static final Pattern DIF_LINE = Pattern.compile("([0-9A-Fa-f]+)\\s*:\\s*[0-9A-Fa-f]{1,2}\\s+[0-9A-Fa-f]{1,2}");
    private static final Object LOCK = new Object();

    private ModIntegrity() {
    }

    private static File store(Context c) {
        return new File(c.getFilesDir(), "mod-sha256.properties");
    }

    private static String key(File file) {
        return AtmaCatalog.key(file.getName());
    }

    /** Remembers a file just downloaded or imported to {@code file}. */
    static void record(Context c, File file, String sha256) throws IOException {
        synchronized (LOCK) {
            Properties p = load(c);
            p.setProperty(key(file), sha256);
            save(c, p);
        }
    }

    static void forget(Context c, File file) {
        synchronized (LOCK) {
            try {
                Properties p = load(c);
                if (p.remove(key(file)) != null) save(c, p);
            } catch (IOException ignored) {
                // a stale record only asks for the file to be downloaded again
            }
        }
    }

    /** After Settings → Storage adopts a folder that already held files: no record fits them. */
    static void forgetAll(Context c) {
        synchronized (LOCK) {
            store(c).delete();
        }
    }

    /** Refuses a mod file that changed since it was downloaded or imported. */
    static void check(Context c, File file) throws IOException {
        check(c, file, sha256(file));
    }

    /**
     * The copy of an FF6.exe patch the game reads: checked, allowed (see the class comment) and
     * kept in internal storage. {@code exe} is the verified FF6.exe the patch applies to.
     */
    static File verifiedPatch(Context c, File exe, File patch) throws IOException {
        if (patch.length() > AtmaDownloads.MAX_PATCH_BYTES) throw new IOException(Lang.t("Patch is too large."));
        byte[] bytes = Files.readAllBytes(patch.toPath());
        String sha = hex(digest().digest(bytes));
        check(c, patch, sha);
        if (!CODE_PATCHES.contains(sha) && writesCode(exe, bytes, patch.getName()))
            throw new IOException(Lang.f("%s changes the game's code. AtmaRecomp only runs Atma Weapon's own code "
                    + "patches, so this one is not used.", patch.getName()));
        File dir = verifiedDir(c), copy = new File(dir, sha + "-" + patch.getName().replaceAll("[^A-Za-z0-9._-]", "_"));
        if (!copy.isFile() || !sha.equals(sha256(copy))) {
            File tmp = File.createTempFile(".patch-", ".tmp", dir);
            try {
                try (OutputStream o = new FileOutputStream(tmp)) {
                    o.write(bytes);
                }
                Files.move(tmp.toPath(), copy.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                tmp.delete();
            }
        }
        return copy;
    }

    /** Deletes the private patch copies the latest profile no longer uses. */
    static void keepOnly(Context c, Set<File> used) {
        File[] list = verifiedDir(c).listFiles();
        if (list != null) for (File f : list) if (!used.contains(f)) f.delete();
    }

    private static File verifiedDir(Context c) {
        File d = new File(c.getFilesDir(), "verified-patches");
        d.mkdirs();
        return d;
    }

    private static void check(Context c, File file, String actual) throws IOException {
        synchronized (LOCK) {
            Properties p = load(c);
            String recorded = p.getProperty(key(file));
            if (recorded == null) {
                p.setProperty(key(file), actual);
                save(c, p);
            } else if (!recorded.equals(actual)) {
                throw new IOException(Lang.f("%s changed after it was downloaded, so it is not used. Delete it in "
                        + "Downloaded Mods and download or add it again.", file.getName()));
            }
        }
    }

    /** True when a .dif or .ips writes a byte in one of FF6.exe's executable sections. */
    static boolean writesCode(File exe, byte[] patch, String name) throws IOException {
        long[][] code = codeRanges(exe);
        if (name.toLowerCase(Locale.ROOT).endsWith(".dif")) {
            for (String line : new String(patch, StandardCharsets.ISO_8859_1).split("\\r?\\n")) {
                Matcher m = DIF_LINE.matcher(line.trim());
                if (m.matches() && inside(code, Long.parseLong(m.group(1), 16))) return true;
            }
            return false;
        }
        Ips.validate(patch);
        for (int i = 5; i + 3 <= patch.length; ) {
            if (patch[i] == 'E' && patch[i + 1] == 'O' && patch[i + 2] == 'F') break;
            if (i + 5 > patch.length) break;
            long off = (patch[i] & 0xFFL) << 16 | (patch[i + 1] & 0xFFL) << 8 | (patch[i + 2] & 0xFFL);
            int n = (patch[i + 3] & 0xFF) << 8 | (patch[i + 4] & 0xFF);
            i += 5;
            long count = n;
            if (n == 0) {
                if (i + 3 > patch.length) break;
                count = (patch[i] & 0xFFL) << 8 | (patch[i + 1] & 0xFFL);
                i += 3;
            } else {
                i += n;
            }
            for (long[] r : code) if (off < r[1] && off + count > r[0]) return true;
        }
        return false;
    }

    private static boolean inside(long[][] ranges, long off) {
        for (long[] r : ranges) if (off >= r[0] && off < r[1]) return true;
        return false;
    }

    /** File-offset ranges of FF6.exe's executable sections (IMAGE_SCN_MEM_EXECUTE). */
    private static long[][] codeRanges(File exe) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(exe, "r")) {
            f.seek(0x3C);
            long pe = Integer.toUnsignedLong(Integer.reverseBytes(f.readInt()));
            f.seek(pe + 6);
            int sections = Short.toUnsignedInt(Short.reverseBytes(f.readShort()));
            f.seek(pe + 20);
            int optional = Short.toUnsignedInt(Short.reverseBytes(f.readShort()));
            if (sections > 96) throw new IOException("FF6.exe: bad section table");
            long[][] out = new long[sections][];
            int n = 0;
            for (int i = 0; i < sections; i++) {
                f.seek(pe + 24 + optional + 40L * i + 16);
                long rawSize = Integer.toUnsignedLong(Integer.reverseBytes(f.readInt()));
                long rawOffset = Integer.toUnsignedLong(Integer.reverseBytes(f.readInt()));
                f.seek(pe + 24 + optional + 40L * i + 36);
                int flags = Integer.reverseBytes(f.readInt());
                if ((flags & 0x20000000) != 0) out[n++] = new long[] {rawOffset, rawOffset + rawSize};
            }
            return java.util.Arrays.copyOf(out, n);
        }
    }

    static String sha256(File file) throws IOException {
        MessageDigest md = digest();
        byte[] buf = new byte[1 << 16];
        try (InputStream in = new FileInputStream(file)) {
            for (int n; (n = in.read(buf)) != -1; ) md.update(buf, 0, n);
        }
        return hex(md.digest());
    }

    static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) s.append(String.format(Locale.ROOT, "%02x", b));
        return s.toString();
    }

    private static Properties load(Context c) throws IOException {
        Properties p = new Properties();
        File f = store(c);
        if (f.isFile()) try (InputStream in = new FileInputStream(f)) {
            p.load(in);
        }
        return p;
    }

    private static void save(Context c, Properties p) throws IOException {
        File f = store(c), tmp = new File(f.getPath() + ".tmp");
        try (OutputStream o = new FileOutputStream(tmp)) {
            p.store(o, "SHA-256 of each mod file when it was downloaded or imported (ModIntegrity)");
        }
        Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
