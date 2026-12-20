package com.ff6recomp;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.StatFs;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Report a problem: one zip in Download/AtmaRecomp with everything a fix needs, for the player to
 * attach to GitHub's form or share:
 * - report.txt: BugReport's header (app, device, chip, GPU), free space, the settings (without
 *   anything that looks private), cheats, the mod selection and mod files, and Android's records
 *   of how the app's processes ended (crashes, ANRs, low memory, kills);
 * - the logs (game.log, build.log and any older ones), each with the header at its top;
 * - the traces Android kept for ANRs and the game's native crashes (Android 11+). A native crash of
 *   the launcher leaves only its record: its trace holds pieces of the memory where a Steam sign-in is.
 * The player's saves and game files are not included, and PrivatePaths hides their folders' names.
 */
final class ReportZip {
    record Saved(String name, Uri uri, int logs, int exits, int traces, long gameLogTime) {
    }

    /** Keys left out of the settings: anything that might be an account or a secret. */
    private static final Pattern PRIVATE = Pattern.compile("(?i).*(steam|token|pass|secret|account|login|cookie|guard|user).*");
    private static final String[] REASONS = {"unknown", "exit self", "signaled", "low memory", "crash", "native crash",
            "ANR", "initialization failure", "permission change", "excessive resource usage", "user requested",
            "user stopped", "dependency died", "other", "freezer", "package state change", "package updated"};
    private static final int MAX_LOG = 8 << 20, MAX_TRACE = 4 << 20, MAX_EXITS = 16;

    private ReportZip() {}

