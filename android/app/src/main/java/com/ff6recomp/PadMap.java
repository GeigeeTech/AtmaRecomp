package com.ff6recomp;

import android.app.AlertDialog;
import android.content.Context;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ListView;

import java.util.function.Function;
import java.util.function.IntConsumer;

/**
 * The launcher's "Controller buttons": which button does each of the game's functions, as the
 * 2015 launcher's controller page did.
 *
 * The game keeps its own layout (A confirms, B cancels, X the hint banner or Auto in battle,
 * Y the menu; R3 the game speed, or the battle speed in battle, src/hle/ff6_sdl2.c). GameActivity
 * rewrites a physical controller's buttons before SDL reads them, so the game, the companion's speeds and
 * the touch controller (which has its own labelled buttons and is not remapped) need nothing.
 *
 * Stored as "function=button,..." with Android key codes, only where they differ; the map is
 * always a permutation of BUTTONS, so no button is lost and none does two things.
 */
final class PadMap {
    static final String PREF = "pad_map";
    static final String EXTRA = "pad_map";

    /** The buttons a function can move between: the face buttons, shoulders, Start, Select, sticks. */
    static final int[] BUTTONS = {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR,
    };
    static final String[] BUTTON_NAMES = {"A", "B", "X", "Y", "L", "R", "Start", "Select", "L3", "R3"};
    /** What the game does with each of BUTTONS, as it expects them. L, R, Start and Select
     *  are named after their buttons: what they do depends on the screen. */
    static final String[] FUNCTIONS = {Lang.mark("Confirm"), Lang.mark("Cancel"), Lang.mark("Hint · Auto battle"),
            Lang.mark("Menu"), Lang.mark("L button"), Lang.mark("R button"), Lang.mark("Start button"),
            Lang.mark("Select button"), Lang.mark("In-game settings"), Lang.mark("Speed")};
    /** shortName's part of a function's name (English, as FUNCTIONS: looked up when shown). */
    private static final String HINT = Lang.mark("Hint");

    /** physical[i]: the button that does function i (the game's BUTTONS[i]). */
    private final int[] physical = BUTTONS.clone();

    static PadMap parse(String s) {
        PadMap m = new PadMap();
        if (s == null || s.isEmpty()) return m;
        for (String pair : s.split(",")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            try {
                m.assign(index(Integer.parseInt(pair.substring(0, eq).trim())),
                        Integer.parseInt(pair.substring(eq + 1).trim()));
            } catch (NumberFormatException ignored) {
                // a damaged entry: that function keeps its button
            }
        }
        return m;
    }

