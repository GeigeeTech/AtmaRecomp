package com.ff6recomp;

import android.app.ActivityManager;
import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Builds and caches the native game in app-private storage. The APK carries the host and tools. */
final class DeviceBuild {
    private static final String KIT = "ff6-device-kit";
    /** What the first build writes (the build kit, the lifted C and its objects), with room to spare. */
    static final long FIRST_BUILD_BYTES = 1536L << 20;
    private static final Pattern COUNT = Pattern.compile("\\((\\d+)/(\\d+)\\)");
    private static final Pattern COMPILED = Pattern.compile("Compiling game \\((\\d+)/(\\d+)\\)");
    /** Estimated build progress after translation. */
    private static final int TRANSLATED = 30;
    private static final long SYSTEM_MEMORY_RESERVE = 1024L << 20;
    private static final long MEMORY_PER_WORKER = 768L << 20;
    private static final int WORKER_KILLED = 75; // tools/build_on_device.py

    /**
     * Where the build is, for the launcher: what it is doing, a detail line, its share done
     * (0-100, or -1 while unknown), and whether it is translating FF6.exe (the long first build).
     * The estimate assigns 30% to translation, 69% to compilation and 1% to linking.
     */
    record Step(String label, String detail, int percent, boolean full) {}

    private DeviceBuild() {}

    static File logFile(Context context) {
        return new File(context.getExternalFilesDir(null), "logs/build.log");
    }

    static File workDir(Context context) {
        return new File(context.getFilesDir(), "device-build");
    }

    /** Written by the game (src/host/ff6_boot.c, range_taken) when Android uses addresses its build
     *  needs, or by chooseLayout before a first build. Kept for good: the shifted build runs
     *  whatever Android maps, and going back would compile the game again. */
    static File rangeMarker(Context context) {
        return new File(workDir(context), "low-memory-taken");
    }

    /** Whether this device's game is built with its memory at 64 GiB (src/host/guest_shift.h). */
    static boolean shifted(Context context) {
        return rangeMarker(context).isFile();
    }

    /** The game found its addresses taken and the build that avoids them has not been started yet. */
    static boolean needsShiftedBuild(Context context) {
        return shifted(context) && !new File(workDir(context), "shifted").isFile();
    }

    /** Before a build, off the main thread: a first build looks for a taken range itself. The
     *  normal build's library and objects go when a device leaves it: they can't run here. */
    static void chooseLayout(Context context) throws IOException {
        Path work = workDir(context).toPath();
        if (new File(context.getApplicationInfo().nativeLibraryDir, "libff6game.so").isFile()) return;
        if (!shifted(context)) {
            if (hasLibrary(context) || !NativeCore.gameRangeTaken()) return;
            Files.createDirectories(work);
            Files.write(rangeMarker(context).toPath(), "launcher\n".getBytes(StandardCharsets.US_ASCII));
        }
        if (!needsShiftedBuild(context)) return;
        File[] built = workDir(context).listFiles((dir, name) -> name.matches("libff6game-[0-9a-f]{64}\\.so"));
        if (built != null) for (File library : built) Files.deleteIfExists(library.toPath());
        if (Files.isDirectory(work.resolve("obj"))) deleteTree(work.resolve("obj"));
        Files.write(work.resolve("shifted"), new byte[0]);
    }

    static int workerBudget(int processors, long totalMemory, boolean lowRam, boolean fast) {
        int cpuBudget = Math.max(1, fast ? processors : processors / 2);
        long memoryBudget = Math.max(1, (totalMemory - SYSTEM_MEMORY_RESERVE) / MEMORY_PER_WORKER);
        return lowRam ? 1 : (int) Math.min(cpuBudget, memoryBudget);
    }

