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
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * The launcher's look: Final Fantasy's menu windows made modern. Deep navy glass with a fine gold
 * frame, serif commands with a gold selection cursor, and the party drawn as the game's menu
 * shows it. The Mods screens use the same pieces.
 */
final class Ff6Menu {
    static final int WIN_TOP = 0xC41A2766, WIN_BOTTOM = 0xD6070D2E, FRAME = 0xCCD8BC74, FRAME_DARK = 0x33FFFFFF,
            TEXT = 0xFFFFFFFF, LABEL = 0xFF8ED6FF, GOLD = 0xFFF2CF6E, DISABLED = 0xFF7A82A6, BACKDROP = 0xFF050816,
            HIGHLIGHT = 0x40F2CF6E, ERROR = 0xFFFF8A80, HP = 0xFF6FE39A, MP = 0xFF6FB6FF, RED = 0xFFFF6A5C;
    /** What a dialog button does, for style(): the rest (Cancel, Keep), the confirm, a delete. */
    static final int PLAIN = 0, CONFIRM = 1, DANGER = 2;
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

    /** A button's text in red (it deletes something), grey while it cannot be used. */
    static <B extends android.widget.TextView> B danger(B b) {
        b.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}}, new int[] {DISABLED, RED}));
        return b;
    }

    /**
     * A dialog button that looks like what it does, so the confirm never reads like Cancel:
     * CONFIRM is filled gold with dark text, DANGER filled red with white text, PLAIN the
     * launcher's navy window. Pressed or focused (a controller), the filled ones get brighter
     * with a white edge; while they cannot be used, grey.
     */
    static void style(android.widget.Button b, int kind) {
        if (b == null) return;
        Context c = b.getContext();
        float d = density(c);
        Drawable look;
        if (kind == PLAIN) {
            look = states(c);
            plain(b);
            b.setShadowLayer(2, 1, 1, 0xC0000000);
        } else {
            boolean gold = kind == CONFIRM;
            Drawable lit = gold ? pill(c, 0xFFFFE9A6, 0xFFD6A443, 0xFFFFFFFF, 2.5f)
                    : pill(c, 0xFFF0605A, 0xFFB0302A, 0xFFFFFFFF, 2.5f);
            StateListDrawable s = new StateListDrawable();
            s.addState(new int[] {-android.R.attr.state_enabled}, pill(c, 0xC0525A78, 0xC0262B44, 0x80A0A8C8, 1.5f));
            s.addState(new int[] {android.R.attr.state_pressed}, lit);
            s.addState(new int[] {android.R.attr.state_focused}, lit);
            s.addState(new int[] {}, gold ? pill(c, 0xFFF6DB8C, 0xFFB8892E, 0xFFFFF1C4, 1.5f)
                    : pill(c, 0xFFD9473D, 0xFF8E1F19, 0xFFFFA59B, 1.5f));
            look = s;
            b.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}},
                    new int[] {0xFFC8CDE4, gold ? 0xFF141A3C : TEXT}));
            if (gold) b.setShadowLayer(0, 0, 0, 0);
            else b.setShadowLayer(2, 1, 1, 0xC0000000);
        }
        // inset, so the buttons of a dialog's bar stand apart instead of touching
        b.setBackground(new InsetDrawable(look, Math.round(4 * d)));
        b.setAllCaps(false);
        b.setTypeface(SANS_BOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setPadding(Math.round(26 * d), Math.round(10 * d), Math.round(26 * d), Math.round(10 * d));
        b.setMinHeight(Math.round(52 * d));
        b.setStateListAnimator(null);
    }

    private static Drawable pill(Context c, int top, int bottom, int edge, float edgeDp) {
        float d = density(c);
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {top, bottom});
        fill.setCornerRadius(12 * d);
        fill.setStroke(Math.max(1, Math.round(edgeDp * d)), edge);
        return fill;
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
        return show(b, false);
    }

    /** show() for a question whose yes deletes something: a red yes, a plain no, and a
     *  controller's focus starting on the no, so a stray press keeps the file. */
    static AlertDialog showDelete(AlertDialog.Builder b) {
        return show(b, true);
    }

    private static AlertDialog show(AlertDialog.Builder b, boolean delete) {
        return show(b, delete, null);
    }

    /** A Presentation has its own display and window token, separate from the activity. */
    static AlertDialog show(AlertDialog.Builder b, boolean delete, View anchor) {
        AlertDialog d = b.create();
        if (anchor != null) {
            android.view.WindowManager.LayoutParams params = d.getWindow().getAttributes();
            params.type = android.view.WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG;
            params.token = anchor.getWindowToken();
            d.getWindow().setAttributes(params);
        }
        d.setOnShowListener(x -> {
            if (d.getWindow() != null) d.getWindow().setBackgroundDrawable(window(d.getContext(), false, true));
            goldTitle(d);
            for (int which : new int[] {AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL}) {
                android.widget.Button button = d.getButton(which);
                if (button != null) button.setTextColor(which == AlertDialog.BUTTON_POSITIVE ? GOLD : TEXT);
            }
            if (delete) {
                style(d.getButton(AlertDialog.BUTTON_POSITIVE), DANGER);
                style(d.getButton(AlertDialog.BUTTON_NEGATIVE), PLAIN);
                android.widget.Button keep = d.getButton(AlertDialog.BUTTON_NEGATIVE);
                if (keep != null) keep.requestFocus();
            }
        });
        d.show();
        return d;
    }

    /** A showing dialog's title in the menu's serif gold. */
    static void goldTitle(AlertDialog d) {
        int titleId = d.getContext().getResources().getIdentifier("alertTitle", "id", "android");
        TextView title = titleId == 0 ? null : d.findViewById(titleId);
        if (title != null) {
            title.setTypeface(SERIF);
            title.setTextColor(GOLD);
        }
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
        TextView label = text(a, caption + "   ·   " + (tall ? Lang.t("scroll to see all") + "   ·   " : "") + Lang.t("tap to close"),
                16, LABEL, true);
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

    /** The selection cursor, drawn as a chevron with a dark outline for contrast. */
    private static final class SelectionCursor extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path chevron = new Path();
        boolean shown;

        SelectionCursor(Context c) {
            super(c);
            chevron.moveTo(-4f, -7f);
            chevron.lineTo(3f, 0f);
            chevron.lineTo(-4f, 7f);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override protected void onDraw(Canvas c) {
            if (!shown) return;
            float scale = Math.min(getWidth() / 40f, getHeight() / 26f);
            c.save();
            c.translate(getWidth() / 2f, getHeight() / 2f);
            c.scale(scale, scale);
            paint.setStrokeWidth(5.5f);
            paint.setColor(BACKDROP);
            c.drawPath(chevron, paint);
            paint.setStrokeWidth(3f);
            paint.setColor(GOLD);
            c.drawPath(chevron, paint);
            c.restore();
        }
    }

    /** A command row with a cursor and a soft gold highlight for the current selection. */
    static final class Row extends LinearLayout {
        private final SelectionCursor cursor;
        final TextView label;
        private boolean chosen;
        /** Called when the controller's focus arrives here. */
        Runnable onFocused;
        /** Called when the focus arrives or leaves (Settings' ‹ › around a value). */
        Runnable onFocusChange;

        Row(Context c, String title, float sp, int color) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            float d = density(c);
            cursor = new SelectionCursor(c);
            addView(cursor, new LayoutParams(Math.round(40 * d), Math.round(26 * d)));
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
                if (onFocusChange != null) onFocusChange.run();
                refresh();
            });
        }

        void setChosen(boolean chosen) {
            this.chosen = chosen;
            refresh();
        }

        /** On touch screens the cursor marks the chosen row. On controllers it follows focus. */
        private void refresh() {
            boolean on = isInTouchMode() ? chosen : isFocused();
            cursor.shown = on;
            cursor.invalidate();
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
                CompanionArt.Portrait portrait = art == null ? null : art.face(m.gfx, this::postInvalidate);
                if (portrait != null) portrait.draw(c, face, bmp);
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
                label(c, Lang.f("Lv %d", m.level), x, top + rowH * 0.7f, s * 0.86f, LABEL, Paint.Align.LEFT, SANS_BOLD);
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
                    java.text.DateFormat.SHORT, java.text.DateFormat.SHORT, Lang.locale()).format(new java.util.Date(save.savedAt * 1000)) : ""),
                    w - 10 * d, y, 13 * d, LABEL, Paint.Align.RIGHT, SANS);
            y += 30 * d;
            label(c, Lang.t("Time"), 10 * d, y, s, LABEL, Paint.Align.LEFT, SANS_BOLD);
            label(c, save.time(), 70 * d, y, s, TEXT, Paint.Align.LEFT, SANS_BOLD);
            label(c, Lang.t("Steps"), w * 0.38f, y, s, LABEL, Paint.Align.LEFT, SANS_BOLD);
            label(c, String.format(Locale.US, "%,d", save.steps), w * 0.38f + 64 * d, y, s, TEXT, Paint.Align.LEFT, SANS_BOLD);
            label(c, Lang.t("Gil"), w * 0.7f, y, s, LABEL, Paint.Align.LEFT, SANS_BOLD);
            label(c, String.format(Locale.US, "%,d", save.gil), w - 10 * d, y, s, GOLD, Paint.Align.RIGHT, SANS_BOLD);
        }
    }
}
