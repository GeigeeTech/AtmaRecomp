package com.ff6recomp;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The world maps in the game's own art, for the companion map: main.obb's world/ground/ (a
 * selected mod's copies first, like CompanionArt). Each world is 16 x 16 images of 512 x 512 px,
 * world&lt;W&gt;0_ground&lt;row&gt;&lt;col&gt;.png, 32 px per world tile and transparent where the sea is;
 * the sea is a 128 px texture (4 tiles) tiled below. Which water image is which world's differs:
 * the game's own world00_water.png is red and world10_water.png blue, a world map mod has them
 * the other way round, so the bluer one is taken for the World of Balance.
 *
 * An overview of a whole world, 8 px per tile, is made once from the images (a few seconds) and
 * kept in the cache folder as a JPEG until the files change; close up, the images themselves are
 * read as the view needs them. Both on background threads.
 */
final class WorldArt {
    static final int CELL = 16;                         // world tiles per image
    static final int OVERVIEW_TILE = 8;                 // overview px per world tile
    /** cell(): no image there, only sea. */
    static final Bitmap SEA = Bitmap.createBitmap(1, 1, Bitmap.Config.ALPHA_8);
    private static final int OVERVIEW = 256 * OVERVIEW_TILE;
    private static final String[] WATER = {"world/ground/world00_water.png", "world/ground/world10_water.png"};
    private static final int[] SEA_COLOR = {0xFF1F2F86, 0xFF862F1F};

    private final CompanionArt files;
    private final File cache;
    private final ExecutorService overviewLoader = Executors.newSingleThreadExecutor();
    private final ExecutorService cellLoader = Executors.newSingleThreadExecutor();
    private final Bitmap[] overviews = new Bitmap[2], waters = new Bitmap[2];
    private final BitmapShader[] seas = new BitmapShader[2];
    private final boolean[] asked = new boolean[2];
    private final Matrix seaMatrix = new Matrix();
    private final LruCache<String, Bitmap> cells = new LruCache<String, Bitmap>(40 << 20) {
        @Override protected int sizeOf(String key, Bitmap b) {
            return b.getByteCount();
        }
    };
    /** Cells asked for, by the frame they were last asked in; older requests are dropped unread. */
    private final Map<String, Integer> wanted = new HashMap<>();
    private int frame;
    private ObbReader cellReader;                       // the cell thread's

    WorldArt(CompanionArt files, File cache) {
        this.files = files;
        this.cache = cache;
    }

    /** A new frame: cells not asked for since the last two are dropped from the queue. */
    synchronized void frame() {
        frame++;
    }

    /** World `world`'s overview, or null while it is made (then `done` runs, on another thread). */
    synchronized Bitmap overview(int world, Runnable done) {
        if (overviews[world] != null || asked[world]) return overviews[world];
        asked[world] = true;
        asked[1 - world] = false;                       // one world at a time: 8 MB each
        overviews[1 - world] = null;
        overviewLoader.execute(() -> {
            Bitmap water = water(world);
            Bitmap b = makeOverview(world, water);
            synchronized (this) {
                waters[world] = water;
                seas[world] = water == null ? null : new BitmapShader(water, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
                if (asked[world]) overviews[world] = b;
            }
            done.run();
        });
        return null;
    }

    /** The sea of `world` over `r`, on a map drawn at `tile` px per world tile whose origin is at ox, oy. */
    void drawSea(Canvas c, int world, float tile, float ox, float oy, RectF r, Paint p) {
        BitmapShader sea;
        Bitmap water;
        synchronized (this) {
            sea = seas[world];
            water = waters[world];
        }
        paintSea(c, sea, water, SEA_COLOR[world], tile, ox, oy, r, p, seaMatrix);
    }

    private static void paintSea(Canvas c, BitmapShader sea, Bitmap water, int color, float tile, float ox, float oy,
                                 RectF r, Paint p, Matrix m) {
        p.setStyle(Paint.Style.FILL);
        if (sea == null || water == null) {
            p.setShader(null);
            p.setColor(color);
            c.drawRect(r, p);
            return;
        }
        float k = tile * 4 / water.getWidth();
        m.setScale(k, k);
        m.postTranslate(ox, oy);
        sea.setLocalMatrix(m);
        p.setShader(sea);
        c.drawRect(r, p);
        p.setShader(null);
    }

    /** Ground image (row, col) of `world` at 1/`sample` size; SEA where there is none; null while it
     *  loads (then `done` runs, on another thread). */
    Bitmap cell(int world, int row, int col, int sample, Runnable done) {
        String key = world + "/" + row + "/" + col + "/" + sample;
        Bitmap b = cells.get(key);
        if (b != null) return b;
        synchronized (this) {
            boolean queued = wanted.containsKey(key);
            wanted.put(key, frame);
            if (queued) return null;
        }
        cellLoader.execute(() -> {
            synchronized (this) {
                Integer asked = wanted.get(key);
                if (asked == null || asked < frame - 2) {       // scrolled away meanwhile
                    wanted.remove(key);
                    return;
                }
            }
            Bitmap loaded = null;
            try {
                if (cellReader == null) cellReader = files.openObb();
                loaded = read(name(world, row, col), cellReader, sample);
            } catch (IOException | RuntimeException | OutOfMemoryError ignored) {
                // drawn as the overview
            }
            cells.put(key, loaded == null ? SEA : loaded);
            synchronized (this) {
                wanted.remove(key);
            }
            done.run();
        });
        return null;
    }

    /** World `world`'s sea: of the two water images, the bluer one is the World of Balance's. */
    private Bitmap water(int world) {
        Bitmap a = read(WATER[0], null, 1), b = read(WATER[1], null, 1);
        if (a == null || b == null) return a != null ? a : b;
        boolean aBluer = blueness(a) >= blueness(b);
        return (world == 0) == aBluer ? a : b;
    }

    private static long blueness(Bitmap b) {
        long sum = 0;
        for (int y = 0; y < b.getHeight(); y += 8) {
            for (int x = 0; x < b.getWidth(); x += 8) {
                int p = b.getPixel(x, y);
                sum += (p & 0xFF) - ((p >> 16) & 0xFF);
            }
        }
        return sum;
    }

    private static String name(int world, int row, int col) {
        return String.format(Locale.ROOT, "world/ground/world%d0_ground%02d%02d.png", world, row, col);
    }

    private Bitmap read(String name, ObbReader reader, int sample) {
        try {
            byte[] png;
            if (reader != null) {
                png = files.bytes(name, reader);
            } else {
                try (ObbReader r = files.openObb()) {
                    png = files.bytes(name, r);
                }
            }
            if (png == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(png, 0, png.length, o);
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    private Bitmap makeOverview(int world, Bitmap water) {
        String prefix = "worldmap" + world + "-";
        // "v2": the sea is picked by color; an overview cached before that may have the wrong one.
        File saved = new File(cache, prefix + "v2-" + files.sourceKey("world/ground") + ".jpg");
        BitmapFactory.Options opaque = new BitmapFactory.Options();
        opaque.inPreferredConfig = Bitmap.Config.RGB_565;
        if (saved.isFile()) {
            Bitmap b = BitmapFactory.decodeFile(saved.getPath(), opaque);
            if (b != null) return b;
        }
        Bitmap b;
        try {
            b = Bitmap.createBitmap(OVERVIEW, OVERVIEW, Bitmap.Config.RGB_565);
        } catch (OutOfMemoryError e) {
            return null;
        }
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        BitmapShader sea = water == null ? null : new BitmapShader(water, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        paintSea(c, sea, water, SEA_COLOR[world], OVERVIEW_TILE, 0, 0, new RectF(0, 0, OVERVIEW, OVERVIEW), p, new Matrix());
        int found = 0, size = CELL * OVERVIEW_TILE;
        try (ObbReader r = files.openObb()) {
            for (int row = 0; row < 16; row++) {
                for (int col = 0; col < 16; col++) {
                    byte[] png = files.bytes(name(world, row, col), r);
                    if (png == null) continue;
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inSampleSize = 512 / size;
                    Bitmap t = BitmapFactory.decodeByteArray(png, 0, png.length, o);
                    if (t == null) continue;
                    c.drawBitmap(t, null, new Rect(col * size, row * size, col * size + size, row * size + size), p);
                    t.recycle();
                    found++;
                }
            }
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            found = 0;
        }
        if (found == 0) {
            b.recycle();
            return null;
        }
        File[] old = cache == null ? null : cache.listFiles((dir, n) -> n.startsWith(prefix));
        if (old != null) for (File f : old) f.delete();
        if (cache != null) {
            File tmp = new File(cache, saved.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                b.compress(Bitmap.CompressFormat.JPEG, 90, out);
            } catch (IOException e) {
                tmp.delete();
            }
            if (tmp.isFile() && !tmp.renameTo(saved)) tmp.delete();
        }
        return b;
    }

    void close() {
        overviewLoader.shutdownNow();
        cellLoader.shutdownNow();
    }
}
