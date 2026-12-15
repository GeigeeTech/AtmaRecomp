package com.ff6recomp;

import android.content.Context;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.TextView;

import com.ff6recomp.GameActivity.AspectRatio;

import java.util.function.IntConsumer;

/** Resize the live SDL surface in place. The companion has one host, even across rotations. */
final class PlayArea extends ViewGroup {
    private final View surface, slot, shade, divider;
    private final Companion companion;
    private final TouchControls controls;
    private final TextView handle, title, zoom;
    private final AspectRatio aspect;
    private final Drag drag;
    private final IntConsumer saveWidth;
    private int layout, sideWidth;
    private final float density;
    private final Rect game = new Rect(), panel = new Rect(), pad = new Rect();
    private boolean collapsed, floating, open, enlarged;
    private float buttonX = 0.5f, buttonY = 0.03f;
    private float overlayX = 1, overlayY = 1;

    PlayArea(Context context, View surface, Companion companion, TouchControls controls, AspectRatio aspect,
             int layout, int sideWidth, IntConsumer saveWidth) {
        super(context);
        this.surface = surface;
        this.companion = companion;
        this.slot = companion.slot;
        this.controls = controls;
        this.aspect = aspect;
        this.layout = layout;
        this.sideWidth = sideWidth;
        this.saveWidth = saveWidth;
        density = getResources().getDisplayMetrics().density;
        addView(surface);
        addView(controls);
        shade = new View(context);
        shade.setBackgroundColor(0x99000000);
        shade.setOnClickListener(v -> dismissOverlay());
        addView(shade);
        addView(slot);
        divider = new View(context);
        divider.setBackgroundColor(Ff6Menu.GOLD);
        divider.setAlpha(0.5f);
        addView(divider);
        title = panelButton(context, 15);
        title.setOnTouchListener(new MovePanel());
        zoom = panelButton(context, 22);
        zoom.setOnClickListener(v -> {
            enlarged = !enlarged;
            requestLayout();
        });
        handle = panelButton(context, 25);
        handle.setOnClickListener(v -> {
            controls.releaseAll();
            if (floating) open = !open;
            else collapsed = !collapsed;
            requestLayout();
        });
        drag = new Drag();
        handle.setOnTouchListener(drag);
    }

    private TextView panelButton(Context context, int size) {
        TextView view = Ff6Menu.text(context, "", size, Ff6Menu.GOLD, true);
        view.setGravity(Gravity.CENTER);
        view.setBackground(Ff6Menu.window(context, true, true));
        view.setFocusable(false);
        addView(view);
        return view;
    }

    void setGameLayout(int value) {
        if (layout == value) return;
        drag.cancel();
        controls.releaseAll();
        layout = value;
        collapsed = open = false;
        requestLayout();
    }

    boolean dismissOverlay() {
        if (!open) return false;
        open = false;
        requestLayout();
        return true;
    }

    /** Let a drag that starts on the floating controls reach them even at the screen edge. */
    boolean onFloatingControl(float x, float y) {
        if (!floating) return false;
        if (open) return x >= panel.left && x < panel.right && y >= panel.top - dp(46) && y < panel.top;
        return x >= handle.getLeft() && x < handle.getRight() && y >= handle.getTop() && y < handle.getBottom();
    }

    // Keep at least 360 dp for the game and 220 dp for the companion's compact controls.
    private static boolean fitsSide(int w, int h, float density) {
        return w > h && w >= Math.round(580 * density) && h >= Math.round(240 * density);
    }

    /** The companion's width beside the game: the player's dragged share, or by default the room
     *  the game's picture leaves when it is as tall as the window (FF7Recomp's Side by side, issue
     *  #10: a 21:9 phone keeps a full-height 16:9 picture with the companion in the side bars). */
    private static int panelWidth(int w, int h, float density, int share, AspectRatio aspect) {
        int desired = share > 0 ? Math.round(w * (share / 1000f)) : w - h / aspect.height * aspect.width;
        return clampWidth(w, density, desired);
    }

    private static int clampWidth(int w, float density, int desired) {
        int min = Math.max(w / 4, Math.round(220 * density));
        int max = Math.min(w / 2, w - Math.round(360 * density));
        return Math.min(max, Math.max(min, desired));
    }

