package com.ff6recomp;

import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * Hosts one live companion, below the game in a tall window or on a secondary display.
 *
 * The presentation uses a non-focusable window, which keeps audio routing and controller focus
 * with the game activity;
 * key events that reach it anyway are handed to the game's activity. It follows displays being
 * added or removed, and is taken down while the game is in the background.
 */
final class Companion implements DisplayManager.DisplayListener {
    private final GameActivity activity;
    private final ViewGroup game;
    private int swapMode;
    private final CompanionView.SnapshotSource snapshots;
    private final CompanionView.Commands commands;
    private final DisplayManager displays;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final CompanionView.Session session = new CompanionView.Session();
    final FrameLayout slot;
    private CompanionView embedded;
    private Panel panel;
    private Display secondary;
    private boolean started;
    private boolean keepOn = true;

    Companion(GameActivity activity, CompanionView.SnapshotSource snapshots, CompanionView.Commands commands,
              ViewGroup game, int swapMode) {
        this.activity = activity;
        this.game = game;
        this.swapMode = swapMode;
        this.snapshots = snapshots;
        this.commands = commands;
        this.displays = (DisplayManager) activity.getSystemService(Context.DISPLAY_SERVICE);
        slot = new FrameLayout(activity);
        slot.setVisibility(View.GONE);
        // Wait until layout has finished before attaching a view or opening a presentation.
        slot.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if ((r == l) != (oldR == oldL) || (b == t) != (oldB == oldT)) ui.post(this::update);
        });
    }

    void start() {
        if (started) return;
        started = true;
        slot.setVisibility(View.VISIBLE);
        displays.registerDisplayListener(this, ui);
        refreshDisplay();
    }

    void stop() {
        if (!started) return;
        started = false;
        slot.setVisibility(View.GONE);
        displays.unregisterDisplayListener(this);
        secondary = null;
        removeEmbedded();
        dismiss();
    }

    /** The first presentation display that is on and is not the game's own. */
    @SuppressWarnings("deprecation")
    static Display pick(Activity activity) {
        Display game = Build.VERSION.SDK_INT >= 30 ? activity.getDisplay()
                : activity.getWindowManager().getDefaultDisplay();
        DisplayManager displays = activity.getSystemService(DisplayManager.class);
        for (Display d : displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (game != null && d.getDisplayId() == game.getDisplayId()) continue;
            if (d.getState() == Display.STATE_OFF) continue;
            return d;
        }
        return null;
    }

    private void loadSession() {
        session.load(activity.getIntent().getStringExtra(GameActivity.EXTRA_GAME_DIR),
                activity.getIntent().getStringExtra(GameActivity.EXTRA_MODS_PROFILE), activity.getCacheDir(),
                activity.getIntent().getIntExtra(GameSettings.LANGUAGE.key, GameSettings.LANGUAGE.fallback));
    }

    private void removeEmbedded() {
        if (embedded == null) return;
        embedded.stop();
        slot.removeView(embedded);
        embedded = null;
    }

    boolean hasSecondary() {
        return secondary != null;
    }

    void swapMode(int mode) {
        swapMode = mode;
        ui.post(this::update); // Finish the current menu event before moving its window.
    }

    boolean swapped() {
        return originalWindow() != null;
    }

    ViewGroup originalWindow() {
        return panel == null ? null : panel.home;
    }

    private static long pixels(Display display) {
        Display.Mode mode = display.getMode();
        return (long) mode.getPhysicalWidth() * mode.getPhysicalHeight();
    }

    @SuppressWarnings("deprecation")
    static boolean shouldSwap(Activity activity, Display other, int mode) {
        if (mode != 0) return mode == 2;
        Display local = activity.getWindowManager().getDefaultDisplay();
        return pixels(other) > pixels(local);
    }

    // The game's snapshot does not advance while the settings sheet is open.
    /** The in-game settings' Dim during cutscenes, for the panel wherever it shows. */
    void dimScenes(boolean on) {
        session.dimScenes = on;
    }

    void refreshCheats() {
        if (embedded != null) embedded.invalidate();
        if (panel != null) panel.view.invalidate();
    }

    private void refreshDisplay() {
        if (!started) return;
        boolean hadDisplay = hasSecondary();
        secondary = pick(activity);
        // Even a closed, zero-width floating panel needs a new layout on hotplug.
        if (hadDisplay != hasSecondary()) slot.requestLayout();
        update();
    }

    private void update() {
        if (!started || activity.isFinishing()) return;
        if (slot.getWidth() == 0) {
            removeEmbedded();
            dismiss();
            return;
        }
        if (slot.getHeight() > 0) {
            dismiss();
            if (embedded == null) {
                loadSession();
                embedded = new CompanionView(activity, snapshots, session, commands, true);
                slot.addView(embedded, new FrameLayout.LayoutParams(-1, -1));
                embedded.start();
            }
            return;
        }
        removeEmbedded();
        Display d = secondary;
        boolean swap = d != null && shouldSwap(activity, d, swapMode);
        if (panel != null && (d == null || panel.getDisplay().getDisplayId() != d.getDisplayId()
                || swap != swapped() || !panel.isShowing())) dismiss();
        if (d != null && panel == null) {
            try {
                loadSession();
                Panel p = new Panel(activity, d, swap);
                p.show();
                panel = p;
                p.attach();
            } catch (WindowManager.InvalidDisplayException | SecurityException e) {
                dismiss();
                secondary = null;                   // the display went away meanwhile
                slot.requestLayout();
            }
        }
    }

    /** GameActivity's idle rule: the panel holds the second screen on only while the game does. */
    void keepScreenOn(boolean on) {
        keepOn = on;
        Window w = panel == null ? null : panel.getWindow();
        if (w == null) return;
        if (on) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void dismiss() {
        if (panel == null) return;
        Panel old = panel;
        panel = null;
        old.view.stop();
        old.restore();
        old.dismiss();
    }

    @Override public void onDisplayAdded(int id) { refreshDisplay(); }
    @Override public void onDisplayRemoved(int id) { refreshDisplay(); }
    @Override public void onDisplayChanged(int id) { refreshDisplay(); }

    private final class Panel extends Presentation {
        final CompanionView view;

        // Keep the activity on Android's primary display. Presentations can only
        // target secondary displays, so exchange the views between the windows.
        final FrameLayout remote;
        final ViewGroup home;

        Panel(Context outer, Display display, boolean swap) {
            super(outer, display);
            home = swap ? (ViewGroup) game.getParent() : null;
            remote = new FrameLayout(getContext());
            view = new CompanionView(swap ? activity : getContext(), snapshots, session, commands, false);
        }

        void attach() {
            if (home != null) {
                home.removeView(game);
                remote.addView(game, -1, -1);
                home.addView(view, -1, -1);
                home.addOnLayoutChangeListener(homeResize);
            } else {
                remote.addView(view, -1, -1);
            }
            view.start();
        }

        private final View.OnLayoutChangeListener homeResize = (v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) game.requestLayout();
        };

        void restore() {
            if (home == null) return;
            home.removeOnLayoutChangeListener(homeResize);
            home.removeView(view);
            remote.removeView(game);
            home.addView(game, -1, -1);
        }

        @Override
        protected void onCreate(Bundle state) {
            super.onCreate(state);
            Window w = getWindow();
            w.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | (keepOn ? WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON : 0));
            setContentView(remote);
            hideBars(w);
            preferFastestMode(w);
        }

        @SuppressWarnings("deprecation")
        private void hideBars(Window w) {
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    c.hide(WindowInsets.Type.systemBars());
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            }
        }

        /** The panel animates little, but scrolling and presses look better at the display's top rate. */
        private void preferFastestMode(Window w) {
            Display.Mode best = null;
            Display.Mode cur = getDisplay().getMode();
            for (Display.Mode m : getDisplay().getSupportedModes()) {
                if (m.getPhysicalWidth() != cur.getPhysicalWidth() || m.getPhysicalHeight() != cur.getPhysicalHeight()) continue;
                if (best == null || m.getRefreshRate() > best.getRefreshRate()) best = m;
            }
            if (best != null) {
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.preferredDisplayModeId = best.getModeId();
                w.setAttributes(lp);
            }
        }

        /** A touch here is someone playing too (GameActivity.onUserInteraction). */
        @Override
        public boolean dispatchTouchEvent(MotionEvent e) {
            if (home != null) return activity.gameTouch(e, true);
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) activity.companionTouched();
            return super.dispatchTouchEvent(e);
        }

        // The window is not focusable; anything that still arrives belongs to the game.
        @Override
        public boolean dispatchKeyEvent(KeyEvent e) {
            return activity.dispatchKeyEvent(e);
        }

        @Override
        public boolean dispatchGenericMotionEvent(MotionEvent e) {
            if (e.isFromSource(android.view.InputDevice.SOURCE_CLASS_JOYSTICK)) return activity.dispatchGenericMotionEvent(e);
            return super.dispatchGenericMotionEvent(e);
        }
    }
}
