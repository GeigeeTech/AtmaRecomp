package com.ff6recomp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * The launcher's backdrop: one of the game's six menu wallpapers (Yoshitaka Amano's art, as the
 * game's Config > Wallpaper shows it), read from the player's own main.obb (or a mod's copy) and
 * never shipped. Each is Flb/Ui/Common/Common_Bg_Wallpaper_&lt;a-f&gt;.flb.gz: an "FLBD0101" file whose
 * image chunk ("IMCH" at 0x28) holds a 1024x720 texture from 0x60, four bytes a pixel in A R G B
 * order. The full scene is the lower 1000x508 of it; the rows above are pieces the game animates.
 * The crop is cached as a JPEG in the app's cache, keyed by main.obb's size and date.
 */
final class LauncherWallpaper {
    static final int COUNT = 6;
    private static final int TEX_W = 1024, TEX_H = 720, PIXELS = 0x60;
    private static final int CROP_X = 24, CROP_Y = 212, CROP_W = TEX_W - CROP_X, CROP_H = TEX_H - CROP_Y;

    private LauncherWallpaper() {}

    /** Wallpaper `index` (0-5), or null when the game folder has none we can read. Slow: not on the UI thread. */
    static Bitmap load(Context context, String gameDir, String profile, int index) {
        if (gameDir == null || index < 0 || index > 5) return null;
        File obb = new File(gameDir, "main.obb");
        String name = "Flb/Ui/Common/Common_Bg_Wallpaper_" + (char) ('a' + index) + ".flb.gz";
        File override = overlay(profile, name);
        File source = override != null ? override : obb;
        if (!source.isFile()) return null;
        File cache = new File(context.getCacheDir(), "wallpaper-" + index + "-" + source.length() + "-"
                + source.lastModified() + (override != null ? "-mod" : "") + ".jpg");
        if (cache.isFile()) {
            Bitmap b = BitmapFactory.decodeFile(cache.getPath());
            if (b != null) return b;
        }
        try {
            byte[] gz;
            if (override != null) gz = Files.readAllBytes(override.toPath());
            else try (ObbReader r = new ObbReader(obb)) {
                gz = r.read(name);
            }
            Bitmap b = gz == null ? null : decode(gunzip(gz));
            if (b == null) return null;
            clearOldCaches(context, index);
            try (FileOutputStream out = new FileOutputStream(cache)) {
                b.compress(Bitmap.CompressFormat.JPEG, 90, out);
            } catch (IOException ignored) {
                // the backdrop works without its cache
            }
            return b;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    /** The newest copy a selected mod puts in the game's obb/ folder, as the game looks it up. */
    private static File overlay(String profile, String name) {
        if (profile == null || profile.isEmpty()) return null;
        try {
            List<File> dirs = new ArrayList<>();
            for (String line : Files.readAllLines(new File(profile).toPath(), StandardCharsets.UTF_8)) {
                if (line.startsWith("overlay ")) dirs.add(new File(line.substring(8).trim()));
            }
            for (File dir : dirs) {
                File f = new File(dir, "obb/" + name);
                if (f.isFile()) return f;
            }
        } catch (IOException ignored) {
            // no profile: main.obb
        }
        return null;
    }

    private static byte[] gunzip(byte[] gz) throws IOException {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(gz))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(PIXELS + TEX_W * TEX_H * 4 + 4096);
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    /** The scene from an FLB wallpaper, or null if this file is laid out differently. */
    static Bitmap decode(byte[] flb) {
        if (flb.length < PIXELS + TEX_W * TEX_H * 4) return null;
        if (!new String(flb, 0, 8, StandardCharsets.US_ASCII).equals("FLBD0101")) return null;
        if (!new String(flb, 0x28, 4, StandardCharsets.US_ASCII).equals("IMCH")) return null;
        IntBuffer argb = ByteBuffer.wrap(flb, PIXELS, TEX_W * TEX_H * 4).slice().order(ByteOrder.BIG_ENDIAN).asIntBuffer();
        int[] pixels = new int[CROP_W * CROP_H];
        for (int y = 0; y < CROP_H; y++) {
            argb.position((CROP_Y + y) * TEX_W + CROP_X);
            argb.get(pixels, y * CROP_W, CROP_W);
        }
        for (int i = 0; i < pixels.length; i++) pixels[i] |= 0xFF000000;   // an opaque backdrop
        return Bitmap.createBitmap(pixels, CROP_W, CROP_H, Bitmap.Config.ARGB_8888);
    }

    private static void clearOldCaches(Context context, int index) {
        File[] old = context.getCacheDir().listFiles((dir, n) -> n.startsWith("wallpaper-" + index + "-"));
        if (old != null) for (File f : old) f.delete();
    }
}
