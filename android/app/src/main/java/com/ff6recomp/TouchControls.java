package com.ff6recomp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

import java.util.function.IntConsumer;

/**
 * On-screen controls backed by an SDL game controller (src/hle/ff6_sdl2.c, touch_update), drawn
 * in the game's own window style.
 *
 * Laid out for a menu-heavy RPG played with thumbs:
 * - one D-pad that follows the thumb: slide between directions without lifting, a dead zone in
 *   the middle, and four directions only (FF6 walks and moves its cursors in four), with a
 *   little hysteresis so a thumb resting near a diagonal does not flicker between two;
 * - the standard face button layout (A below, B right, X left, Y up), each
 *   with what it does in this game under its letter: OK, Cancel, Hint, Menu. A thumb can slide
 *   from one to the next;
 * - touch targets larger than the drawings, L and R above the clusters, Select and Start smaller;
 * - in the black bars beside a 3:2 or 16:9 picture when they are wide enough, so nothing covers
 *   the game; over its bottom corners, translucent, when they are not; below the picture in
 *   portrait mode;
 * - a short tick on each press, and a press always lasts long enough for the game to see it.
 * The round button hides and shows the rest.
 */
final class TouchControls extends View implements InputManager.InputDeviceListener {
    private static final int MIN_PRESS_MS = 70;
    // the bits the native side maps to SDL buttons
    private static final int UP = 0, DOWN = 1, LEFT = 2, RIGHT = 3, A = 4, B = 5, X = 6, Y = 7, L = 8, R = 9,
            START = 10, SELECT = 11, BUTTONS = 12;
    private static final int NONE = -1, DPAD = 100, TOGGLE = 101;
    private static final int[] FACE = {A, B, X, Y};
    private static final String[] FACE_ROLE = {Lang.mark("OK"), Lang.mark("Cancel"), Lang.mark("Hint"), Lang.mark("Menu")};
    private static final int GOLD_INK = 0xFF2B1D02;

    private final IntConsumer publish;
    private final InputManager input;
    private final float density;
    private final GameActivity.AspectRatio aspect;
    private boolean portrait, side;
    private int splitInset;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable republish = this::publishState;

    // layout (pixels), within the control area
    private float padX, padY, padArm, faceX, faceY, faceR, faceSpread, k = 1;
    private final RectF[] pills = new RectF[BUTTONS];
    private final RectF toggle = new RectF();
    private boolean inBars, pillsInBars;

    // touch: what each pointer holds, and for the D-pad its direction
    private final int[] owner = new int[16], direction = new int[16];
    private final long[] downAt = new long[BUTTONS];
    private int held, shown;                    // bits the fingers hold; bits sent to the game
    private boolean deckRequested, enabled;
    /** The launcher's setting: "1" always shown (even with a controller), "0" never, else only without one. */
    private String mode;
    /** The launcher's Touch controls size and opacity (1 = as designed), and its vibration switch. */
    private float size, opacity;
    private boolean haptics;

    TouchControls(Context context, IntConsumer publish, String setting, GameActivity.AspectRatio aspect,
                  float size, float opacity, boolean haptics) {
        super(context);
        this.publish = publish;
        this.aspect = aspect;
        style(setting, size, opacity, haptics);
        input = context.getSystemService(InputManager.class);
        density = context.getResources().getDisplayMetrics().density;
        java.util.Arrays.fill(owner, NONE);
        java.util.Arrays.fill(direction, NONE);
        for (int i = 0; i < BUTTONS; i++) pills[i] = new RectF();
        setContentDescription(Lang.t("Touch controls"));
        updateControllerState();
    }

    private void style(String setting, float size, float opacity, boolean haptics) {
        this.size = size > 0.5f && size < 2f ? size : 1f;
        this.opacity = opacity > 0.1f && opacity < 3f ? opacity : 1f;
        this.haptics = haptics;
        mode = setting;
        deckRequested = !"0".equals(setting);
    }

    /** The in-game settings: shown when, size, opacity and vibration, laid out again now. */
    void setStyle(String setting, float size, float opacity, boolean haptics) {
        boolean shown = java.util.Objects.equals(mode, setting) ? deckRequested : !"0".equals(setting);
        style(setting, size, opacity, haptics);
        deckRequested = shown;
        requestLayout();
        updateControllerState();
        releaseAll();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        input.registerInputDeviceListener(this, ui);
        updateControllerState();
    }