    /** IO thread. Writes the zip to Download/<folder> and returns its name and content Uri. */
    static Saved save(Context c, String folder) throws IOException {
        String name = c.getString(R.string.app_name) + " report "
                + new SimpleDateFormat("yyyy-MM-dd HHmmss", Locale.US).format(new Date()) + ".zip";
        ContentResolver cr = c.getContentResolver();
        Uri uri = null;
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IOException(Lang.t("Android did not create the file."));
            int logs, traces;
            List<ApplicationExitInfo> records = exits(c);
            File gameLog = new File(c.getExternalFilesDir(null), "logs/game.log");
            try (OutputStream out = cr.openOutputStream(uri)) {
                if (out == null) throw new IOException(Lang.t("Android did not open the file."));
                try (ZipOutputStream zip = new ZipOutputStream(out)) {
                    text(zip, "report.txt", report(c, records));
                    logs = logs(c, zip);
                    traces = traces(c, zip, records);
                }
            }
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, v, null, null);
            return new Saved(name, uri, logs, records.size(), traces, gameLog.isFile() && gameLog.length() > 0 ? gameLog.lastModified() : 0);
        } catch (IOException | RuntimeException error) {
            if (uri != null) try { cr.delete(uri, null, null); } catch (RuntimeException ignored) { }
            throw error;
        }
    }

    private static String report(Context c, List<ApplicationExitInfo> records) {
        PrivatePaths paths = new PrivatePaths(c);
        StringBuilder s = new StringBuilder(BugReport.header(c, "Problem report", new File("")));
        section(s, "Storage");
        s.append("App storage free: ").append(free(c.getFilesDir())).append('\n');
        File external = c.getExternalFilesDir(null);
        if (external != null) s.append("Shared storage free: ").append(free(external)).append('\n');
        File card = Storage.card(c);
        if (card != null) s.append("SD card free: ").append(free(card)).append('\n');
        int place = Storage.place(c);
        s.append("Game files and mods: ").append(place == Storage.DEFAULT ? "default folder"
                : "chosen folder, " + PrivatePaths.kind(Storage.root(c)) + (Storage.missing(c) ? " (can't be reached)" : "")).append('\n');
        if (place == Storage.CUSTOM) s.append("All files access: ").append(Storage.allFilesAccess(c)).append('\n');

        section(s, "Memory layout");
        ActivityManager am = c.getSystemService(ActivityManager.class);
        s.append("Java heap limit: ").append(am.getMemoryClass()).append(" MB, large ").append(am.getLargeMemoryClass()).append(" MB\n");
        s.append("The game's addresses (0x00400000-0x01E14000): ")
                .append(NativeCore.gameRangeTaken() ? "in use" : "free").append(" in the launcher's process\n");
        s.append("Game build: ").append(DeviceBuild.shifted(c) ? "shifted (memory at 64 GiB)" : "normal").append('\n');
        s.append("Low memory in the launcher's process:\n").append(NativeCore.lowMemory());

        section(s, "Launcher settings");
        prefs(s, paths, c.getSharedPreferences("ff6recomp", Context.MODE_PRIVATE));
        section(s, "Game settings");
        prefs(s, paths, c.getSharedPreferences("ff6game", Context.MODE_PRIVATE));
        section(s, "Companion");
        prefs(s, paths, c.getSharedPreferences("ff6companion", Context.MODE_PRIVATE));
        section(s, "Settings changed in game (settings_from_game.properties)");
        file(s, new File(c.getFilesDir(), "settings_from_game.properties"));
        section(s, "Cheats (cheats.json)");
        file(s, new File(c.getFilesDir(), "cheats.json"));

        section(s, "Mod selection (selection.txt)");
        File mods = ModsPrep.root(c);
        file(s, new File(mods, "selection.txt"));
        section(s, "Mod files");
        File home = Storage.modsHome(c);
        listing(s, new File(home, "Mods"));
        listing(s, new File(home, "Patches"));

        section(s, "How the app's processes ended (Android's records, newest first)");
        if (Build.VERSION.SDK_INT < 30) s.append("Android 11 or later keeps these.\n");
        else if (records.isEmpty()) s.append("None.\n");
        SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        for (ApplicationExitInfo e : records) {
            int r = e.getReason();
            s.append(time.format(new Date(e.getTimestamp()))).append("  ").append(e.getProcessName())
                    .append("  ").append(r >= 0 && r < REASONS.length ? REASONS[r] : "reason " + r)
                    .append(", status ").append(e.getStatus())
                    .append(", importance ").append(e.getImportance())
                    .append(", PSS ").append(e.getPss() / 1024).append(" MB, RSS ").append(e.getRss() / 1024).append(" MB");
            if (e.getDescription() != null) s.append("\n    ").append(e.getDescription());
            s.append('\n');
        }
        return paths.hide(s.toString());
    }

    private static void section(StringBuilder s, String title) {
        s.append('\n').append("== ").append(title).append(" ==\n");
    }

    private static String free(File dir) {
        try {
            StatFs f = new StatFs(dir.getPath());
            return String.format(Locale.US, "%.1f GB of %.1f GB", f.getAvailableBytes() / 1073741824.0, f.getTotalBytes() / 1073741824.0);
        } catch (IllegalArgumentException e) {
            return "unknown";
        }
    }

    private static void prefs(StringBuilder s, PrivatePaths paths, SharedPreferences p) {
        Map<String, ?> all = new TreeMap<>(p.getAll());
        if (all.isEmpty()) s.append("(empty)\n");
        for (Map.Entry<String, ?> e : all.entrySet()) {
            String value = PRIVATE.matcher(e.getKey()).matches() ? "(left out)" : paths.hide(String.valueOf(e.getValue()));
            if (value.length() > 300) value = value.substring(0, 300) + "…";
            s.append(e.getKey()).append(" = ").append(value.replace('\n', ' ')).append('\n');
        }
    }

    private static void file(StringBuilder s, File f) {
        if (!f.isFile()) {
            s.append("(none)\n");
            return;
        }
        if (f.length() > 64 * 1024) {
            s.append("(").append(f.length()).append(" bytes, too long to include)\n");
            return;
        }
        try {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
            s.append(text.isEmpty() ? "(empty)" : text).append('\n');
        } catch (IOException e) {
            s.append("(could not read: ").append(e.getMessage()).append(")\n");
        }
    }

    private static void listing(StringBuilder s, File dir) {
        File[] files = dir.listFiles();
        s.append(dir.getName()).append("/: ");
        if (files == null || files.length == 0) {
            s.append("(empty)\n");
            return;
        }
        s.append(files.length).append(files.length == 1 ? " file\n" : " files\n");
        Arrays.sort(files);
        for (File f : files) s.append("  ").append(f.getName()).append("  ").append(f.isDirectory() ? "(folder)" : f.length() + " bytes").append('\n');
    }

    /** Every log in logs/ (the newest first), the header at its top; a long log keeps its end. */
    private static int logs(Context c, ZipOutputStream zip) throws IOException {
        File[] files = new File(c.getExternalFilesDir(null), "logs").listFiles();
        if (files == null) return 0;
        int n = 0;
        for (File f : files) {
            if (!f.isFile() || f.length() == 0) continue;
            String title = f.getName().startsWith("build") ? "Build log" : f.getName().startsWith("game") ? "Game log" : f.getName();
            zip.putNextEntry(entry(f.getName().endsWith(".log") || f.getName().endsWith(".txt") ? f.getName() : f.getName() + ".txt", f.lastModified()));
            log(c, title, f, zip);
            zip.closeEntry();
            n++;
        }
        return n;
    }

    /** A log as it leaves the app: the header, then its text (a long one keeps its end), without the
     *  player's folder names. */
    static void log(Context c, String title, File f, OutputStream out) throws IOException {
        out.write(BugReport.header(c, title, f).getBytes(StandardCharsets.UTF_8));
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            long start = Math.max(0, in.length() - MAX_LOG);
            in.seek(start);
            byte[] text = new byte[(int) (in.length() - start)];
            in.readFully(text);
            int from = 0;
            if (start > 0) {            // from a whole line: half a path would not be recognized
                while (from < text.length && text[from++] != '\n') { }
                out.write(("[" + (start + from) + " earlier bytes left out]\n").getBytes(StandardCharsets.UTF_8));
            }
            out.write(new PrivatePaths(c).hide(Arrays.copyOfRange(text, from, text.length)));
        }
    }

    private static List<ApplicationExitInfo> exits(Context c) {
        if (Build.VERSION.SDK_INT < 30) return new ArrayList<>();
        try {
            return c.getSystemService(ActivityManager.class).getHistoricalProcessExitReasons(c.getPackageName(), 0, MAX_EXITS);
        } catch (RuntimeException e) {
            return new ArrayList<>();
        }
    }

    /** ANR traces (text) and the game's native crash tombstones (Android's protobuf). */
    private static int traces(Context c, ZipOutputStream zip, List<ApplicationExitInfo> records) throws IOException {
        int n = 0;
        PrivatePaths paths = new PrivatePaths(c);
        SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US);
        for (ApplicationExitInfo e : records) {
            int r = e.getReason();
            if (r != ApplicationExitInfo.REASON_ANR && r != ApplicationExitInfo.REASON_CRASH_NATIVE) continue;
            // only the launcher signs in to Steam, and a tombstone holds memory
            if (r == ApplicationExitInfo.REASON_CRASH_NATIVE && !e.getProcessName().endsWith(":game")) continue;
            try (InputStream in = e.getTraceInputStream()) {
                if (in == null) continue;
                String kind = r == ApplicationExitInfo.REASON_ANR ? "anr" : "tombstone";
                String process = e.getProcessName().replaceAll("[^A-Za-z0-9._-]", "_");
                zip.putNextEntry(entry("exits/" + time.format(new Date(e.getTimestamp())) + "-" + process + "-" + kind
                        + (r == ApplicationExitInfo.REASON_ANR ? ".txt" : ".pb"), e.getTimestamp()));
                ByteArrayOutputStream trace = new ByteArrayOutputStream();
                byte[] buf = new byte[1 << 16];
                for (int k; trace.size() < MAX_TRACE
                        && (k = in.read(buf, 0, Math.min(buf.length, MAX_TRACE - trace.size()))) > 0; ) trace.write(buf, 0, k);
                zip.write(paths.hide(trace.toByteArray()));
                zip.closeEntry();
                n++;
            } catch (IOException | RuntimeException unreadable) {
                // the record stays in report.txt
            }
        }
        return n;
    }

    private static void text(ZipOutputStream zip, String name, String text) throws IOException {
        zip.putNextEntry(entry(name, System.currentTimeMillis()));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static ZipEntry entry(String name, long time) {
        ZipEntry e = new ZipEntry(name);
        e.setTime(time);
        return e;
    }
}
