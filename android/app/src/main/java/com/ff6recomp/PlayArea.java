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

/** Resize the live SDL surface in place. The companion has one host, even across rotations. */
final class PlayArea extends ViewGroup {
    private final View surface, slot, shade;
    private final TouchControls controls;
    private final TextView handle;
    private final AspectRatio aspect;
    private final int layout;
    private final float density;
    private final Rect game = new Rect(), panel = new Rect(), pad = new Rect();
    private boolean collapsed, open;
    private float buttonX = 0.5f, buttonY = 0.03f;

    PlayArea(Context context, View surface, View slot, TouchControls controls, AspectRatio aspect, int layout) {
        super(context);
        this.surface = surface;
        this.slot = slot;
        this.controls = controls;
        this.aspect = aspect;
        this.layout = layout;
        density = getResources().getDisplayMetrics().density;
        addView(surface);
        addView(controls);
        shade = new View(context);
        shade.setBackgroundColor(0x99000000);
        shade.setOnClickListener(v -> dismissOverlay());
        addView(shade);
        addView(slot);
        handle = Ff6Menu.text(context, "", 25, Ff6Menu.GOLD, true);
        handle.setGravity(Gravity.CENTER);
        handle.setBackground(Ff6Menu.window(context, true, true));
        handle.setOnClickListener(v -> {
            controls.releaseAll();
            if (layout == GameSettings.FLOATING) open = !open;
            else collapsed = !collapsed;
            requestLayout();
        });
        handle.setFocusable(false);
        if (layout == GameSettings.FLOATING) handle.setOnTouchListener(new Drag());
        addView(handle);
    }

    boolean dismissOverlay() {
        if (!open) return false;
        open = false;
        requestLayout();
        return true;
    }

    /** Shared by the launcher resolution preview and the actual window. A landscape handheld
     *  with too little room below the picture keeps using its separate companion display. */
    static boolean viewport(Rect out, int w, int h, float density, AspectRatio aspect, int layout,
                            boolean companion, boolean touch, boolean collapsed) {
        out.set(0, 0, w, h);
        boolean side = layout == GameSettings.SIDE_LEFT || layout == GameSettings.SIDE_RIGHT;
        if (side && w > h && companion && !collapsed) {
            int panelW = Math.min(w * 2 / 5, Math.max(Math.round(260 * density), w / 3));
            if (layout == GameSettings.SIDE_LEFT) out.left += panelW;
            else out.right -= panelW;
        }
        int below = h - Math.round(w * (float) aspect.height / aspect.width);
        boolean splitRoom = layout == GameSettings.SPLIT && below >= Math.max(200 * density, h / 4f);
        boolean stacked = (companion || touch) && layout != GameSettings.FLOATING && (h > w || splitRoom);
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
        boolean floating = enabled && layout == GameSettings.FLOATING;
        boolean side = enabled && w > h && (layout == GameSettings.SIDE_LEFT || layout == GameSettings.SIDE_RIGHT);
        boolean left = layout == GameSettings.SIDE_LEFT;
        if (!floating) open = false;
        boolean stacked = viewport(game, w, h, density, aspect, layout, enabled,
                controls.getVisibility() == VISIBLE, collapsed);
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
        if (stacked) {
            int free = h - game.bottom;
            if (enabled && layout == GameSettings.SPLIT) inset = controls.splitInset(w, free);
            int panelBottom = enabled ? h - (inset > 0 ? 0 : controls.portraitHeight(free)) : game.bottom;
            if (enabled) panel.set(inset, game.bottom, w - inset, panelBottom);
            pad.top = inset > 0 ? game.bottom : panelBottom;
        } else if (side && !collapsed) {
            panel.set(left ? 0 : pad.right, 0, left ? pad.left : w, h);
        } else if (open) {
            int pw = Math.max(0, Math.min(w - dp(24), Math.round(h * 1.25f)));
            int ph = Math.max(0, Math.min(h - dp(24), Math.round(w * 1.25f)));
            int x = (w - pw) / 2, y = (h - ph) / 2;
            panel.set(x, y, x + pw, y + ph);
            // Reserve a strip for Close when the panel nearly fills the display.
            if (x < dp(50) && y < dp(50)) panel.top = Math.min(panel.bottom, dp(52));
        }
        controls.setLayoutMode(stacked, inset);
        size(surface, game.width(), game.height());
        size(controls, pad.width(), pad.height());
        size(slot, panel.width(), panel.height());
        shade.setVisibility(open ? VISIBLE : GONE);
        size(shade, w, h);
        handle.setVisibility(side || floating ? VISIBLE : GONE);
        if (side || floating) {
            String icon = floating ? (open ? "×" : "▤") : (left == collapsed ? "›" : "‹");
            if (!icon.contentEquals(handle.getText())) handle.setText(icon);
            handle.setContentDescription(open || (side && !collapsed) ? Lang.t("Close") : Lang.t("Companion"));
            size(handle, dp(side ? 36 : 46), dp(46));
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
        if (layout == GameSettings.FLOATING) {
            x = open ? w - hw - dp(3) : Math.round(buttonX * (w - hw));
            y = open ? dp(3) : Math.round(buttonY * (h - hh));
        } else {
            x = layout == GameSettings.SIDE_LEFT ? pad.left : pad.right - hw;
            y = (h - hh) / 2;
        }
        handle.layout(x, y, x + hw, y + hh);
    }

    /** Store fractions so a moved button stays reachable through a resize. */
    private final class Drag implements OnTouchListener {
        private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private float downX, downY, x, y;
        private boolean moved;

        @Override public boolean onTouch(View v, MotionEvent event) {
            if (open) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    x = v.getLeft();
                    y = v.getTop();
                    moved = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                    if (!moved && Math.hypot(dx, dy) < slop) break;
                    moved = true;
                    buttonX = Math.max(0, Math.min(1, (x + dx) / Math.max(1, getWidth() - v.getWidth())));
                    buttonY = Math.max(0, Math.min(1, (y + dy) / Math.max(1, getHeight() - v.getHeight())));
                    requestLayout();
                    break;
                case MotionEvent.ACTION_UP:
                    if (!moved) v.performClick();
                    break;
            }
            return true;
        }
    }
}
