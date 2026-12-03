package com.ff6recomp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;

import java.util.Random;

/**
 * Behind the launcher: the game's menu wallpaper (LauncherWallpaper) slowly panning, darkened
 * toward the menu side so text stays readable, with a few motes of light drifting up. Without a
 * wallpaper (before setup), a night-blue sky. Still when the system's animations are off, and
 * paused while hidden.
 */
final class LauncherBackdrop extends View {
    private static final int MOTES = 26;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final float[] moteX = new float[MOTES], moteY = new float[MOTES], moteSpeed = new float[MOTES],
            moteSize = new float[MOTES], motePhase = new float[MOTES];
    private final boolean animate;
    private Bitmap wallpaper;
    private long fadeStart;
    private Shader shade, sky, vignette;
    private int shadeW, shadeH;

    LauncherBackdrop(Context c) {
        super(c);
        float scale = Settings.Global.getFloat(c.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        animate = scale > 0;
        Random r = new Random(6);
        for (int i = 0; i < MOTES; i++) {
            moteX[i] = r.nextFloat();
            moteY[i] = r.nextFloat();
            moteSpeed[i] = 0.004f + r.nextFloat() * 0.01f;      // screen heights a second
            moteSize[i] = 0.6f + r.nextFloat() * 1.6f;
            motePhase[i] = r.nextFloat() * 6.28f;
        }
    }

    void setWallpaper(Bitmap b) {
        if (b == wallpaper) return;
        wallpaper = b;
        fadeStart = SystemClock.uptimeMillis();
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        sky = null;
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
        long now = SystemClock.uptimeMillis();
        if (sky == null || shadeW != (int) w || shadeH != (int) h) {
            sky = new LinearGradient(0, 0, w * 0.3f, h, 0xFF0D1748, 0xFF03050F, Shader.TileMode.CLAMP);
            // the menu side (left) darker, so its text reads over any wallpaper
            shade = new LinearGradient(0, 0, w, 0, new int[] {0xD0040714, 0x98040714, 0x48040714, 0x30040714},
                    new float[] {0f, 0.34f, 0.62f, 1f}, Shader.TileMode.CLAMP);
            vignette = new RadialGradient(w * 0.6f, h * 0.45f, Math.max(w, h) * 0.75f,
                    new int[] {0x00000000, 0x00000000, 0x90000000}, new float[] {0f, 0.6f, 1f}, Shader.TileMode.CLAMP);
            shadeW = (int) w;
            shadeH = (int) h;
        }
        paint.setShader(sky);
        c.drawRect(0, 0, w, h, paint);
        paint.setShader(null);
        if (wallpaper != null) {
            // cover the view, with a slow drift across the spare width (a minute each way)
            float s = Math.max(w / wallpaper.getWidth(), h / wallpaper.getHeight()) * 1.08f;
            float bw = wallpaper.getWidth() * s, bh = wallpaper.getHeight() * s;
            double t = animate ? now / 60000.0 * Math.PI : 0.5 * Math.PI;
            float x = (float) ((w - bw) * (0.5 + 0.5 * Math.sin(t))), y = (h - bh) / 2;
            int alpha = animate ? (int) Math.min(255, (now - fadeStart) * 255 / 700) : 255;
            paint.setAlpha(alpha);
            c.drawBitmap(wallpaper, null, new RectF(x, y, x + bw, y + bh), paint);
            paint.setAlpha(255);
        }
        paint.setShader(shade);
        c.drawRect(0, 0, w, h, paint);
        paint.setShader(null);
        paint.setShader(vignette);
        c.drawRect(0, 0, w, h, paint);
        paint.setShader(null);
        // motes of light, drifting up and twinkling
        for (int i = 0; i < MOTES; i++) {
            float age = animate ? now / 1000f : 0;
            float my = (moteY[i] - age * moteSpeed[i]) % 1f;
            if (my < 0) my += 1f;
            float mx = moteX[i] + 0.01f * (float) Math.sin(age * 0.5f + motePhase[i]);
            float tw = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(age * 1.7f + motePhase[i]));
            paint.setColor(i % 3 == 0 ? 0xFFF2CF6E : 0xFFCFE8FF);
            paint.setAlpha((int) (110 * tw));
            c.drawCircle(mx * w, my * h, moteSize[i] * d, paint);
        }
        paint.setAlpha(255);
        if (animate && isShown()) postInvalidateDelayed(33);           // about 30 frames a second
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible) invalidate();
    }
}
