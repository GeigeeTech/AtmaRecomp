package com.ff6recomp;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * Where the big files live (Settings → Storage): the game folder the app manages (game/, with the
 * game's own saves in game/userdata) and the downloaded mods (atma/Mods, atma/Patches), in the
 * app's own folder in internal storage (Default) or a folder the player chooses anywhere on the device
 * or its SD card. The app's own folder needs no storage permission and Android removes it when the
 * app is uninstalled; a chosen folder needs "All files access" and stays.
 *
 * Everything else stays in internal storage: the built game (Android runs no code from an SD card,
 * which is mounted noexec), the extracted mods in atma/cache (written in many small files, which a
 * card behind Android's FUSE layer takes 18 ms each for; FF7Recomp GitHub #136), save states and
 * logs. A game folder picked with the system picker (Game Files) is the player's own and never
 * moves.
 */
final class Storage {
    /** Copy progress; checked between 1 MB blocks. */
    interface Progress {
        void copied(long done, long total);
        void removing();
        boolean canceled();
    }

    /** A move that did not happen; the message is for the player and the files are where they were. */
    static final class Failure extends IOException {
        Failure(String message) { super(message); }
    }

    static final class Canceled extends IOException {}

    private static final String PREFS = "ff6recomp", KEY_CUSTOM = "storage_custom";
    /** Settings → Storage's places: the app's own folder, or a folder the player chose. */
    static final int DEFAULT = 0, CUSTOM = 1;
    /** What a move takes along, relative to the root. */
    static final String[] ITEMS = {"game", "atma/Mods", "atma/Patches"};
    private static final long SPARE = 64L << 20;

    private Storage() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static File internal(Context c) {
        return c.getExternalFilesDir(null);
    }

    /** The app's own folder on an inserted SD card, or null (never a place for the files: the
     *  player picks a folder on the card instead). */
    static File card(Context c) {
        File[] dirs = c.getExternalFilesDirs(null);
        for (int i = 1; i < dirs.length; i++)
            if (dirs[i] != null && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(dirs[i])))
                return dirs[i];
        return null;
    }

    /** The folder the player chose, or null when the files are in one of the app's own folders. */
    static File custom(Context c) {
        String p = prefs(c).getString(KEY_CUSTOM, "");
        return p == null || p.isEmpty() ? null : new File(p);
    }

    static int place(Context c) {
        return custom(c) != null ? CUSTOM : DEFAULT;
    }

    /** "All files access" (Android 11+), needed for a chosen folder. Android 10 has no such switch:
     *  there the folder itself must be writable, which missing(), useCustom() and move()'s write
     *  probe check (as the launcher's canUseSharedFolder does for the game folder). */
    static boolean allFilesAccess(Context c) {
        return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager();
    }

    /** The folder holding game/ and atma/Mods, atma/Patches. A chosen folder stays the place even
     *  while it can't be reached (missing), so nothing lands elsewhere. */
    static File root(Context c) {
        File custom = custom(c);
        return custom != null ? custom : internal(c);
    }

    /** The files are in a chosen folder the app can't reach now (All files access was turned off,
     *  or the SD card it is on was taken out). */
    static boolean missing(Context c) {
        File custom = custom(c);
        return custom != null && (!custom.isDirectory() || !allFilesAccess(c) || !custom.canWrite());
    }

    /** The game folder the app manages (Steam download, setup). */
    static File gameDir(Context c) {
        return new File(root(c), "game");
    }

    /** Where Mods/ and Patches/ are. */
    static File modsHome(Context c) {
        return new File(root(c), "atma");
    }

    /** How much a move takes along. */
    static long movingSize(Context c) {
        File root = root(c);
        long n = 0;
        if (root != null) for (String item : ITEMS) n += size(new File(root, item));
        return n;
    }

    /** Use the default folder from now on, leaving the files where they can't be reached. */
    static void forget(Context c) {
        remember(c, DEFAULT, null);
    }

    /**
     * A folder from the system's folder picker (ACTION_OPEN_DOCUMENT_TREE) as a path the app can
     * open with All files access, or null for one that is not on this device or its SD card.
     */
    static File treeToPath(Uri tree) {
        if (tree == null || !"com.android.externalstorage.documents".equals(tree.getAuthority())) return null;
        String id = DocumentsContract.getTreeDocumentId(tree);
        int colon = id.indexOf(':');
        if (colon < 0) return null;
        String volume = id.substring(0, colon), rel = id.substring(colon + 1);
        File base = volume.equalsIgnoreCase("primary") ? Environment.getExternalStorageDirectory() : new File("/storage", volume);
        return rel.isEmpty() ? base : new File(base, rel);
    }

    /** f is d or inside it. */
    static boolean within(File f, File d) {
        String a = f.getAbsolutePath(), b = d.getAbsolutePath();
        return a.equals(b) || a.startsWith(b.endsWith("/") ? b : b + "/");
    }

    /** Why the files can't go to this chosen folder, or null when they can. */
    static String refusal(Context c, File to) {
        if (to == null) return Lang.t("Pick a folder on this device or its SD card.");
        File internal = internal(c), card = card(c), from = root(c);
        if ((internal != null && within(to, internal.getParentFile())) || (card != null && within(to, card.getParentFile())))
            return Lang.t("That is AtmaRecomp's own folder: choose Default instead.");
        if (from != null && (within(to, from) || within(from, to))) return Lang.f("Pick a folder outside %s.", from.getAbsolutePath());
        String a = to.getAbsolutePath();
        if (a.equals(Environment.getExternalStorageDirectory().getAbsolutePath()) || a.matches("/storage/[^/]+/?"))
            return Lang.t("Pick or create a folder for AtmaRecomp, not the top of the storage.");
        return null;
    }

    /** The folder already holds AtmaRecomp's files (a backup, or from before a reinstall). */
    static boolean looksLikeOurs(File d) {
        return new File(d, "game/FF6.exe").isFile() || new File(d, "atma/Mods").isDirectory();
    }

    /** Nothing in it but hidden files (.nomedia, a sync app's marker). */
    static boolean emptyEnough(File d) {
        File[] kids = d.listFiles();
        if (kids != null) for (File k : kids) if (!k.getName().startsWith(".")) return false;
        return true;
    }

    /** Use the files already in a chosen folder, leaving the current ones where they are. */
    static void useCustom(Context c, File to) throws IOException {
        String why = refusal(c, to);
        if (why != null) throw new Failure(why);
        if (!to.isDirectory() || !to.canWrite()) throw new Failure(Lang.f("AtmaRecomp can't write to %s.", to.getAbsolutePath()));
        noMedia(to);
        remember(c, CUSTOM, to);
        // these files were not downloaded here: their hashes are recorded as they are first used
        ModIntegrity.forgetAll(c);
    }

    /** Keeps gallery apps out of the game's and mods' pictures. */
    private static void noMedia(File d) {
        try {
            new File(d, ".nomedia").createNewFile();
        } catch (IOException ignored) {
            // only a nicety
        }
    }

    /**
     * Moves the files to the default folder or into the empty chosen folder `custom`, then remembers it. The
     * originals are deleted only after the whole copy succeeded; a failed or canceled move removes
     * the partial copy and leaves them as they were.
     */
    static void move(Context c, int place, File custom, Progress p) throws IOException {
        File from = root(c), to = place == CUSTOM ? custom : internal(c);
        if (to == null) throw new Failure(Lang.t("Internal storage is unavailable."));
        if (from == null || missing(c)) throw new Failure(MainActivity.storageMissingMessage(c));
        if (place == CUSTOM) {
            String why = refusal(c, to);
            if (why != null) throw new Failure(why);
            if (!to.isDirectory() && !to.mkdirs()) throw new Failure(Lang.f("AtmaRecomp can't write to %s.", to.getAbsolutePath()));
            if (!emptyEnough(to)) throw new Failure(Lang.t("Pick an empty folder, or create a new one."));
        }
        if (from.getAbsolutePath().equals(to.getAbsolutePath())) {
            remember(c, place, to);
            return;
        }
        String bad = probe(to);
        if (bad != null) throw new Failure(Lang.f("This storage can't be written reliably (%s). Your files stay where they are.", bad));
        long total = 0;
        for (String item : ITEMS) total += size(new File(from, item));
        if (to.getUsableSpace() < total + SPARE)
            throw new Failure(Lang.f("There isn't enough free space there: your files take %1$s and %2$s is free.",
                    MainActivity.megabytesOrGigabytes(total), MainActivity.megabytesOrGigabytes(to.getUsableSpace())));
        long[] done = {0};
        try {
            for (String item : ITEMS) deleteTree(new File(to, item));    // what an earlier move left there
            for (String item : ITEMS) {
                File src = new File(from, item);
                if (src.exists()) copyTree(src, new File(to, item), total, done, p);
            }
        } catch (IOException | RuntimeException e) {
            for (String item : ITEMS) deleteTree(new File(to, item));
            new File(to, "atma").delete();
            throw e;
        }
        if (place == CUSTOM) noMedia(to);
        remember(c, place, to);
        p.removing();
        for (String item : ITEMS) deleteTree(new File(from, item));
        new File(from, "atma").delete();                     // only when nothing else is in it
    }

    private static void remember(Context c, int place, File to) {
        prefs(c).edit().putString(KEY_CUSTOM, place == CUSTOM && to != null ? to.getAbsolutePath() : "")
                .remove("storage_sd").remove("storage_sd_path").commit();   // an SD card place in test builds
    }

    /**
     * Writes, reads back and deletes a 4 MB file in d: null when all of it works, else what failed.
     * FF7Recomp GitHub #120: on a Retroid Pocket 4 Pro's card a move went through, then every
     * later write failed at close with EPERM.
     */
    static String probe(File d) {
        File f = new File(d, ".atmarecomp-write-test");
        byte[] buf = new byte[1 << 20];
        for (int i = 0; i < buf.length; i++) buf[i] = (byte) (i * 31 + 7);
        try {
            if (!d.isDirectory() && !d.mkdirs()) return "cannot create " + d;
            try (OutputStream out = new FileOutputStream(f)) {
                for (int i = 0; i < 4; i++) out.write(buf);
            }
            byte[] back = new byte[buf.length];
            try (InputStream in = new FileInputStream(f)) {
                for (int i = 0; i < 4; i++) {
                    int got = 0;
                    while (got < back.length) {
                        int n = in.read(back, got, back.length - got);
                        if (n <= 0) break;
                        got += n;
                    }
                    if (got != back.length || !Arrays.equals(back, buf)) return "the test file read back wrong";
                }
            }
            if (!f.delete()) return "cannot delete the test file";
            return null;
        } catch (IOException | RuntimeException e) {
            f.delete();
            String m = e.getMessage();
            return m != null ? m : e.getClass().getSimpleName();
        }
    }

    static long size(File f) {
        File[] kids = f.listFiles();
        if (kids == null) return f.isFile() ? f.length() : 0;
        long n = 0;
        for (File k : kids) n += size(k);
        return n;
    }

    private static void copyTree(File src, File dst, long total, long[] done, Progress p) throws IOException {
        if (src.isDirectory()) {
            if (!dst.isDirectory() && !dst.mkdirs()) throw new IOException("cannot create " + dst);
            File[] kids = src.listFiles();
            if (kids == null) throw new IOException("cannot read " + src);
            for (File k : kids) copyTree(k, new File(dst, k.getName()), total, done, p);
            return;
        }
        byte[] buf = new byte[1 << 20];
        try (InputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(dst)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                if (p.canceled()) throw new Canceled();
                out.write(buf, 0, n);
                done[0] += n;
                p.copied(done[0], total);
            }
            out.getFD().sync();
        }
        if (dst.length() != src.length()) throw new IOException("the copy of " + src.getName() + " is incomplete");
        // Keeps the extracted mods' and the patched ROM's "unchanged" checks (size + time) true.
        dst.setLastModified(src.lastModified());
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
