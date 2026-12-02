package com.ff6recomp;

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
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Builds and caches the native game in app-private storage. The APK carries the host and tools. */
final class DeviceBuild {
    private static final String KIT = "ff6-device-kit";

    private DeviceBuild() {}

    static File logFile(Context context) {
        return new File(context.getExternalFilesDir(null), "logs/build.log");
    }

    static File prepare(Context context, File game, File profile, ModsPrep.Progress cancel,
                        Consumer<String> progress) throws IOException {
        File nativeDir = new File(context.getApplicationInfo().nativeLibraryDir);
        File desktopLift = new File(nativeDir, "libff6game.so");
        if (desktopLift.isFile()) return desktopLift;          // explicit developer build

        Path work = context.getFilesDir().toPath().resolve("device-build");
        Files.createDirectories(work);
        try (RandomAccessFile coordinator = new RandomAccessFile(work.resolve("launcher.lock").toFile(), "rw");
             FileLock lock = coordinator.getChannel().tryLock()) {
            if (lock == null) throw new IOException("A game build is already running.");
            Path kit = installKit(context, work, cancel, progress);
            removeOtherKits(kit, progress);
            return run(context, kit, nativeDir, game, profile, work, cancel, progress);
        } catch (OverlappingFileLockException error) {
            throw new IOException("A game build is already running.", error);
        }
    }

    private static Path installKit(Context context, Path work, ModsPrep.Progress cancel,
                                   Consumer<String> progress) throws IOException {
        String version;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                context.getAssets().open(KIT + ".version"), StandardCharsets.US_ASCII))) {
            version = in.readLine();
        }
        if (version == null || !version.matches("[0-9a-f]{64}")) throw new IOException("The build kit version is invalid.");
        Path versions = work.resolve("kit");
        Path kit = versions.resolve(version);
        if (Files.isDirectory(kit)) return kit;

        progress.accept("Preparing the build kit…");
        Files.createDirectories(versions);
        Path stage = Files.createTempDirectory(versions, "unpacking-");
        try {
            try (ZipInputStream zip = new ZipInputStream(context.getAssets().open(KIT + ".zip"))) {
                for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                    cancel.check();
                    Path path = stage.resolve(entry.getName()).normalize();
                    if (!path.startsWith(stage)) throw new IOException("The build kit contains an invalid path.");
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
    private static void removeOtherKits(Path kit, Consumer<String> progress) {
        List<Path> old;
        try (Stream<Path> entries = Files.list(kit.getParent())) {
            old = entries.filter(entry -> !entry.equals(kit)).collect(Collectors.toList());
        } catch (IOException error) {
            Log.w("FF6Recomp", "Could not list the build kits", error);
            return;
        }
        if (!old.isEmpty()) progress.accept("Removing old build kits…");
        for (Path entry : old) {
            try {
                deleteTree(entry);
            } catch (IOException error) {
                Log.w("FF6Recomp", "Could not remove the old build kit " + entry.getFileName(), error);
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
                            Path work, ModsPrep.Progress cancel, Consumer<String> progress) throws IOException {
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
        command.directory(work.toFile()).redirectErrorStream(true).redirectOutput(log);
        cancel.check();
        Process process = command.start();
        try {
            String last = "";
            while (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                cancel.check();
                String status = read(work.resolve("progress"));
                if (!status.isEmpty() && !status.equals(last)) {
                    progress.accept(status);
                    last = status;
                }
            }
            cancel.check();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Game build interrupted.");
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
        if (process.exitValue() != 0) {
            String error = read(work.resolve("error"));
            throw new IOException((error.isEmpty() ? "The device build failed." : error)
                    + " Open Game Files to see the build log.");
        }
        String result = read(work.resolve("result"));
        if (!result.matches("libff6game-[0-9a-f]{64}\\.so") || !Files.isRegularFile(work.resolve(result))) {
            throw new IOException("The build did not produce a game library.");
        }
        return work.resolve(result).toFile();
    }

    private static String read(Path file) throws IOException {
        return Files.isRegularFile(file) ? new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim() : "";
    }
}
