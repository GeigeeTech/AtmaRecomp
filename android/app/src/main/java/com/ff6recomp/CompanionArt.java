package com.ff6recomp;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Character portraits for the companion, read from the player's own game: a mod's copy when one
 * of the selected mods replaces it (the profile's overlay folders, highest priority first, as the
 * game itself looks them up), otherwise main.obb. Graphic g's portrait is
 * Graphic/Ui/Face_M/F_&lt;g&gt;000_M.png, the size the game's save screens use. Nothing ships with the app.
 */
final class CompanionArt {
    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final Map<Integer, Bitmap> faces = new HashMap<>();
    private final Set<Integer> requested = new HashSet<>();
    private final List<File> overlays = new ArrayList<>();
    private final File obb;

    CompanionArt(String gameDir, String profile) {
        obb = gameDir == null || gameDir.isEmpty() ? null : new File(gameDir, "main.obb");
        if (profile == null || profile.isEmpty()) return;
        try {
            for (String line : Files.readAllLines(new File(profile).toPath(), StandardCharsets.UTF_8)) {
                if (line.startsWith("overlay ")) overlays.add(new File(line.substring(8).trim()));
            }
        } catch (IOException ignored) {
            // the game's own portraits
        }
    }

    /** The portrait, or null while it loads (then done runs on the loader thread) or if there is none. */
    synchronized Bitmap face(int gfx, Runnable done) {
        if (gfx < 0 || gfx > 0x13) return null;
        Bitmap b = faces.get(gfx);
        if (b != null || !requested.add(gfx)) return b;
        loader.execute(() -> {
            Bitmap loaded = load(String.format(Locale.ROOT, "Graphic/Ui/Face_M/F_%02x000_M.png", gfx));
            synchronized (this) {
                if (loaded != null) faces.put(gfx, loaded);
            }
            if (loaded != null) done.run();
        });
        return null;
    }

    private Bitmap load(String name) {
        try {
            for (File dir : overlays) {
                File f = new File(dir, "obb/" + name);
                if (f.isFile()) return BitmapFactory.decodeFile(f.getPath());
            }
            if (obb == null || !obb.isFile()) return null;
            try (ObbReader r = new ObbReader(obb)) {
                byte[] png = r.read(name);
                return png == null ? null : BitmapFactory.decodeByteArray(png, 0, png.length);
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    void close() {
        loader.shutdownNow();
    }
}
