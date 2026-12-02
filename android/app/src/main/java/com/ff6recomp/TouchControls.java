package com.ff6recomp;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridLayout;

import java.util.function.IntConsumer;

/** On-screen controls backed by an SDL game controller. */
final class TouchControls extends FrameLayout implements InputManager.InputDeviceListener {
    private static final int MIN_PRESS_MS = 70;
    private final IntConsumer publish;
    private final InputManager input;
    private final GridLayout directions;
    private final GridLayout actions;
    private int buttons;
    private boolean deckRequested, enabled;
    /** The launcher's setting: "1" always shown (even with a controller), "0" never, else only without one. */
    private String mode;

    TouchControls(Context context, IntConsumer publish, String setting) {
        super(context);
        this.publish = publish;
        input = context.getSystemService(InputManager.class);
        setMotionEventSplittingEnabled(true);

        directions = deck(Gravity.BOTTOM | Gravity.LEFT);
        addInput(directions, 0, 1, 0, "↑", "Up");
        addInput(directions, 2, 1, 1, "↓", "Down");
        addInput(directions, 1, 0, 2, "←", "Left");
        addInput(directions, 1, 2, 3, "→", "Right");
        addInput(directions, 0, 0, 8, "L", "Left shoulder");
        addInput(directions, 2, 2, 11, "Back", "Back");

        actions = deck(Gravity.BOTTOM | Gravity.RIGHT);
        addInput(actions, 2, 1, 4, "A", "A");
        addInput(actions, 1, 2, 5, "B", "B");
        addInput(actions, 1, 0, 6, "X", "X");
        addInput(actions, 0, 1, 7, "Y", "Y");
        addInput(actions, 0, 2, 9, "R", "Right shoulder");
        addInput(actions, 2, 0, 10, "Start", "Start");

        Button toggle = new Button(context);
        toggle.setText("Controls");
        toggle.setAllCaps(false);
        toggle.setFocusable(false);
        toggle.setAlpha(.76f);
        LayoutParams position = new LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.RIGHT);
        position.setMargins(dp(12), dp(10), dp(12), dp(10));
        addView(toggle, position);
        toggle.setOnClickListener(view -> {
            deckRequested = !deckRequested;
            updateControllerState();
        });
        mode = setting;
        deckRequested = !"0".equals(setting);
        updateControllerState();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        input.registerInputDeviceListener(this, new Handler(Looper.getMainLooper()));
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
        boolean gamepad = "1".equals(mode) ? false : "0".equals(mode) || hasGamepad();
        setVisibility(gamepad ? GONE : VISIBLE);
        boolean visible = !gamepad && deckRequested;
        directions.setVisibility(visible ? VISIBLE : GONE);
        actions.setVisibility(visible ? VISIBLE : GONE);
        if (visible != enabled) {
            enabled = visible;
            releaseAll();
        }
    }

    void releaseAll() {
        buttons = 0;
        publish.accept(enabled ? 0 : -1);
        releaseViews(directions);
        releaseViews(actions);
    }

    private void releaseViews(GridLayout deck) {
        for (int i = 0; i < deck.getChildCount(); i++) {
            PadButton b = (PadButton) deck.getChildAt(i);
            b.removeCallbacks(b.release);
            b.setPressed(false);
        }
    }

    private GridLayout deck(int gravity) {
        GridLayout g = new GridLayout(getContext());
        g.setColumnCount(3);
        g.setRowCount(3);
        g.setMotionEventSplittingEnabled(true);
        LayoutParams position = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, gravity);
        position.setMargins(dp(14), dp(12), dp(14), dp(12));
        addView(g, position);
        return g;
    }

    private void addInput(GridLayout deck, int row, int col, int index, String text, String label) {
        PadButton b = new PadButton(getContext(), index);
        b.setText(text);
        b.setContentDescription(label);
        b.setAllCaps(false);
        b.setFocusable(false);
        b.setTextSize(13);
        b.setPadding(0, 0, 0, 0);
        b.setAlpha(.78f);
        GridLayout.LayoutParams position = new GridLayout.LayoutParams(
                GridLayout.spec(row), GridLayout.spec(col));
        position.width = dp(54);
        position.height = dp(54);
        deck.addView(b, position);
    }

    private final class PadButton extends Button {
        private final int bit;
        private long down;
        private final Runnable release = () -> setButton(false);

        PadButton(Context context, int index) {
            super(context);
            bit = 1 << index;
            setOnClickListener(view -> {
                if (isPressed()) return;
                setButton(true);
                postDelayed(release, MIN_PRESS_MS);
            });
        }

        private void setButton(boolean pressed) {
            setPressed(pressed);
            if (!enabled) return;
            buttons = pressed ? buttons | bit : buttons & ~bit;
            publish.accept(buttons);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    removeCallbacks(release);
                    down = SystemClock.uptimeMillis();
                    setButton(true);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (isPressed()) performClick();
                    postDelayed(release, Math.max(0, down + MIN_PRESS_MS - SystemClock.uptimeMillis()));
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(release);
                    setButton(false);
                    return true;
                default:
                    return true;
            }
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static boolean hasGamepad() {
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