    /** Shared by the launcher resolution preview and the actual window. */
    static boolean viewport(Rect out, int w, int h, float density, AspectRatio aspect, int layout,
                            boolean companion, boolean touch, boolean collapsed, int sideWidth) {
        out.set(0, 0, w, h);
        boolean side = GameSettings.isSide(layout);
        if (side && fitsSide(w, h, density)) {
            if (companion && !collapsed) {
                int width = panelWidth(w, h, density, sideWidth, aspect);
                if (layout == GameSettings.SIDE_LEFT) out.left += width;
                else out.right -= width;
            }
            return false;
        }
        if (layout == GameSettings.SPLIT || side) {
            int pictureHeight = w / aspect.width * aspect.height;
            int gameH = AdaptiveSplit.gameHeight(w, h, density, pictureHeight,
                    aspect == AspectRatio.FILL, companion, touch);
            if (gameH == 0) return false;
            out.bottom = gameH;
            return true;
        }
        boolean stacked = (companion || touch) && layout != GameSettings.FLOATING && h > w;
        out.bottom = aspect.gameAreaHeight(h, stacked);
        return stacked;
    }

    private int dp(int value) { return Math.round(value * density); }

    private static void size(View view, int w, int h) {
        view.measure(MeasureSpec.makeMeasureSpec(Math.max(0, w), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(Math.max(0, h), MeasureSpec.EXACTLY));
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(w, h);
        boolean enabled = slot.getVisibility() == VISIBLE;
        // Choose the layout using the original window even after a swap. Otherwise
        // a taller second screen can request an embedded panel and swap back forever.
        View home = companion.originalWindow();
        if (home != null) {
            int x = home.getWidth(), y = home.getHeight();
            boolean local = layout == GameSettings.FLOATING
                    || (GameSettings.isSide(layout) && fitsSide(x, y, density))
                    || viewport(game, x, y, density, aspect, layout, enabled,
                            controls.getVisibility() == VISIBLE && !controls.padHidden(), collapsed, sideWidth);
            if (local) enabled = false;
        }
        boolean side = home == null && GameSettings.isSide(layout) && fitsSide(w, h, density);
        boolean split = layout == GameSettings.SPLIT || (GameSettings.isSide(layout) && !side);
        boolean showHandle = side && enabled;
        boolean left = layout == GameSettings.SIDE_LEFT;
        boolean hiddenPad = split && controls.padHidden();
        boolean stacked = false;
        if (home != null) game.set(0, 0, w, h);
        else stacked = viewport(game, w, h, density, aspect, layout, enabled,
                controls.getVisibility() == VISIBLE && !hiddenPad, collapsed, sideWidth);
        floating = enabled && (layout == GameSettings.FLOATING || (split && !stacked && !companion.hasSecondary()));
        if (!floating) open = false;
        pad.set(game.left, 0, game.right, h);
        if (aspect != AspectRatio.FILL) {
            int scale = aspect.pictureScale(game.width(), game.height());
            int x = game.left + (game.width() - scale * aspect.width) / 2;
            int y = stacked ? 0 : (game.height() - scale * aspect.height) / 2;
            game.set(x, y, x + scale * aspect.width, y + scale * aspect.height);
        }

        // A zero-height slot with a width requests the external display. A zero-width
        // slot means the panel is disabled or dismissed on this screen.
        panel.set(0, 0, enabled && !side && !floating ? w : 0, 0);
        int inset = 0;
        // When the player hides the split pad, give its entire space to the companion.
        // Only the restore button remains, over the game like the landscape toggle.
        if (stacked && hiddenPad) {
            panel.set(0, game.bottom, w, h);
            pad.bottom = game.bottom;
        } else if (stacked) {
            int free = h - game.bottom;
            if (enabled && split) inset = controls.splitInset(w, free);
            int padH = inset > 0 ? 0 : controls.portraitHeight(free);
            if (enabled && split) padH = AdaptiveSplit.padHeight(free, density, padH);
            int panelBottom = enabled ? h - padH : game.bottom;
            if (enabled) panel.set(inset, game.bottom, w - inset, panelBottom);
            pad.top = inset > 0 ? game.bottom : panelBottom;
        } else if (showHandle && !collapsed) {
            panel.set(left ? 0 : pad.right, 0, left ? pad.left : w, h);
        } else if (open) {
            int margin = dp(8), bar = dp(46);
            int maxW = Math.max(0, w - 2 * margin), maxH = Math.max(0, h - bar - 2 * margin);
            int pw = enlarged ? Math.min(maxW, Math.round(maxH * 1.35f))
                    : Math.min(maxW, Math.max(dp(300), Math.round(Math.min(w * 0.42f, h * 0.8f))));
            int ph = Math.min(maxH, Math.round(pw * (enlarged ? 1.32f : 0.96f)));
            int x = margin + Math.round((maxW - pw) * (enlarged ? 0.5f : overlayX));
            int y = margin + bar + Math.round((maxH - ph) * (enlarged ? 0.5f : overlayY));
            panel.set(x, y, x + pw, y + ph);
            String caption = enlarged ? Lang.t("Companion") : "⠿  " + Lang.t("Companion");
            if (!caption.contentEquals(title.getText())) title.setText(caption);
            String symbol = enlarged ? "−" : "+";
            if (!symbol.contentEquals(zoom.getText())) zoom.setText(symbol);
            zoom.setContentDescription(enlarged ? Lang.t("Small") : Lang.t("Large"));
            size(title, pw - 2 * bar, bar);
            size(zoom, bar, bar);
        }
        // Keep the pad's touch targets clear of the divider, including the collapsed tab.
        if (showHandle) {
            if (left) pad.left += dp(44);
            else pad.right -= dp(44);
        }
        controls.setLayoutMode(stacked && !hiddenPad, inset, showHandle);
        size(surface, game.width(), game.height());
        size(controls, pad.width(), pad.height());
        size(slot, panel.width(), panel.height());
        shade.setVisibility(open ? VISIBLE : GONE);
        shade.setAlpha(enlarged ? 1f : 0.42f);
        title.setVisibility(open ? VISIBLE : GONE);
        zoom.setVisibility(open ? VISIBLE : GONE);
        size(shade, w, h);
        boolean expanded = showHandle && !collapsed;
        if (drag.resizing && (!expanded || w != getWidth() || h != getHeight())) drag.cancel();
        divider.setVisibility(expanded ? VISIBLE : GONE);
        if (expanded) size(divider, dp(1), h);
        handle.setVisibility(showHandle || floating ? VISIBLE : GONE);
        if (showHandle || floating) {
            String icon = floating ? (open ? "×" : "▤") : (left == collapsed ? "›" : "‹");
            if (!icon.contentEquals(handle.getText())) handle.setText(icon);
            handle.setContentDescription(expanded ? Lang.t("Drag the arrow to resize the companion, tap to hide or show it")
                    : Lang.t(open ? "Close" : "Companion"));
            size(handle, dp(showHandle ? 44 : 46), dp(46));
        }
    }

    private static void place(View v, Rect r) { v.layout(r.left, r.top, r.right, r.bottom); }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l, h = b - t;
        place(surface, game);
        place(controls, pad);
        shade.layout(0, 0, w, h);
        place(slot, panel);
        if (handle.getVisibility() != VISIBLE) return;
        int hw = handle.getMeasuredWidth(), hh = handle.getMeasuredHeight();
        int x, y;
        if (open) {
            x = panel.right - hw;
            y = panel.top - hh;
            title.layout(panel.left, y, x - hw, panel.top);
            zoom.layout(x - hw, y, x, panel.top);
        } else if (floating) {
            x = Math.round(buttonX * Math.max(0, w - hw));
            y = Math.round(buttonY * Math.max(0, h - hh));
        } else {
            boolean left = layout == GameSettings.SIDE_LEFT;
            x = left ? pad.left - hw : pad.right;
            y = (h - hh) / 2;
            if (!collapsed) {
                int edge = left ? panel.right : panel.left - divider.getMeasuredWidth();
                divider.layout(edge, 0, edge + divider.getMeasuredWidth(), h);
            }
        }
        handle.layout(x, y, x + hw, y + hh);
    }

