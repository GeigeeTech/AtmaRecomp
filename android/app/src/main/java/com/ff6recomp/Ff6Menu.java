package com.ff6recomp;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * The launcher's look: Final Fantasy's menu windows made modern. Deep navy glass with a fine gold
 * frame, serif commands with the game's pointing glove, and the party drawn as the game's menu
 * shows it. The Mods screens use the same pieces.
 */
final class Ff6Menu {
    static final int WIN_TOP = 0xC41A2766, WIN_BOTTOM = 0xD6070D2E, FRAME = 0xCCD8BC74, FRAME_DARK = 0x33FFFFFF,
            TEXT = 0xFFFFFFFF, LABEL = 0xFF8ED6FF, GOLD = 0xFFF2CF6E, DISABLED = 0xFF7A82A6, BACKDROP = 0xFF050816,
            HIGHLIGHT = 0x40F2CF6E, ERROR = 0xFFFF8A80, HP = 0xFF6FE39A, MP = 0xFF6FB6FF;
    static final Typeface SERIF = Typeface.create("serif", Typeface.BOLD), SANS = Typeface.DEFAULT,
            SANS_BOLD = Typeface.DEFAULT_BOLD;

    private Ff6Menu() {}

    static float density(Context c) {
        return c.getResources().getDisplayMetrics().density;
    }

    /** A window: navy glass, lighter at the top, inside a gold hairline with a faint inner line. */
    static Drawable window(Context c) {
        return window(c, false);
    }

    static Drawable window(Context c, boolean lit) {
        return window(c, lit, false);
    }