    /** Upper bound for the build. The build process also checks its own CPU affinity and free RAM. */
    static void jobs(Context context, boolean fast) {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        if (manager != null) manager.getMemoryInfo(memory);
        int jobs = workerBudget(Runtime.getRuntime().availableProcessors(), memory.totalMem,
                manager != null && manager.isLowRamDevice(), fast);
        File dir = workDir(context);
        try {
            Files.createDirectories(dir.toPath());
            Path temp = dir.toPath().resolve("jobs.tmp");
            Files.write(temp, String.valueOf(jobs).getBytes(StandardCharsets.US_ASCII));
            Files.move(temp, dir.toPath().resolve("jobs"), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException error) {
            Log.w(BuildInfo.LOG_TAG, "Could not set how many compiles the build runs", error);
        }
    }

    /** Whether a game library is already here (a developer build or an earlier device build). */
    static boolean hasLibrary(Context context) {
        if (new File(context.getApplicationInfo().nativeLibraryDir, "libff6game.so").isFile()) return true;
        File[] built = workDir(context).listFiles((dir, name) -> name.matches("libff6game-[0-9a-f]{64}\\.so"));
        return built != null && built.length > 0;
    }

    /** Bytes the build has already written (kept and reused by the next one). */
    static long workBytes(Context context) {
        try (Stream<Path> paths = Files.walk(workDir(context).toPath())) {
            return paths.filter(Files::isRegularFile).mapToLong(path -> path.toFile().length()).sum();
        } catch (IOException | RuntimeException error) {
            return 0;
        }
    }

    /** The launcher's words for the build script's status (tools/build_on_device.py). */
    static Step step(String status) {
        if (status.startsWith("Translating ")) {
            Matcher m = COUNT.matcher(status);
            boolean known = m.find();
            long done = known ? Long.parseLong(m.group(1)) : 0, total = known ? Math.max(1, Long.parseLong(m.group(2))) : 1;
            return new Step(Lang.mark("Translating the game"), known
                    ? Lang.f("%1$,d of %2$,d parts", Math.min(done, total), total) : Lang.t("Reading the program…"),
                    2 + (int) ((TRANSLATED - 2) * Math.min(done, total) / total), status.contains("FF6.exe"));
        }
        Matcher c = COMPILED.matcher(status);
        if (c.find()) {
            long done = Long.parseLong(c.group(1)), total = Math.max(1, Long.parseLong(c.group(2)));
            return new Step(Lang.mark("Compiling the game"), Lang.f("%1$,d of %2$,d files", done, total),
                    TRANSLATED + (int) ((99 - TRANSLATED) * Math.min(done, total) / total), false);
        }
        // the steps' names stay English (PlayJob reads them) and are looked up where they show
        if (status.startsWith("Linking")) return new Step(Lang.mark("Linking the game"), Lang.t("Almost there"), 99, false);
        if (status.startsWith("Retrying with one worker"))
            return new Step(Lang.mark("Retrying with one worker"), Lang.t("Completed build files will be reused."), -1, false);
        if (status.startsWith("Verifying")) return new Step(Lang.mark("Checking your game files"), "", -1, false);
        if (status.startsWith("Preparing the build kit")) return new Step(Lang.mark("Unpacking the build tools"), "", -1, false);
        if (status.startsWith("Removing old build kits")) return new Step(Lang.mark("Removing old build tools"), "", -1, false);
        return new Step(status.replace("…", "").trim(), "", -1, false);
    }

    static File prepare(Context context, File game, File profile, ModsPrep.Progress cancel,
                        Consumer<Step> progress) throws IOException {
        File nativeDir = new File(context.getApplicationInfo().nativeLibraryDir);
        File desktopLift = new File(nativeDir, "libff6game.so");
        if (desktopLift.isFile()) return desktopLift;          // explicit developer build

        Path work = workDir(context).toPath();
        Files.createDirectories(work);
        try (RandomAccessFile coordinator = new RandomAccessFile(work.resolve("launcher.lock").toFile(), "rw");
             FileLock lock = coordinator.getChannel().tryLock()) {
            if (lock == null) throw new IOException(Lang.t("A game build is already running."));
            Path kit = installKit(context, work, cancel, progress);
            removeOtherKits(kit, progress);
            return run(context, kit, nativeDir, game, profile, work, cancel, progress);
        } catch (OverlappingFileLockException error) {
            throw new IOException(Lang.t("A game build is already running."), error);
        }
    }

    private static Path installKit(Context context, Path work, ModsPrep.Progress cancel,
                                   Consumer<Step> progress) throws IOException {
        String version;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                context.getAssets().open(KIT + ".version"), StandardCharsets.US_ASCII))) {
            version = in.readLine();
        }
        if (version == null || !version.matches("[0-9a-f]{64}")) throw new IOException(Lang.t("The build kit version is invalid."));
        Path versions = work.resolve("kit");
        Path kit = versions.resolve(version);
        if (Files.isDirectory(kit)) return kit;

        progress.accept(step("Preparing the build kit…"));
        Files.createDirectories(versions);
        Path stage = Files.createTempDirectory(versions, "unpacking-");
        try {
            try (ZipInputStream zip = new ZipInputStream(context.getAssets().open(KIT + ".zip"))) {
                for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                    cancel.check();
                    Path path = stage.resolve(entry.getName()).normalize();
                    if (!path.startsWith(stage)) throw new IOException(Lang.t("The build kit contains an invalid path."));
                    if (entry.isDirectory()) Files.createDirectories(path);
                    else {
                        Files.createDirectories(path.getParent());
                        Files.copy(zip, path);
                    }
                }
            }
            Files.move(stage, kit, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            if (Files.isDirectory(stage)) deleteTree(stage);
        }
        return kit;
    }

    /** Each APK update with a new kit unpacks it beside the old ones (about 90 MB each). Only the
     *  APK's own kit is used again, so the rest (and interrupted unpacks) go. The caller holds the
     *  launcher lock: no build is using them. Storage only, so a failure does not stop Play. */
    private static void removeOtherKits(Path kit, Consumer<Step> progress) {
        List<Path> old;
        try (Stream<Path> entries = Files.list(kit.getParent())) {
            old = entries.filter(entry -> !entry.equals(kit)).collect(Collectors.toList());
        } catch (IOException error) {
            Log.w(BuildInfo.LOG_TAG, "Could not list the build kits", error);
            return;
        }
        if (!old.isEmpty()) progress.accept(step("Removing old build kits…"));
        for (Path entry : old) {
            try {
                deleteTree(entry);
            } catch (IOException error) {
                Log.w(BuildInfo.LOG_TAG, "Could not remove the old build kit " + entry.getFileName(), error);
            }
        }
    }

    private static void deleteTree(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static File run(Context context, Path kit, File nativeDir, File game, File profile,
                            Path work, ModsPrep.Progress cancel, Consumer<Step> progress) throws IOException {
        File log = logFile(context);
        Files.createDirectories(log.toPath().getParent());
        Files.deleteIfExists(work.resolve("error"));
        Files.deleteIfExists(work.resolve("progress"));
        Files.deleteIfExists(work.resolve("result"));
        Files.createDirectories(context.getCacheDir().toPath());
        ProcessBuilder command = new ProcessBuilder(Arrays.asList(new File(nativeDir, "libpyrun.so").getPath(), "-u", "-B",
                kit.resolve("lift/tools/build_on_device.py").toString(), kit.toString(), nativeDir.getPath(),
                game.getAbsolutePath(), work.toString(), profile == null ? "" : profile.getAbsolutePath()));
        Map<String, String> env = command.environment();
        env.put("PYTHONHOME", kit.resolve("py").toString());
        env.put("PYTHONPATH", kit.resolve("lift/site").toString());
        env.put("PCRECOMP", kit.resolve("lift/pcrecomp").toString());
        env.put("LIBCAPSTONE_PATH", nativeDir.getPath());
        env.put("LD_LIBRARY_PATH", nativeDir.getPath());
        env.put("HOME", work.toString());
        env.put("TMPDIR", context.getCacheDir().getPath());
        if (shifted(context)) env.put("FF6_GUEST_SHIFT", "1");
        command.directory(work.toFile()).redirectErrorStream(true).redirectOutput(log);
        int exit = runCommand(command, work, cancel, progress);
        if (exit == WORKER_KILLED) {
            progress.accept(step("Retrying with one worker"));
            Files.deleteIfExists(work.resolve("error"));
            Files.deleteIfExists(work.resolve("progress"));
            env.put("FF6_BUILD_SERIAL", "1");
            command.redirectOutput(ProcessBuilder.Redirect.appendTo(log));
            exit = runCommand(command, work, cancel, progress);
        }
        if (exit != 0) {
            String error = read(work.resolve("error"));
            throw new IOException((error.isEmpty() ? Lang.t("The device build failed.") : error)
                    + " " + Lang.t("Open Game Files to see the build log."));
        }
        String result = read(work.resolve("result"));
        if (!result.matches("libff6game-[0-9a-f]{64}\\.so") || !Files.isRegularFile(work.resolve(result))) {
            throw new IOException(Lang.t("The build did not produce a game library."));
        }
        return work.resolve(result).toFile();
    }

    private static int runCommand(ProcessBuilder command, Path work, ModsPrep.Progress cancel,
                                  Consumer<Step> progress) throws IOException {
        cancel.check();
        Process process = command.start();
        try {
            Step last = null;
            while (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                cancel.check();
                String status = read(work.resolve("progress"));
                if (status.isEmpty()) continue;
                Step now = step(status);
                if (!now.equals(last)) {
                    progress.accept(now);
                    last = now;
                }
            }
            cancel.check();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException(Lang.t("Game build interrupted."));
        } finally {
            if (process.isAlive()) {
                process.destroy();
                try {
                    if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
                } catch (InterruptedException ignored) {
                    process.destroyForcibly();
                    Thread.currentThread().interrupt();
                }
            }
        }
        return process.exitValue();
    }

    private static String read(Path file) throws IOException {
        return Files.isRegularFile(file) ? new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim() : "";
    }
}
