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
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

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
 * Downloads and imported files live under atma/Mods and atma/Patches (internal storage or the SD
 * card, Storage). Extracted data lives in atma/cache, always in internal storage.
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

        /** Bytes moved so far for one file (downloaded, imported or extracted). total is -1 when unknown. */
        default void transfer(String name, long done, long total) {
            step(transferLabel(name, done, total));
        }

        default void check() throws IOException {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException(Lang.t("Install canceled."));
        }

        static String transferLabel(String name, long done, long total) {
            String moved = String.format(Locale.ROOT, "%.1f MiB", done / 1048576.0);
            if (total > 0) moved = Lang.f("%1$s of %2$.1f MiB", moved, total / 1048576.0);
            return name + " · " + moved;
        }
    }

    /** Internal: the extracted mods (cache), the selection and the profile. The downloads in
     *  Mods/ and Patches/ are where Settings → Storage put them (Storage.modsHome). */
    static File root(Context c) {
        return new File(c.getExternalFilesDir(null), "atma");
    }

    static File modsDir(Context c) {
        File d = new File(Storage.modsHome(c), "Mods");
        d.mkdirs();
        return d;
    }

    static File patchesDir(Context c) {
        File d = new File(Storage.modsHome(c), "Patches");
        d.mkdirs();
        return d;
    }

    private static File selectionFile(Context c) {
        return new File(root(c), "selection.txt");
    }

    static boolean isArchive(String file) {
        String key = AtmaOrder.key(file);
        return key.endsWith(".7z") || key.endsWith(".zip");
    }

    static boolean supported(String file) {
        if (file == null || file.isEmpty() || file.length() > 200 || file.startsWith(".") || file.endsWith(" ")) return false;
        for (int i = 0; i < file.length(); i++) {
            char ch = file.charAt(i);
            if (Character.isISOControl(ch) || "/\\:".indexOf(ch) >= 0) return false;
        }
        String key = AtmaOrder.key(file);
        if (key.startsWith("reshade_") || key.equals("ips_py.7z") || key.equals("retroarch_shaders.7z")
                || key.startsWith("ffvi_explore") || key.startsWith("ffvi_tiletool")
                || NOT_APPLICABLE.stream().anyMatch(file::equalsIgnoreCase)) return false;
        return isArchive(file) || key.endsWith(".ips") || key.endsWith(".dif");
    }

    /** The local copy of a catalog file (Mods/ or Patches/, any case), or null. */
    static File local(Context c, String file) {
        String key = AtmaCatalog.key(file);
        for (File dir : new File[] {modsDir(c), patchesDir(c)}) {
            File exact = new File(dir, file);
            if (exact.isFile()) return exact;
            File[] list = dir.listFiles();
            if (list == null) continue;
            for (File f : list) if (f.isFile() && key.equals(AtmaCatalog.key(f.getName()))) return f;
        }
        return null;
    }

    /** Deletes a downloaded mod from this device: the file and the folder it was extracted to. */
    static boolean delete(Context c, String file) {
        File local = local(c, file);
        if (local == null) return true;
        ModIntegrity.forget(c, local);
        File extracted = extractedDir(cacheDir(c), local);
        if (extracted.exists()) deleteTree(extracted);
        return local.delete() || !local.exists();
    }

    static Set<String> available(Context c) {
        Set<String> files = new LinkedHashSet<>();
        for (File dir : new File[] {modsDir(c), patchesDir(c)}) {
            File[] list = dir.listFiles();
            if (list != null) for (File file : list)
                if (file.isFile() && supported(file.getName())) files.add(file.getName());
        }
        return files;
    }

    static Set<String> loadSelection(Context c) {
        Set<String> s = new LinkedHashSet<>();
        AtmaOrder order = AtmaOrder.get(c);
        try {
            for (String line : Files.readAllLines(selectionFile(c).toPath(), StandardCharsets.UTF_8)) {
                String file = line.trim();
                if (!supported(file)) continue;
                AtmaOrder.Item item = order.item(file);
                if (item != null) file = item.file;
                if (s.stream().noneMatch(file::equalsIgnoreCase)) s.add(file);
            }
        } catch (IOException ignored) {
            // nothing selected yet
        }
        return s;
    }

    /** Replace the whole selection, including selections previously staged by adb. */
    static boolean saveSelection(Context c, Set<String> s) {
        root(c).mkdirs();
        try {
            write(selectionFile(c), s);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static void write(File destination, Iterable<String> lines) throws IOException {
        File tmp = File.createTempFile(".ff6recomp-", ".tmp", destination.getParentFile());
        try {
            Files.write(tmp.toPath(), lines, StandardCharsets.UTF_8);
            Files.move(tmp.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            tmp.delete();
        }
    }

    /** A selection in the order the installer applies it. Names are as selected; their downloads may still be pending. */
    static final class Plan {
        /** Archives in Windows order (a later one overwrites an earlier one), ROM and exe patches in installer order. */
        final List<String> archives = new ArrayList<>(), rom = new ArrayList<>(), exe = new ArrayList<>();
    }

    static Plan plan(Context c, Set<String> sel) throws IOException {
        AtmaOrder order = AtmaOrder.get(c);
        Plan plan = new Plan();
        for (String f : sel) {
            String lf = f.toLowerCase(Locale.ROOT);
            if (isArchive(lf)) plan.archives.add(f);
            else if (lf.endsWith(".ips") && (rank(ROM_PATCHES, f) < ROM_PATCHES.size() || lf.contains("rom"))) plan.rom.add(f);
            else if (lf.endsWith(".ips") || lf.endsWith(".dif")) plan.exe.add(f);
        }
        plan.rom.sort((a, b) -> rank(ROM_PATCHES, a) - rank(ROM_PATCHES, b));
        plan.exe.sort((a, b) -> rank(EXE_PATCHES, a) - rank(EXE_PATCHES, b));
        // Windows order: Mods/*.7z by their staged names; a later name overwrites an earlier one
        plan.archives.sort((a, b) -> order.staged(a).compareToIgnoreCase(order.staged(b)));
        if (plan.archives.size() + (plan.rom.isEmpty() ? 0 : 1) > 256 || plan.exe.size() > 32)
            throw new IOException(Lang.t("Too many mods selected for one launch."));
        return plan;
    }

    /** The local copy of a selected file, which must be on the device by now. */
    static File required(Context c, String file) throws IOException {
        File local = local(c, file);
        if (local == null) throw new IOException(Lang.f("%s is missing. Install your selection in Mods.", file));
        return local;
    }

    /**
     * The last step of getting a selection ready (ModInstall runs the downloads and the
     * extraction before it): patch the ROM if the selection has ROM patches, then write the
     * profile, overlays highest priority first and then the exe patches. Every file must have
     * been checked (AtmaDownloads.pending) and is on the device. An archive that is not extracted
     * yet is extracted here.
     */
    static File finish(Context c, File gameDir, Plan plan, Progress p) throws IOException {
        List<File> overlays = new ArrayList<>();                 // lowest priority first
        if (!plan.rom.isEmpty()) overlays.add(patchedRom(c, gameDir, cacheDir(c), plan.rom, p));
        for (String a : plan.archives) overlays.add(extract(c, required(c, a), p));

        List<String> lines = new ArrayList<>();
        lines.add("# AtmaRecomp mod profile: overlays highest priority first");
        for (int i = overlays.size() - 1; i >= 0; i--) lines.add("overlay " + overlays.get(i).getAbsolutePath());
        // exe patches: checked, only Atma Weapon's own code patches, and read from a private copy
        Set<File> verified = new HashSet<>();
        File exe = new File(gameDir, "FF6.exe");
        for (String f : plan.exe) {
            File copy = ModIntegrity.verifiedPatch(c, exe, required(c, f));
            verified.add(copy);
            lines.add("exe_patch " + copy.getAbsolutePath());
        }
        ModIntegrity.keepOnly(c, verified);
        p.check();
        File profile = new File(root(c), "profile.txt");
        write(profile, lines);
        p.step(Lang.f("%1$d mods, %2$d ROM patches, %3$d exe patches ready",
                plan.archives.size(), plan.rom.size(), plan.exe.size()));
        return profile;
    }

    private static int rank(List<String> known, String f) {
        for (int i = 0; i < known.size(); i++) if (f.equalsIgnoreCase(known.get(i))) return i;
        return known.size();
    }

    private static File cacheDir(Context c) {
        File d = new File(root(c), "cache");
        d.mkdirs();
        return d;
    }

    private static File extractedDir(File cache, File archive) {
        return new File(cache, "archive-" + archive.getName());
    }

    private static String stamp(File archive) {
        return archive.length() + " " + archive.lastModified();
    }

    /** True when the archive's extracted folder came from this exact file. */
    static boolean extracted(Context c, File archive) {
        return archive != null && extracted(extractedDir(cacheDir(c), archive), archive);
    }

    private static boolean extracted(File dir, File archive) {
        File mark = new File(dir, ".ff6recomp-source");
        try {
            return mark.isFile() && new String(Files.readAllBytes(mark.toPath()), StandardCharsets.UTF_8).equals(stamp(archive));
        } catch (IOException e) {
            return false;
        }
    }

    /** Writes extracted files and reports the bytes written through Progress.transfer, at most every 100 ms. */
    private static final class Writer {
        interface Source {
            int read(byte[] buffer) throws IOException;
        }

        private final String name;
        private final Progress progress;
        private final byte[] buf = new byte[1 << 16];
        private long total, done, shown;

        Writer(String name, Progress progress) {
            this.name = name;
            this.progress = progress;
        }

        void copy(Source in, File to) throws IOException {
            try (OutputStream o = new FileOutputStream(to)) {
                for (int n; (n = in.read(buf)) != -1; ) {
                    progress.check();
                    o.write(buf, 0, n);
                    done += n;
                    long now = System.nanoTime();
                    if (now - shown >= 100_000_000L) {
                        shown = now;
                        progress.transfer(name, done, total);
                    }
                }
            }
        }
    }

    /** Extract an archive once into cache/archive-<name>/ (atomically: a temp folder renamed). */
    static File extract(Context c, File archive, Progress p) throws IOException {
        File cache = cacheDir(c);
        // the download may be in a folder other apps can write: unchanged since it was saved?
        if (!extracted(extractedDir(cache, archive), archive)) ModIntegrity.check(c, archive);
        return extract(cache, archive, p);
    }

    static File extract(File cache, File archive, Progress p) throws IOException {
        File dir = extractedDir(cache, archive);
        if (extracted(dir, archive)) return dir;
        String stamp = stamp(archive);
        Files.createDirectories(cache.toPath());
        File tmp = Files.createTempDirectory(cache.toPath(), ".atma-").toFile().getCanonicalFile();
        Writer writer = new Writer(archive.getName(), p);
        try {
            if (AtmaOrder.key(archive.getName()).endsWith(".zip")) {
                try (ZipFile index = new ZipFile(archive)) {
                    for (Enumeration<? extends ZipEntry> e = index.entries(); e.hasMoreElements(); )
                        writer.total += Math.max(0, e.nextElement().getSize());
                }
                try (ZipInputStream z = new ZipInputStream(Files.newInputStream(archive.toPath()))) {
                    for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                        File out = entryFile(tmp, e.getName(), e.isDirectory(), p);
                        if (out != null) writer.copy(z::read, out);
                    }
                }
            } else {
                try (SevenZFile z = SevenZFile.builder().setFile(archive).setMaxMemoryLimitKb(AtmaDownloads.SEVEN_Z_MEMORY_KB).get()) {
                    for (SevenZArchiveEntry e : z.getEntries())
                        if (e.hasStream() && !e.isDirectory() && !e.isAntiItem()) writer.total += Math.max(0, e.getSize());
                    for (SevenZArchiveEntry e; (e = z.getNextEntry()) != null; ) {
                        if (e.isAntiItem()) continue;
                        File out = entryFile(tmp, e.getName(), e.isDirectory(), p);
                        if (out != null) writer.copy(z::read, out);
                    }
                }
            }
            p.check();
            p.transfer(archive.getName(), writer.done, writer.total);
            Files.write(new File(tmp, ".ff6recomp-source").toPath(), stamp.getBytes(StandardCharsets.UTF_8));
            deleteTree(dir);
            if (!tmp.renameTo(dir)) throw new IOException(Lang.t("Could not finish extracting the archive."));
            return dir;
        } catch (IOException e) {
            p.check();
            throw new IOException(archive.getName() + " · " + e.getMessage(), e);
        } finally {
            deleteTree(tmp);
        }
    }

    private static File entryFile(File root, String path, boolean directory, Progress progress) throws IOException {
        progress.check();
        if (path == null || path.isEmpty()) throw new IOException(Lang.t("Archive entry has no filename."));
        String name = path.replace('\\', '/');
        File out = new File(root, name).getCanonicalFile();
        if (name.startsWith("/") || name.contains(":") || name.length() > 900 || name.split("/").length > 32
                || !out.toPath().startsWith(root.toPath()) || out.equals(root)
                || out.getName().startsWith(".ff6recomp")) {
            throw new IOException(Lang.f("Invalid archive path %s", name));
        }
        Files.createDirectories((directory ? out : out.getParentFile()).toPath());
        return directory ? null : out;
    }

    /** obb/misc/rom.bin.gz: the player's ROM (from main.obb) with the ROM patches applied. */
    private static File patchedRom(Context c, File gameDir, File cache, List<String> patches, Progress p) throws IOException {
        File dir = new File(cache, "_rom"), out = new File(dir, "obb/misc/rom.bin.gz"), mark = new File(dir, ".ff6recomp-source");
        File obb = new File(gameDir, "main.obb");
        StringBuilder key = new StringBuilder(obb.getCanonicalPath()).append(' ').append(obb.length()).append(' ').append(obb.lastModified());
        for (String f : patches) {
            File patch = required(c, f);
            key.append(' ').append(f).append(':').append(patch.length()).append(':').append(patch.lastModified());
        }
        if (out.isFile() && mark.isFile() && new String(Files.readAllBytes(mark.toPath()), StandardCharsets.UTF_8).contentEquals(key)) return dir;
        p.step(Lang.f("Patching the game's ROM (%s)…", String.join(", ", patches)));
        for (String f : patches) ModIntegrity.check(c, required(c, f));
        byte[] gz;
        try (ObbReader r = new ObbReader(obb)) {
            gz = r.read("misc/rom.bin.gz");
        }
        if (gz == null) throw new IOException("main.obb has no misc/rom.bin.gz");
        byte[] romBytes = gunzip(gz);
        for (String f : patches) romBytes = Ips.apply(romBytes, Files.readAllBytes(required(c, f).toPath()));
        out.getParentFile().mkdirs();
        File tmp = File.createTempFile(".rom-", ".tmp", out.getParentFile());
        try {
            try (OutputStream o = new GZIPOutputStream(new FileOutputStream(tmp))) {
                o.write(romBytes);
            }
            p.check();
            Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            Files.write(mark.toPath(), key.toString().getBytes(StandardCharsets.UTF_8));
        } finally {
            tmp.delete();
        }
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
        File[] kids = Files.isSymbolicLink(f.toPath()) ? null : f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