    /** solid: no glass (dialogs, whose text must not mix with the screen under them). */
    static Drawable window(Context c, boolean lit, boolean solid) {
        float d = density(c);
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                solid ? new int[] {0xFF1C2A6C, 0xFF080F34}
                : lit ? new int[] {0xE82C3C8C, 0xE8101848} : new int[] {WIN_TOP, WIN_BOTTOM});
        fill.setCornerRadius(12 * d);
        fill.setStroke(Math.max(1, Math.round(1.5f * d)), FRAME);
        GradientDrawable inner = new GradientDrawable();
        inner.setColor(0);
        inner.setCornerRadius(9 * d);
        inner.setStroke(Math.max(1, Math.round(d)), FRAME_DARK);
        LayerDrawable l = new LayerDrawable(new Drawable[] {fill, inner});
        int in = Math.round(3 * d);
        l.setLayerInset(1, in, in, in, in);
        return l;
    }

    /** A button in the same look, lighter while pressed or focused. */
    static android.widget.Button button(Context c, String label, View.OnClickListener action) {
        android.widget.Button b = new android.widget.Button(c);
        b.setText(label);
        b.setAllCaps(false);
        plain(b);
        b.setTypeface(SANS_BOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setShadowLayer(2, 1, 1, 0xC0000000);
        b.setBackground(states(c));
        float d = density(c);
        b.setPadding(Math.round(20 * d), Math.round(8 * d), Math.round(20 * d), Math.round(8 * d));
        b.setMinHeight(Math.round(48 * d));
        b.setStateListAnimator(null);
        if (action != null) b.setOnClickListener(action);
        return b;
    }

    /** A button's text in white, grey while it cannot be used. */
    static <B extends android.widget.TextView> B plain(B b) {
        b.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}}, new int[] {DISABLED, TEXT}));
        return b;
    }

    /** A button's text in gold (the main action), grey while it cannot be used. */
    static <B extends android.widget.TextView> B accent(B b) {
        b.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}}, new int[] {DISABLED, GOLD}));
        return b;
    }

    /** A window that lights up when pressed or focused (buttons and rows). */
    static Drawable states(Context c) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_pressed}, window(c, true));
        s.addState(new int[] {android.R.attr.state_focused}, window(c, true));
        s.addState(new int[] {}, window(c));
        return s;
    }

    /** The big gold command: Play. */
    static Drawable hero(Context c, boolean enabled) {
        float d = density(c);
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                enabled ? new int[] {0xF0F6DB8C, 0xF0B8892E} : new int[] {0xC0525A78, 0xC0262B44});
        fill.setCornerRadius(14 * d);
        fill.setStroke(Math.max(1, Math.round(1.5f * d)), enabled ? 0xFFFFF1C4 : 0x80A0A8C8);
        return fill;
    }

    /** A dialog in the launcher's look (the system's dark alert style, on a navy window). */
    static AlertDialog.Builder dialog(Context c) {
        return new AlertDialog.Builder(c, R.style.Ff6Dialog);
    }

    /** Puts the window look on a dialog once it is showing. */
    static AlertDialog show(AlertDialog.Builder b) {
        AlertDialog d = b.create();
        d.setOnShowListener(x -> {
            if (d.getWindow() != null) d.getWindow().setBackgroundDrawable(window(d.getContext(), false, true));
            int titleId = d.getContext().getResources().getIdentifier("alertTitle", "id", "android");
            TextView title = titleId == 0 ? null : d.findViewById(titleId);
            if (title != null) {
                title.setTypeface(SERIF);
                title.setTextColor(GOLD);
            }
            for (int which : new int[] {AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL}) {
                android.widget.Button button = d.getButton(which);
                if (button != null) button.setTextColor(which == AlertDialog.BUTTON_POSITIVE ? GOLD : TEXT);
            }
        });
        d.show();
        return d;
    }

    /** A picture full screen (tap to close): small pixel art stays sharp when enlarged. A tall one
     *  (the final battle's tower) shows as wide as it can, up to its own size, and scrolls, rather
     *  than as a thin strip. */
    static void fullscreen(android.app.Activity a, Bitmap bitmap, String caption) {
        if (bitmap == null || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) return;
        android.app.Dialog d = new android.app.Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(0xFF000000);
        PreviewPicture picture = new PreviewPicture(a);
        picture.set(bitmap);
        picture.setOnClickListener(v -> d.dismiss());
        android.util.DisplayMetrics m = a.getResources().getDisplayMetrics();
        int screenW = m.widthPixels, screenH = m.heightPixels - Math.round(44 * m.density);
        float fit = PreviewPicture.scale(bitmap, screenW, screenH);
        float s = Math.min((float) screenW / bitmap.getWidth(), Math.max(fit, 1f));
        boolean tall = bitmap.getHeight() * s > screenH * 1.25f;
        if (tall) {
            android.widget.ScrollView scroll = new android.widget.ScrollView(a);
            scroll.setFillViewport(true);
            scroll.addView(picture, new android.widget.FrameLayout.LayoutParams(-1, Math.round(bitmap.getHeight() * s)));
            col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            col.addView(picture, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        TextView label = text(a, caption + (tall ? "   ·   scroll to see all   ·   tap to close" : "   ·   tap to close"), 16, LABEL, true);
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
        t.setTypeface(bold ? SANS_BOLD : SANS);
        t.setShadowLayer(3, 1, 1, 0xD0000000);
        return t;
    }

    /** A title: serif, gold, a little letter spacing. */
    static TextView title(Context c, String s, float sp) {
        TextView t = text(c, s, sp, GOLD, true);
        t.setTypeface(SERIF);
        t.setLetterSpacing(0.04f);
        return t;
    }

    /** The game's pointing glove; it bobs while shown. */
    static final class Glove extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean shown;

        Glove(Context c) {
            super(c);
        }

        @Override protected void onDraw(Canvas c) {
            if (!shown) return;
            float w = getWidth(), h = getHeight(), s = Math.min(w / 1.7f, h);
            float bob = (float) Math.sin(SystemClock.uptimeMillis() / 160.0) * s * 0.08f;
            float x = (w - 1.5f * s) / 2 + bob, y = (h - 0.7f * s) / 2;
            Path glove = new Path();
            glove.addRoundRect(new RectF(x, y, x + 0.75f * s, y + 0.7f * s), 0.22f * s, 0.22f * s, Path.Direction.CW);
            glove.addRoundRect(new RectF(x + 0.55f * s, y + 0.06f * s, x + 1.5f * s, y + 0.3f * s), 0.12f * s, 0.12f * s, Path.Direction.CW);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFFFFFF);
            p.setShadowLayer(3, 1, 1, 0x90000000);
            c.drawPath(glove, p);
            p.clearShadowLayer();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1.5f, s * 0.06f));
            p.setColor(0xFF20243A);
            c.drawPath(glove, p);
            for (int i = 1; i <= 2; i++) {                // the folded fingers
                float fy = y + 0.3f * s + i * 0.13f * s;
                c.drawLine(x + 0.3f * s, fy, x + 0.72f * s, fy, p);
            }
            postInvalidateDelayed(40);
        }
    }

    /** A command row: the glove's place, then the label; a soft gold bar marks the chosen one. */
    static final class Row extends LinearLayout {
        final Glove glove;
        final TextView label;
        private boolean chosen;
        /** Called when the controller's focus arrives here (the menu moves its glove). */
        Runnable onFocused;

        Row(Context c, String title, float sp, int color) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            float d = density(c);
            glove = new Glove(c);
            addView(glove, new LayoutParams(Math.round(40 * d), Math.round(26 * d)));
            label = text(c, title, sp, color, true);
            label.setTypeface(SERIF);
            label.setLetterSpacing(0.02f);
            LayoutParams lp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
            lp.leftMargin = Math.round(6 * d);
            addView(label, lp);
            setPadding(0, Math.round(7 * d), Math.round(10 * d), Math.round(7 * d));
            setMinimumHeight(Math.round(48 * d));
            setFocusable(true);
            setClickable(true);
            setDefaultFocusHighlightEnabled(false);       // the gold bar shows the focus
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
            boolean on = isInTouchMode() ? chosen : isFocused();
            glove.shown = on;
            glove.invalidate();
            if (on) {
                float d = density(getContext());
                GradientDrawable bar = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[] {HIGHLIGHT, 0x14F2CF6E, 0x00F2CF6E});
                bar.setCornerRadius(10 * d);
                setBackground(bar);
            } else {
                setBackground(null);
            }
        }

        @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
            super.onWindowFocusChanged(hasWindowFocus);
            refresh();
        }
    }

    /** The party as the game's menu shows it: portrait, name, level, HP and MP per member, and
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

        private void label(Canvas c, String s, float x, float y, float size, int color, Paint.Align a, Typeface face) {
            p.setTypeface(face);
            p.setTextSize(size);
            p.setTextAlign(a);
            p.setStyle(Paint.Style.FILL);
            p.setShader(null);
            p.setColor(0xC0000000);
            c.drawText(s, x + size * 0.06f, y + size * 0.06f, p);
            p.setColor(color);
            c.drawText(s, x, y, p);
        }

        private void bar(Canvas c, float x, float y, float w, float h, double f, int color) {
            f = Math.max(0, Math.min(1, f));
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xA0050A24);
            c.drawRoundRect(new RectF(x, y, x + w, y + h), h / 2, h / 2, p);
            if (f > 0) {
                p.setColor(color);
                c.drawRoundRect(new RectF(x, y, x + (float) (w * f), y + h), h / 2, h / 2, p);
            }
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
            if (save == null) {
                label(c, empty, w / 2, h / 2, 16 * d, LABEL, Paint.Align.CENTER, SANS);
                return;
            }
            int rows = Math.min(4, save.party.size());
            float footer = 70 * d, rowH = Math.min((h - footer) / 4, 112 * d);
            for (int i = 0; i < rows; i++) {
                SaveStates.Member m = save.party.get(i);
                float top = i * rowH, size = rowH - 18 * d;
                RectF face = new RectF(8 * d, top + 9 * d, 8 * d + size, top + 9 * d + size);
                Bitmap b = art == null ? null : art.face(m.gfx, this::postInvalidate);
                if (b != null) c.drawBitmap(b, null, face, bmp);
                else {
                    p.setShader(new LinearGradient(0, face.top, 0, face.bottom, 0xFF3A4EA8, 0xFF141C58, Shader.TileMode.CLAMP));
                    p.setStyle(Paint.Style.FILL);
                    c.drawRoundRect(face, 8 * d, 8 * d, p);
                    p.setShader(null);
                    label(c, m.name.isEmpty() ? "?" : m.name.substring(0, 1), face.centerX(), face.centerY() + 10 * d,
                            28 * d, LABEL, Paint.Align.CENTER, SERIF);
                }
                p.setShader(null);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.5f * d);
                p.setColor(FRAME);
                c.drawRoundRect(face, 6 * d, 6 * d, p);
                float x = face.right + 16 * d, right = w - 12 * d, s = Math.min(19 * d, rowH * 0.19f);
                float col2 = x + Math.min(210 * d, (right - x) * 0.4f);
                label(c, m.name, x, top + rowH * 0.36f, s, TEXT, Paint.Align.LEFT, SERIF);
                label(c, "Lv " + m.level, x, top + rowH * 0.7f, s * 0.86f, LABEL, Paint.Align.LEFT, SANS_BOLD);
                // HP and MP: numbers over thin bars
                float bw = right - col2;
                label(c, "HP", col2, top + rowH * 0.32f, s * 0.8f, LABEL, Paint.Align.LEFT, SANS_BOLD);
                label(c, m.hp + " / " + m.maxHp, right, top + rowH * 0.32f, s * 0.9f, TEXT, Paint.Align.RIGHT, SANS_BOLD);
                bar(c, col2, top + rowH * 0.38f, bw, 5 * d, m.maxHp > 0 ? (double) m.hp / m.maxHp : 0, HP);
                if (m.maxMp > 0) {
                    label(c, "MP", col2, top + rowH * 0.68f, s * 0.8f, LABEL, Paint.Align.LEFT, SANS_BOLD);
                    label(c, m.mp + " / " + m.maxMp, right, top + rowH * 0.68f, s * 0.9f, TEXT, Paint.Align.RIGHT, SANS_BOLD);
                    bar(c, col2, top + rowH * 0.74f, bw, 5 * d, (double) m.mp / m.maxMp, MP);
                }
                if (i < rows - 1) {
                    p.setStyle(Paint.Style.FILL);
                    p.setShader(new LinearGradient(8 * d, 0, w - 8 * d, 0, 0x50D8BC74, 0x00D8BC74, Shader.TileMode.CLAMP));
                    c.drawRect(8 * d, top + rowH - 1, w - 8 * d, top + rowH, p);
                    p.setShader(null);
                }
            }
            // where, time, steps and gil
            float y = h - footer + 26 * d, s = 16 * d;
            label(c, data.place(save.map), 10 * d, y, s * 1.08f, TEXT, Paint.Align.LEFT, SERIF);
            label(c, save.title + (save.savedAt > 0 ? "  ·  " + java.text.DateFormat.getDateTimeInstance(
                    java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(new java.util.Date(save.savedAt * 1000)) : ""),
                    w - 10 * d, y, 13 * d, LABEL, Paint.Align.RIGHT, SANS);
            y += 30 * d;
            label(c, "Time", 10 * d, y, s, LABEL, Paint.Align.LEFT, SANS_BOLD);
            label(c, save.time(), 70 * d, y, s, TEXT, Paint.Align.LEFT, SANS_BOLD);
            label(c, "Steps", w * 0.38f, y, s, LABEL, Paint.Align.LEFT, SANS_BOLD);
            label(c, String.format(Locale.US, "%,d", save.steps), w * 0.38f + 64 * d, y, s, TEXT, Paint.Align.LEFT, SANS_BOLD);
            label(c, "Gil", w * 0.7f, y, s, LABEL, Paint.Align.LEFT, SANS_BOLD);
            label(c, String.format(Locale.US, "%,d", save.gil), w - 10 * d, y, s, GOLD, Paint.Align.RIGHT, SANS_BOLD);
        }
    }
}
