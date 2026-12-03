package com.ff6recomp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * A mod preview picture, as big as its box allows. Atma Weapon's pictures come in every size, from
 * 44x48 character sprites to 1442x961 screens and the 1024x2714 tower of the final battle, so a
 * plain ImageView either leaves the sprites a few dozen pixels tall or blurs them. Here pixel art
 * (the sprites, sprite sheets, small fonts) grows by whole pixels with sharp edges, and everything
 * else is fitted smoothly, up or down.
 */
final class PreviewPicture extends View {
    /** Pictures no bigger than this are pixel art: enlarged by whole pixels, never smoothed. */
    private static final int PIXEL_ART = 320;
    private final Paint paint = new Paint(Paint.DITHER_FLAG);
    private final RectF target = new RectF();
    private Bitmap bitmap;

    PreviewPicture(Context c) {
        super(c);
    }

    void set(Bitmap b) {
        bitmap = b;
        invalidate();
    }

    Bitmap bitmap() {
        return bitmap;
    }

    static boolean pixelArt(Bitmap b) {
        return Math.max(b.getWidth(), b.getHeight()) <= PIXEL_ART;
    }

    /** The scale a picture shows at in a box: fitted, and for pixel art from twice up a whole number,
     *  so every source pixel becomes the same square of screen pixels. */
    static float scale(Bitmap b, int boxWidth, int boxHeight) {
        if (b == null || b.getWidth() <= 0 || b.getHeight() <= 0 || boxWidth <= 0 || boxHeight <= 0) return 0;
        float fit = Math.min((float) boxWidth / b.getWidth(), (float) boxHeight / b.getHeight());
        return pixelArt(b) && fit >= 2 ? (float) Math.floor(fit) : fit;
    }

    /** Whether a before-and-after pair shows bigger one above the other (each in a stackW x stackH
     *  box) than side by side (sideW x sideH each); the smaller of the two pictures decides. Wide
     *  pictures (battle portrait rows, fonts, menu bars) stack; screens and sprites sit side by side. */
    static boolean stack(Bitmap a, Bitmap b, int sideW, int sideH, int stackW, int stackH) {
        float side = Float.MAX_VALUE, stacked = Float.MAX_VALUE;
        for (Bitmap p : new Bitmap[] {a, b}) {
            if (p == null || p.getWidth() <= 0 || p.getHeight() <= 0) continue;
            side = Math.min(side, scale(p, sideW, sideH));
            stacked = Math.min(stacked, scale(p, stackW, stackH));
        }
        return side != Float.MAX_VALUE && stacked > side * 1.05f;
    }

    /** The widest aspect of a pair, for deciding before there is a box to measure. */
    static float aspect(Bitmap a, Bitmap b) {
        float wide = 0;
        for (Bitmap p : new Bitmap[] {a, b})
            if (p != null && p.getHeight() > 0) wide = Math.max(wide, (float) p.getWidth() / p.getHeight());
        return wide;
    }

    @Override protected void onDraw(Canvas c) {
        if (bitmap == null || bitmap.isRecycled()) return;
        int w = getWidth() - getPaddingLeft() - getPaddingRight();
        int h = getHeight() - getPaddingTop() - getPaddingBottom();
        float s = scale(bitmap, w, h);
        if (s <= 0) return;
        float dw = bitmap.getWidth() * s, dh = bitmap.getHeight() * s;
        float left = getPaddingLeft() + Math.round((w - dw) / 2), top = getPaddingTop() + Math.round((h - dh) / 2);
        target.set(left, top, left + dw, top + dh);
        paint.setFilterBitmap(!(pixelArt(bitmap) && s >= 1 && s == (float) Math.floor(s)));
        c.drawBitmap(bitmap, null, target, paint);
    }
}