    // A drag changes position only. Keep hit targets in sync without remeasuring SDL.
    private static void moveBy(View view, int dx, int dy) {
        if (dx != 0) view.offsetLeftAndRight(dx);
        if (dy != 0) view.offsetTopAndBottom(dy);
    }

    /** Remember the compact panel separately from its launcher and expanded view. */
    private final class MovePanel implements OnTouchListener {
        private float dx, dy;

        @Override public boolean onTouch(View v, MotionEvent event) {
            if (!open || enlarged) return true;
            int margin = dp(8);
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                dx = event.getRawX() - v.getLeft() + margin;
                dy = event.getRawY() - v.getTop() + margin;
            } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                int rangeX = getWidth() - panel.width() - 2 * margin;
                int rangeY = getHeight() - panel.height() - v.getHeight() - 2 * margin;
                if (rangeX > 0) overlayX = Math.max(0, Math.min(1, (event.getRawX() - dx) / rangeX));
                if (rangeY > 0) overlayY = Math.max(0, Math.min(1, (event.getRawY() - dy) / rangeY));
                int shiftX = margin + Math.round(rangeX * overlayX) - v.getLeft();
                int shiftY = margin + Math.round(rangeY * overlayY) - v.getTop();
                panel.offset(shiftX, shiftY);
                moveBy(slot, shiftX, shiftY);
                moveBy(title, shiftX, shiftY);
                moveBy(zoom, shiftX, shiftY);
                moveBy(handle, shiftX, shiftY);
            }
            return true;
        }
    }

    /** Preview a drag with the gold line. Resize SDL just once, when the finger lifts. */
    private final class Drag implements OnTouchListener {
        private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private float downX, downY, x, y;
        private boolean moved, resizing;
        private int proposed;

        void cancelResize() {
            if (!resizing) return;
            resizing = false;
            handle.setTranslationX(0);
            divider.setTranslationX(0);
            divider.setAlpha(0.5f);
        }

        void cancel() {
            cancelResize();
            moved = true;
        }

        @Override public boolean onTouch(View v, MotionEvent event) {
            if (open || (!floating && collapsed)) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    x = v.getLeft();
                    y = v.getTop();
                    moved = false;
                    resizing = !floating;
                    proposed = sideWidth;
                    break;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                    if (!moved && Math.hypot(dx, dy) < slop) break;
                    if (resizing) {
                        if (!moved && Math.abs(dx) < slop) break;
                        if (!moved) controls.releaseAll();
                        moved = true;
                        int sign = layout == GameSettings.SIDE_LEFT ? 1 : -1;
                        int w = getWidth();
                        int width = clampWidth(w, density, panel.width() + sign * Math.round(dx));
                        int standard = panelWidth(w, getHeight(), density, 0, aspect);
                        if (Math.abs(width - standard) <= dp(6)) width = standard;
                        proposed = width == standard ? 0 : Math.round(width * 1000f / w);
                        int offset = sign * (width - panel.width());
                        divider.setAlpha(1);
                        divider.setTranslationX(offset);
                        handle.setTranslationX(offset);
                        break;
                    }
                    if (!floating) break;
                    moved = true;
                    buttonX = Math.max(0, Math.min(1, (x + dx) / Math.max(1, getWidth() - v.getWidth())));
                    buttonY = Math.max(0, Math.min(1, (y + dy) / Math.max(1, getHeight() - v.getHeight())));
                    moveBy(v, Math.round(buttonX * Math.max(0, getWidth() - v.getWidth())) - v.getLeft(),
                            Math.round(buttonY * Math.max(0, getHeight() - v.getHeight())) - v.getTop());
                    break;
                case MotionEvent.ACTION_UP:
                    boolean commit = resizing && moved && proposed != sideWidth;
                    cancelResize();
                    if (!moved) v.performClick();
                    else if (commit) {
                        sideWidth = proposed;
                        saveWidth.accept(sideWidth);
                        requestLayout();
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    cancel();
                    break;
            }
            return true;
        }
    }
}
