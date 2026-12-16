package com.ff6recomp;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;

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
 * app's folder in internal storage or the app's folder on an SD card. Neither needs a storage
 * permission, and Android removes both when the app is uninstalled.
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

    private static final String PREFS = "ff6recomp", KEY_CARD = "storage_sd", KEY_CARD_PATH = "storage_sd_path";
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

    /** The app's folder on an inserted SD card, or null. */
    static File card(Context c) {
        File[] dirs = c.getExternalFilesDirs(null);
        for (int i = 1; i < dirs.length; i++)
            if (dirs[i] != null && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(dirs[i])))
                return dirs[i];
        return null;
    }

    /** The files were moved to an SD card (which may be out now). */
    static boolean onCard(Context c) {
        return prefs(c).getBoolean(KEY_CARD, false);
    }

    /** The folder holding game/ and atma/Mods, atma/Patches. On the card it is that card's folder
     *  even while the card is out or another card is in (cardMissing), so nothing lands elsewhere. */
    static File root(Context c) {
        if (!onCard(c)) return internal(c);
        String path = prefs(c).getString(KEY_CARD_PATH, "");
        File card = card(c);
        if (card != null && (path.isEmpty() || card.getAbsolutePath().equals(path))) return card;
        return path.isEmpty() ? internal(c) : new File(path);
    }

    /** On the SD card, but that card is not there. */
    static boolean cardMissing(Context c) {
        File root = root(c);
        return onCard(c) && (root == null || !root.isDirectory());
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

    /** Use internal storage from now on, leaving the files on a card that is not there. */
    static void forgetCard(Context c) {
        remember(c, false, null);
    }

    /**
     * Moves the files to the SD card or back to internal storage, then remembers the place. The
     * originals are deleted only after the whole copy succeeded; a failed or canceled move removes
     * the partial copy and leaves them as they were.
     */
    static void move(Context c, boolean toCard, Progress p) throws IOException {
        File from = root(c), to = toCard ? card(c) : internal(c);
        if (to == null) throw new Failure(toCard ? Lang.t("No SD card is inserted.") : Lang.t("Internal storage is unavailable."));
        if (from == null || !from.isDirectory()) throw new Failure(MainActivity.cardMissingMessage());
        if (from.getAbsolutePath().equals(to.getAbsolutePath())) {
            remember(c, toCard, to);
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
            throw e;
        }
        remember(c, toCard, to);
        p.removing();
        for (String item : ITEMS) deleteTree(new File(from, item));
        new File(from, "atma").delete();                     // only when nothing else is in it (on the card)
    }

    private static void remember(Context c, boolean card, File to) {
        prefs(c).edit().putBoolean(KEY_CARD, card)
                .putString(KEY_CARD_PATH, card && to != null ? to.getAbsolutePath() : "").commit();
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