    @Override
    protected void onDetachedFromWindow() {
        input.unregisterInputDeviceListener(this);
        releaseAll();
        super.onDetachedFromWindow();
    }

    @Override public void onInputDeviceAdded(int id) { updateControllerState(); }
    @Override public void onInputDeviceChanged(int id) { updateControllerState(); }
    @Override public void onInputDeviceRemoved(int id) { updateControllerState(); }

    private void updateControllerState() {
        boolean gamepad = !"1".equals(mode) && ("0".equals(mode) || hasGamepad());
        setVisibility(gamepad ? GONE : VISIBLE);
        boolean visible = !gamepad && deckRequested;
        if (visible != enabled) {
            enabled = visible;
            requestLayout();
            releaseAll();
        }
        invalidate();
    }

    /** Lets go of everything, and tells the game (-1 when the deck is away: no touch controller). */
    void releaseAll() {
        java.util.Arrays.fill(owner, NONE);
        java.util.Arrays.fill(direction, NONE);
        ui.removeCallbacks(republish);
        held = shown = 0;
        publish.accept(enabled ? 0 : -1);
        invalidate();
    }

    // ---- layout ---------------------------------------------------------------------------------

    private float dp(float v) {
        return v * density;
    }

    /** Leave the companion the rest of the space, including any the pad cannot use. */
    int portraitHeight(int available) {
        if (getVisibility() == GONE) return 0;
        if (!enabled) return Math.min(available, Math.round(dp(56)));
        return Math.min(available * 3 / 5, Math.round(dp(24 + 306 * size)));
    }

    boolean padHidden() {
        return getVisibility() == VISIBLE && !enabled;
    }

    int splitInset(int width, int height) {
        return enabled ? AdaptiveSplit.inset(width, height, density, size) : 0;
    }

    void setLayoutMode(boolean portrait, int splitInset, boolean side) {
        if (this.portrait == portrait && this.splitInset == splitInset && this.side == side) return;
        this.portrait = portrait;
        this.splitInset = splitInset;
        this.side = side;
        requestLayout();
        releaseAll();
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int w = right - left, h = bottom - top;
        if (splitInset > 0) {
            layoutSplit(w, h);
            return;
        }
        if (portrait) {
            layoutPortrait(w, h);
            return;
        }
        float gameAspect = aspect == GameActivity.AspectRatio.FILL ? 0 : aspect.width / (float) aspect.height;
        float gameW = gameAspect > 0 ? Math.min(w, h * gameAspect) : w, bar = (w - gameW) / 2;
        // in the bars at up to a quarter smaller (a face button still 47 dp across), else full size
        float full = 2 * dp(54 + 31);                           // the face buttons, the wider cluster
        inBars = bar >= full * 0.74f + dp(12);
        // When the companion takes up to half the screen, leave room between both
        // thumb clusters and the two system buttons, even with Large selected.
        float fit = side ? Math.min(size, Math.min((w - dp(24)) / dp(420), (h - dp(92)) / dp(202))) : size;
        k = inBars ? Math.min(fit, (bar - dp(12)) / full) : fit;
        padArm = dp(66) * k;
        faceR = dp(31) * k;
        faceSpread = dp(54) * k;
        float cluster = 2 * (faceSpread + faceR), edge = dp(12), t = dp(40);
        toggle.set(edge, edge, edge + t, edge + t);
        float pillW = dp(70) * fit, pillH = dp(32) * fit, small = dp(62) * fit;
        pillsInBars = inBars || bar >= dp(56);
        if (inBars) {
            // everything beside the picture: L and R above the clusters, Select and Start below
            padX = bar / 2;
            faceX = w - bar / 2;
            padY = faceY = h * 0.6f;
            float shoulderY = Math.min(padY - padArm, faceY - cluster / 2) - dp(22) - pillH;
            place(L, padX - pillW / 2, shoulderY, pillW, pillH);
            place(R, faceX - pillW / 2, shoulderY, pillW, pillH);
            float below = Math.max(padY + padArm, faceY + cluster / 2) + dp(22);
            place(SELECT, padX - small / 2, below, small, dp(28));
            place(START, faceX - small / 2, below, small, dp(28));
            return;
        }
        // the clusters over the picture's bottom corners, as close to the edges as a thumb allows
        padX = edge + padArm * 1.05f;
        faceX = w - edge - cluster / 2;
        padY = faceY = h - edge - cluster / 2;
        if (bar >= dp(56)) {
            // narrow bars still take the small buttons, clear of the picture
            float pw = Math.min(bar - dp(12), dp(60)), ph = dp(56), y = Math.max(toggle.bottom + dp(16), h * 0.24f);
            place(L, bar / 2 - pw / 2, y, pw, ph);
            place(R, w - bar / 2 - pw / 2, y, pw, ph);
            place(SELECT, bar / 2 - pw / 2, y + ph + dp(14), pw, dp(36));
            place(START, w - bar / 2 - pw / 2, y + ph + dp(14), pw, dp(36));
        } else {
            // no bars: the shoulders in the top corners (below the toggle and the Saved notice),
            // Select and Start small at the bottom middle
            place(L, edge, dp(60), pillW, pillH);
            place(R, w - edge - pillW, dp(60), pillW, pillH);
            place(SELECT, w / 2 - dp(6) - small, h - edge - dp(28), small, dp(28));
            place(START, w / 2 + dp(6), h - edge - dp(28), small, dp(28));
        }
    }

