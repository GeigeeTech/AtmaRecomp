package com.ff6recomp;

import android.content.Context;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Turns the player's mod selection into what the game process reads (src/host/ff6_mods.c),
 * doing what Atma Weapon's installer does on Windows without changing the game folder:
 *
 *  - each selected .7z is extracted into its own folder (once; again only if the archive
 *    changes), and the folders are layered in Atma Weapon's order: it extracts Mods/*.7z in
 *    name order over the game root, so a later name wins (AtmaOrder);
 *  - ROM patches (.ips to obb/misc/rom.bin, the embedded GBA ROM) are applied to the ROM read
 *    from the player's own main.obb, in the installer's order, and the result is recompressed to
 *    obb/misc/rom.bin.gz in a folder below every mod (on Windows the mods are extracted after);
 *  - exe patches (.dif/.ips to ff6.exe) are listed in the installer's order; the game process
 *    applies them to the mapped exe.
 * The result is a profile file (overlay folders, highest priority first, then the exe patches),
 * passed to the game process.
 *
 * Files live in the app's own folder, no permission needed: atma/Mods, atma/Patches (put there
 * by the player for now; downloads arrive with M5), atma/cache (extracted mods, the patched ROM).
 */
final class ModsPrep {
    /** Installer order (InstallExecuteSequence 6608-6614, then 6618-6627). */
    static final List<String> ROM_PATCHES = Arrays.asList(
            "Nightmare_Edition.ips", "DIFFICULTYMOD.ips", "ENEMYOFFSET.ips", "CELESRESTO_ROM.bin.ips");
    static final List<String> EXE_PATCHES = Arrays.asList(
            "Defilter.dif", "DEFILTER_SANEUI.dif", "Opera_Timing.dif", "AUTORUNSPRINTSHOES.dif",
            "FPS60CHOCOBOAIRSHIP.dif", "CELESRESTO_FF6.exe.ips");
    /** Patches for files the Android port does not have (the Windows launcher). */
    static final List<String> NOT_APPLICABLE = Collections.singletonList("FFVILAUNCHERRESOLUTION.ips");

    interface Progress {
        void step(String message);
    }

    static File root(Context c) {
        return new File(c.getExternalFilesDir(null), "atma");
    }

    static File modsDir(Context c) {
        File d = new File(root(c), "Mods");
        d.mkdirs();
        return d;
    }

    static File patchesDir(Context c) {
        File d = new File(root(c), "Patches");
        d.mkdirs();
        return d;
    }

    private static File selectionFile(Context c) {
        return new File(root(c), "selection.txt");
    }

    /** The local copy of a catalog file (Mods/ or Patches/, any case), or null. */
    static File local(Context c, String file) {
        for (File dir : new File[] {modsDir(c), patchesDir(c)}) {
            File[] list = dir.listFiles();
            if (list == null) continue;
            for (File f : list) if (f.isFile() && f.getName().equalsIgnoreCase(file)) return f;
        }
        return null;
    }

    static Set<String> loadSelection(Context c) {
        Set<String> s = new LinkedHashSet<>();
        try {
            for (String line : Files.readAllLines(selectionFile(c).toPath(), StandardCharsets.UTF_8))
                if (!line.trim().isEmpty()) s.add(line.trim());
        } catch (IOException ignored) {
            // nothing selected yet
        }
        return s;
    }

    /** False when the file could not be written (the selection then lasts only while the Mods
     *  screen is open). A file the app may not write (e.g. one pushed with adb, owned by the
     *  shell user) is removed and written again. */
    static boolean saveSelection(Context c, Set<String> s) {
        root(c).mkdirs();
        File f = selectionFile(c);
        if (f.exists() && !f.canWrite()) f.delete();
        try (PrintWriter w = new PrintWriter(f, "UTF-8")) {
            for (String x : s) w.println(x);
            return !w.checkError();
        } catch (IOException e) {
            return false;
        }
    }

