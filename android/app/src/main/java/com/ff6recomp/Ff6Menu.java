package com.ff6recomp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** The launcher's FF6 look: the game's blue menu windows, the white glove cursor and the party panel. */
final class Ff6Menu {
    static final int WIN_TOP = 0xFF3B52BE, WIN_BOTTOM = 0xFF101B66, FRAME = 0xFFE4E7F4, FRAME_DARK = 0xFF2A3478,
            TEXT = 0xFFFFFFFF, LABEL = 0xFF7FD3FF, GOLD = 0xFFF2CF6E, DISABLED = 0xFF8A90B0, BACKDROP = 0xFF070B24;

    private Ff6Menu() {}

    /** An FF6 window: a blue gradient inside a light frame with a dark inner line. */
    static android.graphics.drawable.Drawable window(Context c) {
        float d = c.getResources().getDisplayMetrics().density;
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {WIN_TOP, WIN_BOTTOM});
        fill.setCornerRadius(8 * d);
        fill.setStroke(Math.round(3 * d), FRAME);
        GradientDrawable inner = new GradientDrawable();
        inner.setColor(0);
        inner.setCornerRadius(6 * d);
        inner.setStroke(Math.max(1, Math.round(d)), FRAME_DARK);
        LayerDrawable l = new LayerDrawable(new android.graphics.drawable.Drawable[] {fill, inner});
        int in = Math.round(4 * d);
        l.setLayerInset(1, in, in, in, in);
        return l;
    }

    /** A button in the same look: a small FF6 window with bold white text. */
    static android.widget.Button button(Context c, String label, View.OnClickListener action) {
        android.widget.Button b = new android.widget.Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(new android.content.res.ColorStateList(
                new int[][] {{-android.R.attr.state_enabled}, {}}, new int[] {DISABLED, TEXT}));
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setShadowLayer(2, 2, 2, 0xC0000000);
        b.setBackground(window(c));
        float d = c.getResources().getDisplayMetrics().density;
        b.setPadding(Math.round(18 * d), Math.round(8 * d), Math.round(18 * d), Math.round(8 * d));
        b.setMinHeight(Math.round(48 * d));
        b.setStateListAnimator(null);
        if (action != null) b.setOnClickListener(action);
        return b;
    }

    /** A picture full screen (tap to close): small pixel art stays sharp when enlarged. */
    static void fullscreen(android.app.Activity a, Bitmap bitmap, String caption) {
        if (bitmap == null) return;
        android.app.Dialog d = new android.app.Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(0xFF000000);
        android.widget.ImageView image = new android.widget.ImageView(a);
        android.graphics.drawable.BitmapDrawable drawable = new android.graphics.drawable.BitmapDrawable(a.getResources(), bitmap);
        drawable.setFilterBitmap(bitmap.getWidth() > 240);
        image.setImageDrawable(drawable);
        image.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        col.addView(image, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView label = text(a, caption + "   ·   tap to close", 16, LABEL, true);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, 8, 0, 16);
        col.addView(label);
        col.setOnClickListener(v -> d.dismiss());
        d.setContentView(col);
        d.show();
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        t.setShadowLayer(2, 2, 2, 0xC0000000);           // FF6's text shadow
        return t;
    }

    /** The game's pointing glove, drawn when its row is focused or chosen. */
    static final class Glove extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean shown;

        Glove(Context c) {
            super(c);
        }

        @Override protected void onDraw(Canvas c) {
            if (!shown) return;
            float w = getWidth(), h = getHeight(), s = Math.min(w / 1.6f, h);
            float x = (w - 1.5f * s) / 2, y = (h - 0.7f * s) / 2;
            Path glove = new Path();
            glove.addRoundRect(new RectF(x, y, x + 0.75f * s, y + 0.7f * s), 0.22f * s, 0.22f * s, Path.Direction.CW);
            glove.addRoundRect(new RectF(x + 0.55f * s, y + 0.06f * s, x + 1.5f * s, y + 0.3f * s), 0.12f * s, 0.12f * s, Path.Direction.CW);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFFFFFF);
            c.drawPath(glove, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1.5f, s * 0.06f));
            p.setColor(0xFF20243A);
            c.drawPath(glove, p);
            for (int i = 1; i <= 2; i++) {                // the folded fingers
                float fy = y + 0.3f * s + i * 0.13f * s;
                c.drawLine(x + 0.3f * s, fy, x + 0.72f * s, fy, p);
            }
        }
    }

    /** A command row: the glove's place, then the label. */
    static final class Row extends LinearLayout {
        final Glove glove;
        final TextView label;
        private boolean chosen;
        /** Called when the controller's focus arrives here (the menu moves its glove). */
        Runnable onFocused;

        Row(Context c, String title, float sp, int color) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            float d = c.getResources().getDisplayMetrics().density;
            glove = new Glove(c);
            addView(glove, new LayoutParams(Math.round(40 * d), Math.round(28 * d)));
            label = text(c, title, sp, color, true);
            LayoutParams lp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
            lp.leftMargin = Math.round(8 * d);
            addView(label, lp);
            setPadding(0, Math.round(6 * d), Math.round(8 * d), Math.round(6 * d));
            setFocusable(true);
            setClickable(true);
            setOnFocusChangeListener((v, focus) -> {
                if (focus && onFocused != null) onFocused.run();
                refresh();
            });
        }

        void setChosen(boolean chosen) {
            this.chosen = chosen;
            refresh();
        }

        /** Touch: the glove marks what was chosen. Controller: it follows the focus. */
        private void refresh() {
            glove.shown = isInTouchMode() ? chosen : isFocused();
            glove.invalidate();
        }

        @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
            super.onWindowFocusChanged(hasWindowFocus);
            refresh();
        }
    }

    /** The party as the game's menu shows it: portrait, name, HP, MP and level per member, and
     *  where, time, steps and gil underneath. Drawn from a save (SaveStates.Save). */
    static final class PartyPanel extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), bmp = new Paint(Paint.FILTER_BITMAP_FLAG);
        private SaveStates.Save save;
        private CompanionArt art;
        private CompanionData data = new CompanionData();
        private String empty = "";

        PartyPanel(Context c) {
            super(c);
        }

        void show(SaveStates.Save save, CompanionArt art, CompanionData data, String empty) {
            this.save = save;
            this.art = art;
            if (data != null) this.data = data;
            this.empty = empty;
            invalidate();
        }

        private void label(Canvas c, String s, float x, float y, float size, int color, Paint.Align a, boolean bold) {
            p.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            p.setTextSize(size);
            p.setTextAlign(a);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xC0000000);
            c.drawText(s, x + size * 0.07f, y + size * 0.07f, p);
            p.setColor(color);
            c.drawText(s, x, y, p);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
            if (save == null) {
                label(c, empty, w / 2, h / 2, 16 * d, LABEL, Paint.Align.CENTER, false);
                return;
            }
            int rows = Math.min(4, save.party.size());
            float footer = 64 * d, rowH = Math.min((h - footer) / 4, 120 * d);
            for (int i = 0; i < rows; i++) {
                SaveStates.Member m = save.party.get(i);
                float top = i * rowH, size = rowH - 16 * d;
                RectF face = new RectF(8 * d, top + 8 * d, 8 * d + size, top + 8 * d + size);
                Bitmap b = art == null ? null : art.face(m.gfx, this::postInvalidate);
                if (b != null) c.drawBitmap(b, null, face, bmp);
                else {
                    p.setShader(new LinearGradient(0, face.top, 0, face.bottom, 0xFF3A4EA8, 0xFF141C58, Shader.TileMode.CLAMP));
                    p.setStyle(Paint.Style.FILL);
                    c.drawRect(face, p);
                    p.setShader(null);
                    label(c, m.name.isEmpty() ? "?" : m.name.substring(0, 1), face.centerX(), face.centerY() + 10 * d,
                            28 * d, LABEL, Paint.Align.CENTER, true);
                }
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2 * d);
                p.setColor(FRAME);
                c.drawRect(face, p);
                float x = face.right + 18 * d, col2 = x + Math.min(240 * d, (w - x) * 0.42f), right = w - 12 * d;
                float s = Math.min(19 * d, rowH * 0.2f);
                label(c, m.name, x, top + rowH * 0.36f, s, TEXT, Paint.Align.LEFT, true);
                label(c, "Lv.", x, top + rowH * 0.68f, s, LABEL, Paint.Align.LEFT, true);
                label(c, String.valueOf(m.level), x + 70 * d, top + rowH * 0.68f, s, TEXT, Paint.Align.RIGHT, true);
                label(c, "HP", col2, top + rowH * 0.36f, s, LABEL, Paint.Align.LEFT, true);
                label(c, m.hp + " / " + m.maxHp, right, top + rowH * 0.36f, s, TEXT, Paint.Align.RIGHT, true);
                if (m.maxMp > 0) {
                    label(c, "MP", col2, top + rowH * 0.68f, s, LABEL, Paint.Align.LEFT, true);
                    label(c, m.mp + " / " + m.maxMp, right, top + rowH * 0.68f, s, TEXT, Paint.Align.RIGHT, true);
                }
                p.setColor(0x60FFFFFF);
                p.setStrokeWidth(Math.max(1, d));
                if (i < rows - 1) c.drawLine(8 * d, top + rowH - 1, w - 8 * d, top + rowH - 1, p);
            }
            // where, time, steps and gil
            float y = h - footer + 26 * d, s = 16 * d;
            label(c, data.place(save.map), 10 * d, y, s, TEXT, Paint.Align.LEFT, true);
            label(c, save.title + (save.savedAt > 0 ? "  ·  " + java.text.DateFormat.getDateTimeInstance(
                    java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(new java.util.Date(save.savedAt * 1000)) : ""),
                    w - 10 * d, y, 13 * d, LABEL, Paint.Align.RIGHT, false);
            y += 28 * d;
            label(c, "Time", 10 * d, y, s, LABEL, Paint.Align.LEFT, true);
            label(c, save.time(), 70 * d, y, s, TEXT, Paint.Align.LEFT, true);
            label(c, "Steps", w * 0.38f, y, s, LABEL, Paint.Align.LEFT, true);
            label(c, String.format(Locale.US, "%,d", save.steps), w * 0.38f + 66 * d, y, s, TEXT, Paint.Align.LEFT, true);
            label(c, "Gil", w * 0.7f, y, s, LABEL, Paint.Align.LEFT, true);
            label(c, String.format(Locale.US, "%,d", save.gil), w - 10 * d, y, s, GOLD, Paint.Align.RIGHT, true);
        }
    }
}