    private void layoutSplit(int width, int height) {
        inBars = pillsInBars = true;
        k = Math.min((splitInset - dp(16)) / dp(170), AdaptiveSplit.controlScale(height, density, size));
        padArm = dp(66) * k;
        faceR = dp(31) * k;
        faceSpread = dp(54) * k;
        padX = splitInset / 2f;
        faceX = width - padX;
        padY = faceY = height - dp(6) - dp(88) * k;
        float unit = dp(1) * k;
        float y = (padY - dp(90) * k - 80 * unit) / 2;
        float buttonW = 68 * unit, buttonH = 34 * unit;
        place(L, padX - 16 * unit, y, buttonW, buttonH);
        place(R, faceX - buttonW / 2, y, buttonW, buttonH);
        toggle.set(padX - 68 * unit, y, padX - 30 * unit, y + 38 * unit);
        place(SELECT, padX - buttonW / 2, y + 46 * unit, buttonW, buttonH);
        place(START, faceX - buttonW / 2, y + 46 * unit, buttonW, buttonH);
    }

    private void layoutPortrait(int width, int height) {
        inBars = pillsInBars = true;
        float middle = width / 2f;
        if (!enabled) {
            float radius = Math.min(dp(20), height / 2f);
            toggle.set(middle - radius, height / 2f - radius, middle + radius, height / 2f + radius);
            return;
        }
        float edge = dp(12);
        float deckHeight = height - 2 * edge;
        // Leave space for both thumb clusters and their expanded touch targets.
        k = Math.max(0, Math.min(size, Math.min((width - 2 * edge) / dp(350), deckHeight / dp(306))));
        padArm = dp(66) * k;
        faceR = dp(31) * k;
        faceSpread = dp(54) * k;
        padX = edge + padArm;
        faceX = width - edge - faceSpread - faceR;
        padY = faceY = height - edge - dp(100) * k;

        float top = edge, toggleSize = dp(40) * k;
        toggle.set(middle - toggleSize / 2, top, middle + toggleSize / 2, top + toggleSize);
        float shoulderW = dp(70) * k, shoulderH = dp(32) * k;
        float shoulderY = top + (toggleSize - shoulderH) / 2;
        place(L, padX - shoulderW / 2, shoulderY, shoulderW, shoulderH);
        place(R, faceX - shoulderW / 2, shoulderY, shoulderW, shoulderH);
        float systemY = top + dp(56) * k, systemW = dp(68) * k, systemH = dp(32) * k;
        place(SELECT, padX - systemW / 2, systemY, systemW, systemH);
        place(START, faceX - systemW / 2, systemY, systemW, systemH);
    }

    private void place(int bit, float x, float y, float w, float h) {
        pills[bit].set(x, y, x + w, y + h);
    }

    private float faceCX(int i) {
        return faceX + (i == 1 ? faceSpread : i == 2 ? -faceSpread : 0);
    }

    private float faceCY(int i) {
        return faceY + (i == 0 ? faceSpread : i == 3 ? -faceSpread : 0);
    }