    /** Build the overlays and the profile for the current selection. Returns the profile, or null
     *  when nothing is selected. Runs off the UI thread. */
    static File prepare(Context c, File gameDir, Progress p) throws IOException {
        Set<String> sel = loadSelection(c);
        File profile = new File(root(c), "profile.txt");
        if (sel.isEmpty()) {
            profile.delete();
            return null;
        }
        AtmaOrder order = AtmaOrder.get(c);
        File cache = new File(root(c), "cache");
        cache.mkdirs();

        List<File> archives = new ArrayList<>();
        List<String> rom = new ArrayList<>(), exe = new ArrayList<>();
        for (String f : sel) {
            File local = local(c, f);
            if (local == null) continue;                         // selected, but not downloaded
            String lf = f.toLowerCase(Locale.ROOT);
            if (lf.endsWith(".7z")) archives.add(local);
            else if (NOT_APPLICABLE.contains(f)) p.step(f + ": for the Windows launcher, not used here");
            else if (lf.endsWith(".ips") && (ROM_PATCHES.contains(f) || lf.contains("rom"))) rom.add(f);
            else if (lf.endsWith(".ips") || lf.endsWith(".dif")) exe.add(f);
        }
        Collections.sort(rom, (a, b) -> rank(ROM_PATCHES, a) - rank(ROM_PATCHES, b));
        Collections.sort(exe, (a, b) -> rank(EXE_PATCHES, a) - rank(EXE_PATCHES, b));
        // Windows order: Mods/*.7z by their staged names; a later name overwrites an earlier one
        Collections.sort(archives, (a, b) -> order.staged(a.getName()).compareToIgnoreCase(order.staged(b.getName())));

        List<File> overlays = new ArrayList<>();                 // lowest priority first
        if (!rom.isEmpty()) overlays.add(patchedRom(c, gameDir, cache, rom, p));
        for (File a : archives) overlays.add(extract(a, cache, p));

        try (PrintWriter w = new PrintWriter(profile, "UTF-8")) {
            w.println("# FF6Recomp mod profile (src/host/ff6_mods.c): overlays highest priority first");
            for (int i = overlays.size() - 1; i >= 0; i--) w.println("overlay " + overlays.get(i).getAbsolutePath());
            for (String f : exe) w.println("exe_patch " + local(c, f).getAbsolutePath());
        }
        p.step(String.format(Locale.ROOT, "%d mods, %d ROM patches, %d exe patches ready",
                archives.size(), rom.size(), exe.size()));
        return profile;
    }

    private static int rank(List<String> known, String f) {
        int i = known.indexOf(f);
        return i < 0 ? known.size() : i;
    }

    /** Extract an archive once into cache/<name>/ (atomically: a temp folder renamed). */
    private static File extract(File archive, File cache, Progress p) throws IOException {
        String base = archive.getName().replaceAll("(?i)\\.7z$", "");
        File dir = new File(cache, base), mark = new File(dir, ".ff6recomp-source");
        String stamp = archive.length() + " " + archive.lastModified();
        if (mark.isFile() && new String(Files.readAllBytes(mark.toPath()), StandardCharsets.UTF_8).equals(stamp)) return dir;
        p.step("Extracting " + archive.getName() + "…");
        File tmp = new File(cache, base + ".tmp");
        deleteTree(tmp);
        tmp.mkdirs();
        String canon = tmp.getCanonicalPath() + File.separator;
        try (SevenZFile z = SevenZFile.builder().setFile(archive).get()) {
            byte[] buf = new byte[1 << 16];
            for (SevenZArchiveEntry e; (e = z.getNextEntry()) != null; ) {
                String name = e.getName().replace('\\', '/');
                File out = new File(tmp, name);
                if (name.startsWith("/") || !out.getCanonicalPath().startsWith(canon))
                    throw new IOException(archive.getName() + ": entry outside the archive folder: " + name);
                if (e.isDirectory()) { out.mkdirs(); continue; }
                out.getParentFile().mkdirs();
                try (OutputStream o = new FileOutputStream(out)) {
                    for (int n; (n = z.read(buf)) > 0; ) o.write(buf, 0, n);
                }
            }
        }
        Files.write(new File(tmp, ".ff6recomp-source").toPath(), stamp.getBytes(StandardCharsets.UTF_8));
        deleteTree(dir);
        if (!tmp.renameTo(dir)) throw new IOException("cannot finish extracting " + archive.getName());
        return dir;
    }

    /** obb/misc/rom.bin.gz: the player's ROM (from main.obb) with the ROM patches applied. */
    private static File patchedRom(Context c, File gameDir, File cache, List<String> patches, Progress p) throws IOException {
        File dir = new File(cache, "_rom"), out = new File(dir, "obb/misc/rom.bin.gz"), mark = new File(dir, ".ff6recomp-source");
        File obb = new File(gameDir, "main.obb");
        StringBuilder key = new StringBuilder(obb.length() + "");
        for (String f : patches) key.append(' ').append(f).append(':').append(local(c, f).length());
        if (out.isFile() && mark.isFile() && new String(Files.readAllBytes(mark.toPath()), StandardCharsets.UTF_8).contentEquals(key)) return dir;
        p.step("Patching the game's ROM (" + String.join(", ", patches) + ")…");
        byte[] gz;
        try (ObbReader r = new ObbReader(obb)) {
            gz = r.read("misc/rom.bin.gz");
        }
        if (gz == null) throw new IOException("main.obb has no misc/rom.bin.gz");
        byte[] romBytes = gunzip(gz);
        for (String f : patches) romBytes = Ips.apply(romBytes, Files.readAllBytes(local(c, f).toPath()));
        out.getParentFile().mkdirs();
        try (OutputStream o = new GZIPOutputStream(new FileOutputStream(out))) {
            o.write(romBytes);
        }
        Files.write(mark.toPath(), key.toString().getBytes(StandardCharsets.UTF_8));
        return dir;
    }

    private static byte[] gunzip(byte[] gz) throws IOException {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(gz))) {
            ByteArrayOutputStream o = new ByteArrayOutputStream(gz.length * 2);
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
            return o.toByteArray();
        }
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
