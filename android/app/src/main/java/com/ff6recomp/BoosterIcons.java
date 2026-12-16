package com.ff6recomp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The boosters that stay on, as small chips in the game's top corner while they differ from the
 * game as it plays: game speed, battle speed, random battles and cheats. The corner notice still
 * names a change when it happens; these say what is on afterwards, so a player who looks back at
 * the game after a while knows why it plays faster or has no battles. Icons are drawn here
 * (not emoji, which differ from device to device); each chip's description names it in words.
 */
final class BoosterIcons extends LinearLayout {
    private static final int GOLD = 0xFFF2CF6E;
    private static final int FIELD = 0, BATTLE = 1, ENCOUNTERS = 2, CHEATS = 3;
    private final TextView[] chips = new TextView[4];
    private final Icon encounterIcon;

    BoosterIcons(Context c) {
        super(c);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setVisibility(GONE);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        for (int i = 0; i < chips.length; i++) {
            TextView t = new TextView(c);
            t.setTextColor(GOLD);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            t.setTypeface(android.graphics.Typeface.create("serif", android.graphics.Typeface.BOLD));
            t.setIncludeFontPadding(false);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setCompoundDrawablePadding(dp(3));
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(0xA0101830);
            pill.setStroke(Math.max(1, dp(1) / 2), 0x70F2CF6E);
            pill.setCornerRadius(dp(10));
            t.setBackground(pill);
            t.setPadding(dp(6), dp(3), dp(7), dp(3));
            Icon icon = new Icon(i, dp(13));
            t.setCompoundDrawables(icon, null, null, null);
            t.setVisibility(GONE);
            LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, dp(20));
            lp.leftMargin = dp(4);
            addView(t, lp);
            chips[i] = t;
        }
        encounterIcon = (Icon) chips[ENCOUNTERS].getCompoundDrawables()[0];
    }

    /** Shows what is on now; true when the row appeared or went (the corner notice moves under it). */
    boolean update(int game, int battle, int encounterRate, boolean cheatsOn, boolean shown) {
        chip(FIELD, game > 1, game + "×", Lang.f("Game speed %d×", game));
        chip(BATTLE, battle > 1, battle + "×", Lang.f("Battle speed %d×", battle));
        String rate = encounterRate == 0 ? "" : encounterRate == 50 ? "½" : encounterRate % 100 == 0
                ? encounterRate / 100 + "×" : encounterRate + "%";
        encounterIcon.crossed = encounterRate == 0;
        encounterIcon.invalidateSelf();
        chip(ENCOUNTERS, encounterRate != 100, rate, Lang.t("Random battles") + ": " + Lang.t(encounterRate == 0 ? "None"
                : encounterRate == 50 ? "Half" : encounterRate == 200 ? "Double" : "Normal"));
        chip(CHEATS, cheatsOn, "", Lang.t("Cheats"));
        int visibility = shown && any(game, battle, encounterRate, cheatsOn) ? VISIBLE : GONE;
        if (visibility == getVisibility()) return false;
        setVisibility(visibility);
        return true;
    }

    private static boolean any(int game, int battle, int encounterRate, boolean cheatsOn) {
        return game > 1 || battle > 1 || encounterRate != 100 || cheatsOn;
    }

    private void chip(int which, boolean on, String text, String description) {
        TextView t = chips[which];
        t.setText(text);
        t.setCompoundDrawablePadding(text.isEmpty() ? 0 : dp(3));
        t.setPadding(dp(6), dp(3), text.isEmpty() ? dp(6) : dp(7), dp(3));
        t.setContentDescription(description);
        t.setVisibility(on ? VISIBLE : GONE);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** The four icons, drawn in gold on a square of the given size. */
    private static final class Icon extends Drawable {
        private final int kind, size;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        boolean crossed;

        Icon(int kind, int size) {
            this.kind = kind;
            this.size = size;
            fill.setColor(GOLD);
            line.setColor(GOLD);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeWidth(Math.max(1.5f, size / 8.5f));
            setBounds(0, 0, size, size);
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float s = b.width(), x = b.left, y = b.top;
            path.reset();
            switch (kind) {
                case FIELD -> {             // fast-forward: two triangles
                    path.moveTo(x + s * 0.06f, y + s * 0.18f);
                    path.lineTo(x + s * 0.50f, y + s * 0.50f);
                    path.lineTo(x + s * 0.06f, y + s * 0.82f);
                    path.close();
                    path.moveTo(x + s * 0.48f, y + s * 0.18f);
                    path.lineTo(x + s * 0.94f, y + s * 0.50f);
                    path.lineTo(x + s * 0.48f, y + s * 0.82f);
                    path.close();
                    c.drawPath(path, fill);
                }
                case BATTLE -> {            // crossed swords: two blades, their guards and grips
                    c.drawLine(x + s * 0.15f, y + s * 0.15f, x + s * 0.80f, y + s * 0.80f, line);
                    c.drawLine(x + s * 0.85f, y + s * 0.15f, x + s * 0.20f, y + s * 0.80f, line);
                    c.drawLine(x + s * 0.62f, y + s * 0.82f, x + s * 0.82f, y + s * 0.62f, line);
                    c.drawLine(x + s * 0.18f, y + s * 0.62f, x + s * 0.38f, y + s * 0.82f, line);
                }
                case ENCOUNTERS -> {        // "!" in a circle, crossed out for none
                    c.drawCircle(x + s * 0.5f, y + s * 0.5f, s * 0.42f, line);
                    c.drawLine(x + s * 0.5f, y + s * 0.27f, x + s * 0.5f, y + s * 0.55f, line);
                    c.drawCircle(x + s * 0.5f, y + s * 0.72f, line.getStrokeWidth() * 0.65f, fill);
                    if (crossed) c.drawLine(x + s * 0.16f, y + s * 0.84f, x + s * 0.84f, y + s * 0.16f, line);
                }
                default -> {                // cheats: a five-point star
                    float cx = x + s * 0.5f, cy = y + s * 0.53f, outer = s * 0.5f, inner = s * 0.21f;
                    for (int i = 0; i < 10; i++) {
                        double a = Math.PI / 5 * i - Math.PI / 2;
                        float r = i % 2 == 0 ? outer : inner;
                        float px = cx + (float) Math.cos(a) * r, py = cy + (float) Math.sin(a) * r;
                        if (i == 0) path.moveTo(px, py);
                        else path.lineTo(px, py);
                    }
                    path.close();
                    c.drawPath(path, fill);
                }
            }
        }

        @Override
        public int getIntrinsicWidth() {
            return size;
        }

        @Override
        public int getIntrinsicHeight() {
            return size;
        }

        @Override
        public void setAlpha(int alpha) {
            fill.setAlpha(alpha);
            line.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            fill.setColorFilter(filter);
            line.setColorFilter(filter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