    // ---- touch ----------------------------------------------------------------------------------

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex(), id = e.getPointerId(i);
                if (id >= owner.length) return true;
                float x = e.getX(i), y = e.getY(i);
                int hit = hit(x, y);
                if (hit == TOGGLE) {
                    deckRequested = !deckRequested;
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    updateControllerState();
                    return true;
                }
                if (!enabled) return action == MotionEvent.ACTION_DOWN && hit != NONE;
                owner[id] = hit;
                if (hit == DPAD) direction[id] = padDirection(x, y, NONE);
                update();
                return hit != NONE || action != MotionEvent.ACTION_DOWN;
            }
            case MotionEvent.ACTION_MOVE: {
                boolean changed = false;
                for (int i = 0; i < e.getPointerCount(); i++) {
                    int id = e.getPointerId(i);
                    if (id >= owner.length || owner[id] == NONE) continue;
                    float x = e.getX(i), y = e.getY(i);
                    if (owner[id] == DPAD) {
                        int d = padDirection(x, y, direction[id]);
                        if (d != direction[id]) { direction[id] = d; changed = true; }
                    } else if (isFace(owner[id])) {
                        int f = faceAt(x, y, 1.15f);              // slide to a neighbour
                        if (f != NONE && f != owner[id]) { owner[id] = f; changed = true; }
                    }
                }
                if (changed) update();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (action == MotionEvent.ACTION_CANCEL) {
                    java.util.Arrays.fill(owner, NONE);
                } else {
                    int id = e.getPointerId(e.getActionIndex());
                    if (id < owner.length) owner[id] = NONE;
                }
                update();
                return true;
            }
            default:
                return true;
        }
    }

    /** What a touch at (x, y) starts on; the targets reach past their drawings. */
    private int hit(float x, float y) {
        RectF t = new RectF(toggle);
        t.inset(-dp(8), -dp(8));
        if (t.contains(x, y)) return TOGGLE;
        if (!enabled) return NONE;
        if (Math.hypot(x - padX, y - padY) <= padArm * 1.4f) return DPAD;
        int f = faceAt(x, y, 1.45f);
        if (f != NONE) return f;
        for (int bit : new int[]{L, R, SELECT, START}) {
            RectF r = new RectF(pills[bit]);
            r.inset(-dp(10), -dp(10));
            if (r.contains(x, y)) return bit;
        }
        return NONE;
    }

    private int faceAt(float x, float y, float reach) {
        int best = NONE;
        double bestD = Double.MAX_VALUE;
        for (int i = 0; i < FACE.length; i++) {
            double d = Math.hypot(x - faceCX(i), y - faceCY(i));
            if (d <= faceR * reach && d < bestD) { best = FACE[i]; bestD = d; }
        }
        return best;
    }

    private static boolean isFace(int bit) {
        return bit == A || bit == B || bit == X || bit == Y;
    }

    /** Four directions from the thumb's angle: a dead zone in the middle, and a 10° margin
     *  before leaving the current direction for its neighbour. */
    private int padDirection(float x, float y, int current) {
        float dx = x - padX, dy = y - padY;
        if (Math.hypot(dx, dy) < padArm * 0.22f) return NONE;
        double a = Math.toDegrees(Math.atan2(dy, dx));          // 0 right, 90 down
        if (current != NONE) {
            double axis = current == RIGHT ? 0 : current == DOWN ? 90 : current == LEFT ? 180 : -90;
            double off = Math.abs(((a - axis) % 360 + 540) % 360 - 180);
            if (off <= 55) return current;
        }
        if (a >= -45 && a < 45) return RIGHT;
        if (a >= 45 && a < 135) return DOWN;
        if (a >= -135 && a < -45) return UP;
        return LEFT;
    }

    /** The fingers' buttons, sent to the game; a quick tap stays pressed MIN_PRESS_MS. */
    private void update() {
        int now = 0;
        for (int id = 0; id < owner.length; id++) {
            int o = owner[id];
            if (o == DPAD) { if (direction[id] != NONE) now |= 1 << direction[id]; }
            else if (o >= 0 && o < BUTTONS) now |= 1 << o;
        }
        int pressed = now & ~held;
        long t = SystemClock.uptimeMillis();
        for (int b = 0; b < BUTTONS; b++) if ((pressed & (1 << b)) != 0) downAt[b] = t;
        if (pressed != 0 && haptics) {
            boolean pad = (pressed & 0xF) != 0 && (pressed & ~0xF) == 0;
            performHapticFeedback(pad ? HapticFeedbackConstants.CLOCK_TICK : HapticFeedbackConstants.VIRTUAL_KEY);
        }
        held = now;
        publishState();
    }

    private void publishState() {
        ui.removeCallbacks(republish);
        long t = SystemClock.uptimeMillis(), wait = Long.MAX_VALUE;
        int bits = held;
        for (int b = 0; b < BUTTONS; b++) {
            if ((shown & (1 << b)) == 0 || (held & (1 << b)) != 0) continue;
            long left = downAt[b] + MIN_PRESS_MS - t;
            if (left > 0) { bits |= 1 << b; wait = Math.min(wait, left); }
        }
        if (wait != Long.MAX_VALUE) ui.postDelayed(republish, wait);
        if (bits != shown || !enabled) {
            shown = bits;
            if (enabled) publish.accept(bits);
            invalidate();
        }
    }

    // ---- drawing --------------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        drawToggle(c);
        if (!enabled) return;
        // over the picture: see through, as the Opacity setting says; in the bars: solid
        int over = Math.max(40, Math.min(235, Math.round(150 * opacity)));
        int idle = inBars ? 235 : over, pill = pillsInBars ? 235 : idle;
        drawPad(c, idle);
        for (int i = 0; i < FACE.length; i++) drawFace(c, i, idle);
        drawPill(c, L, "L", pill, true);
        drawPill(c, R, "R", pill, true);
        drawPill(c, SELECT, "Select", pill, false);
        drawPill(c, START, "Start", pill, false);
    }

    private boolean down(int bit) {
        return (shown & (1 << bit)) != 0;
    }

    /** The game's window fill (a blue gradient) or, pressed, its gold cursor colour. */
    private void fill(RectF bounds, boolean pressed, int alpha) {
        paint.setStyle(Paint.Style.FILL);
        if (pressed) {
            paint.setShader(new LinearGradient(0, bounds.top, 0, bounds.bottom, 0xFFF6DC8A, 0xFFC99A3A, Shader.TileMode.CLAMP));
            paint.setAlpha(Math.max(alpha, 225));
        } else {
            paint.setShader(new LinearGradient(0, bounds.top, 0, bounds.bottom,
                    0xFF22336F, 0xFF0A1238, Shader.TileMode.CLAMP));
            paint.setAlpha(alpha);
        }
    }

    private void frame(boolean pressed, int alpha) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(pressed ? 2.5f : 1.75f));
        paint.setColor(pressed ? Ff6Menu.GOLD : 0xFFE6E9F5);
        paint.setAlpha(pressed ? 255 : Math.min(255, alpha + 40));
    }

    private void drawPad(Canvas c, int alpha) {
        float arm = padArm, half = dp(25) * k, r = dp(9) * k;
        RectF across = new RectF(padX - arm, padY - half, padX + arm, padY + half);
        RectF upDown = new RectF(padX - half, padY - arm, padX + half, padY + arm);
        Path cross = new Path();
        cross.addRoundRect(across, r, r, Path.Direction.CW);
        cross.addRoundRect(upDown, r, r, Path.Direction.CW);
        cross.setFillType(Path.FillType.WINDING);
        Path outline = new Path();
        outline.op(cross, Path.Op.UNION);
        fill(upDown, false, alpha);
        c.drawPath(outline, paint);
        // the pressed arm in gold
        int[] dirs = {UP, DOWN, LEFT, RIGHT};
        for (int d : dirs) {
            if (!down(d)) continue;
            RectF a = d == UP ? new RectF(padX - half, padY - arm, padX + half, padY - half * 0.4f)
                    : d == DOWN ? new RectF(padX - half, padY + half * 0.4f, padX + half, padY + arm)
                    : d == LEFT ? new RectF(padX - arm, padY - half, padX - half * 0.4f, padY + half)
                    : new RectF(padX + half * 0.4f, padY - half, padX + arm, padY + half);
            fill(a, true, alpha);
            c.drawRoundRect(a, r, r, paint);
        }
        frame(false, alpha);
        c.drawPath(outline, paint);
        // arrows
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        float tip = arm - dp(12) * k, base = arm - dp(30) * k, w = dp(10) * k;
        for (int d : dirs) {
            paint.setColor(down(d) ? GOLD_INK : Ff6Menu.TEXT);
            paint.setAlpha(down(d) ? 255 : Math.min(255, alpha + 30));
            float sx = d == LEFT ? -1 : d == RIGHT ? 1 : 0, sy = d == UP ? -1 : d == DOWN ? 1 : 0;
            Path p = new Path();
            p.moveTo(padX + sx * tip, padY + sy * tip);
            p.lineTo(padX + sx * base - sy * w, padY + sy * base - sx * w);
            p.lineTo(padX + sx * base + sy * w, padY + sy * base + sx * w);
            p.close();
            c.drawPath(p, paint);
        }
        paint.setColor(0xFF0A1238);
        paint.setAlpha(alpha / 2);
        c.drawCircle(padX, padY, dp(9) * k, paint);
    }

    private void drawFace(Canvas c, int i, int alpha) {
        int bit = FACE[i];
        boolean on = down(bit);
        float x = faceCX(i), y = faceCY(i);
        RectF b = new RectF(x - faceR, y - faceR, x + faceR, y + faceR);
        fill(b, on, alpha);
        c.drawOval(b, paint);
        frame(on, alpha);
        c.drawOval(b, paint);
        String letter = bit == A ? "A" : bit == B ? "B" : bit == X ? "X" : "Y";
        label(c, letter, x, y + dp(3) * k, dp(21) * k, on ? GOLD_INK : Ff6Menu.TEXT, on ? 255 : Math.min(255, alpha + 50), Ff6Menu.SANS_BOLD);
        label(c, Lang.t(FACE_ROLE[i]), x, y + dp(19) * k, dp(10.5f) * k, on ? GOLD_INK : Ff6Menu.GOLD, on ? 255 : Math.min(255, alpha + 50), Ff6Menu.SANS_BOLD);
    }

    private void drawPill(Canvas c, int bit, String name, int alpha, boolean big) {
        RectF r = pills[bit];
        boolean on = down(bit);
        float round = r.height() / 2;
        fill(r, on, alpha);
        c.drawRoundRect(r, round, round, paint);
        frame(on, alpha);
        c.drawRoundRect(r, round, round, paint);
        float size = dp(big ? 17 : 12.5f);
        text.setTypeface(Ff6Menu.SANS_BOLD);
        text.setTextSize(size);
        float room = r.width() - dp(8), wide = text.measureText(name);
        if (wide > room) size *= room / wide;                   // "Select" in a narrow bar
        label(c, name, r.centerX(), r.centerY() + size * 0.36f, size, on ? GOLD_INK : Ff6Menu.TEXT,
                on ? 255 : Math.min(255, alpha + 40), Ff6Menu.SANS_BOLD);
    }

    /** The hide/show button: a small pad glyph, faint when the controls are away. */
    private void drawToggle(Canvas c) {
        int alpha = enabled ? 170 : 110;
        fill(toggle, false, alpha);
        c.drawOval(toggle, paint);
        frame(false, alpha - 40);
        c.drawOval(toggle, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Ff6Menu.TEXT);
        paint.setAlpha(Math.min(255, alpha + 40));
        float cx = toggle.centerX(), cy = toggle.centerY(), s = toggle.width() / 40f;
        RectF body = new RectF(cx - 12 * s, cy - 6 * s, cx + 12 * s, cy + 7 * s);
        c.drawRoundRect(body, 6 * s, 6 * s, paint);
        paint.setColor(0xFF0A1238);
        c.drawRect(cx - 8.5f * s, cy - 0.75f * s, cx - 3.5f * s, cy + 0.75f * s, paint);
        c.drawRect(cx - 6.75f * s, cy - 2.5f * s, cx - 5.25f * s, cy + 2.5f * s, paint);
        c.drawCircle(cx + 5 * s, cy - 1.5f * s, 1.4f * s, paint);
        c.drawCircle(cx + 8 * s, cy + 1.5f * s, 1.4f * s, paint);
        if (!enabled) {                                         // struck through: hidden
            paint.setColor(Ff6Menu.TEXT);
            paint.setAlpha(alpha + 40);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2 * s);
            c.drawLine(cx - 13 * s, cy + 11 * s, cx + 13 * s, cy - 11 * s, paint);
        }
    }

    private void label(Canvas c, String s, float x, float y, float size, int color, int alpha, Typeface face) {
        text.setTypeface(face);
        text.setTextSize(size);
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(color);
        text.setAlpha(alpha);
        c.drawText(s, x, y, text);
    }

    static boolean hasGamepad() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(id);
            if (device != null && !device.isVirtual()
                    && (device.supportsSource(InputDevice.SOURCE_GAMEPAD)
                    || device.supportsSource(InputDevice.SOURCE_JOYSTICK)))
                return true;
        }
        return false;
    }
}