    @Override public String toString() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < BUTTONS.length; i++) {
            if (physical[i] == BUTTONS[i]) continue;
            if (b.length() > 0) b.append(',');
            b.append(BUTTONS[i]).append('=').append(physical[i]);
        }
        return b.toString();
    }

    boolean isDefault() { return toString().isEmpty(); }

    /** The button that does function i. */
    int button(int function) { return physical[function]; }

    /** Function i on that button; the function that had it takes function i's old button. */
    void assign(int function, int button) {
        int other = -1;
        for (int i = 0; i < physical.length; i++) if (physical[i] == button) other = i;
        if (function < 0 || other < 0) return;
        physical[other] = physical[function];
        physical[function] = button;
    }

    /** The button the game should see for a press of this one. */
    int gameButton(int pressed) {
        for (int i = 0; i < physical.length; i++) if (physical[i] == pressed) return BUTTONS[i];
        return pressed;
    }

    /** The button to press for the game to see this one (the companion's Menu presses Y). */
    int physicalFor(int gameButton) {
        int i = index(gameButton);
        return i < 0 ? gameButton : physical[i];
    }

    /** A controller's button event as the game should see it: the same event if nothing moved.
     *  Only gamepad button codes are in BUTTONS, whatever source a controller reports them from
     *  (some report their buttons as keyboard keys), so a keyboard is never touched. */
    KeyEvent remap(KeyEvent e) {
        int to = gameButton(e.getKeyCode());
        if (to == e.getKeyCode()) return e;
        return new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(), to, e.getRepeatCount(),
                e.getMetaState(), e.getDeviceId(), e.getScanCode(), e.getFlags(), e.getSource());
    }

    static String name(int button) {
        int i = index(button);
        return i < 0 ? "?" : BUTTON_NAMES[i];
    }

    /** The settings row's value: "Standard", or the functions that moved ("Menu on X, Hint on Y"). */
    String label() {
        if (isDefault()) return Lang.t("Standard");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < BUTTONS.length; i++) {
            if (physical[i] == BUTTONS[i] || FUNCTIONS[i].isEmpty()) continue;
            if (b.length() > 0) b.append(", ");
            b.append(Lang.f("%1$s on %2$s", shortName(i), name(physical[i])));
        }
        return b.length() == 0 ? Lang.t("Standard") : b.toString();
    }

    /** A button in the chooser, with the function it has now when that says more than its name:
     *  "Y · Menu", "R3 · Speed", but "L" for L still doing L's job. */
    String buttonLabel(int b) {
        int f = 0;
        while (physical[f] != BUTTONS[b]) f++;
        boolean own = f == b && FUNCTIONS[f].equals(BUTTON_NAMES[b] + " button");
        return FUNCTIONS[f].isEmpty() || own ? BUTTON_NAMES[b] : BUTTON_NAMES[b] + "  ·  " + shortName(f);
    }

    /** A function's name in the current language. */
    static String functionName(int function) {
        return Lang.t(FUNCTIONS[function]);
    }

    static String shortName(int function) {
        String f = FUNCTIONS[function];
        int dot = f.indexOf(" · ");
        return Lang.t(dot < 0 ? f : f.substring(0, dot));
    }

    static int index(int button) {
        for (int i = 0; i < BUTTONS.length; i++) if (BUTTONS[i] == button) return i;
        return -1;
    }

    /** A press counts on release, after the dialog has received its matching down event. */
    void capture(Context context, int function, IntConsumer bound, Function<AlertDialog.Builder, AlertDialog> show) {
        String current = name(button(function));
        String prompt = Lang.f("Press the button for %1$s.\n\nIt is %2$s now. Press %2$s to keep it.", shortName(function), current);
        AlertDialog dialog = show.apply(Ff6Menu.dialog(context)
                .setTitle(functionName(function))
                .setMessage(prompt)
                .setNeutralButton(Lang.t("Choose from a list"), (d, w) -> {
                    String[] names = new String[BUTTONS.length];
                    for (int b = 0; b < names.length; b++) names[b] = buttonLabel(b);
                    controllerListKeys(show.apply(Ff6Menu.dialog(context)
                            .setTitle(functionName(function))
                            .setSingleChoiceItems(names, index(button(function)), (list, which) -> {
                                list.dismiss();
                                bound.accept(BUTTONS[which]);
                            })
                            .setNegativeButton(android.R.string.cancel, null)));
                })
                .setNegativeButton(android.R.string.cancel, null));
        if (dialog == null) return;
        int[] down = {0};
        dialog.setOnKeyListener((d, code, event) -> {
            if (!KeyEvent.isGamepadButton(code)) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) down[0] = code;
                return true;
            }
            if (event.getAction() != KeyEvent.ACTION_UP || code != down[0]) return true;
            down[0] = 0;
            if (event.isCanceled()) return true;
            View focused = dialog.getCurrentFocus();
            if (code == KeyEvent.KEYCODE_BUTTON_A && focused instanceof Button) {
                focused.performClick();
            } else if (index(code) < 0) {
                dialog.setMessage(prompt + "\n\n" + Lang.t("Choose A, B, X, Y, L, R, Start, Select, L3 or R3."));
            } else {
                d.dismiss();
                bound.accept(code);
            }
            return true;
        });
    }

    /** Confirm and Back use the physical buttons while editing their bindings. */
    static void controllerListKeys(AlertDialog dialog) {
        if (dialog == null) return;
        dialog.setOnKeyListener((d, code, event) -> {
            if (code != KeyEvent.KEYCODE_BUTTON_A && code != KeyEvent.KEYCODE_BUTTON_B) return false;
            if (event.getAction() != KeyEvent.ACTION_UP || event.isCanceled()) return true;
            if (code == KeyEvent.KEYCODE_BUTTON_B) {
                d.dismiss();
            } else if (dialog.getCurrentFocus() instanceof Button) {
                dialog.getCurrentFocus().performClick();
            } else {
                ListView list = dialog.getListView();
                int selected = list.getSelectedItemPosition();
                if (selected >= 0) list.performItemClick(list.getSelectedView(), selected, list.getSelectedItemId());
                else list.setSelection(0);
            }
            return true;
        });
    }
}
