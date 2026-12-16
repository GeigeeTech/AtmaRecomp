package com.ff6recomp;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/**
 * The launcher's settings that the game reads when it starts: their keys (the same for the
 * preference and the intent extra), choices and defaults. The Settings page (MainActivity) shows
 * them, PlayJob passes them, GameActivity applies them (some as FF6_* variables for the native
 * side). A change takes effect the next time the game starts.
 */
final class GameSettings {
    private GameSettings() {}

    /** A setting with a fixed list of values: what each is called, and a line about it (both
     *  English here, looked up when shown: labels(), detail()). */
    static final class Choice {
        final String key;
        final int[] values;
        final String[] labels, details;
        final int fallback;

        Choice(String key, int fallback, int[] values, String[] labels, String[] details) {
            this.key = key;
            this.fallback = fallback;
            this.values = values;
            this.labels = labels;
            this.details = details;
        }

        int get(SharedPreferences p) {
            int v = p.getInt(key, fallback);
            return index(v) >= 0 ? v : fallback;
        }

        int index(int value) {
            for (int i = 0; i < values.length; i++) if (values[i] == value) return i;
            return -1;
        }

        String label(SharedPreferences p) {
            return Lang.t(labels[index(get(p))]);
        }

        /** The values' names, in the current language. */
        String[] labels() {
            String[] shown = new String[labels.length];
            for (int i = 0; i < labels.length; i++) shown[i] = Lang.t(labels[i]);
            return shown;
        }

        String detail(int i) {
            return Lang.t(details[i]);
        }
    }

    // ---- display ----------------------------------------------------------------------------------

    // Keep the existing preference and both original values when upgrading.
    static final int LANDSCAPE = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            PORTRAIT = ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT,
            SPLIT = 100, SIDE_RIGHT = 101, SIDE_LEFT = 102, FLOATING = 103;
    // Fraction of the window in thousandths, shared by the two sides. Zero uses the default.
    static final String SIDE_WIDTH = "side_width";

    static boolean isSide(int layout) {
        return layout == SIDE_LEFT || layout == SIDE_RIGHT;
    }

    static final Choice LAYOUT = new Choice("game_orientation", LANDSCAPE,
            new int[] {LANDSCAPE, PORTRAIT, SPLIT, SIDE_RIGHT, SIDE_LEFT, FLOATING},
            new String[] {Lang.mark("Landscape"), Lang.mark("Portrait"), Lang.mark("Adaptive Split"),
                    Lang.mark("Side by side · right"), Lang.mark("Side by side · left"), Lang.mark("Floating companion")},
            new String[] {"", Lang.mark("Companion and controls below the game on tall screens"),
                    Lang.mark("Fits the companion below the game, on the second screen or behind a floating button"),
                    Lang.mark("Game at full height, companion in the space beside it. Drag the arrow to resize, tap to hide"),
                    Lang.mark("Game at full height, companion in the space beside it. Drag the arrow to resize, tap to hide"),
                    Lang.mark("Drag the button to move it, tap to open the panel")});

    private static final int AUTO = 0;
    static final Choice SWAP = new Choice("swap_screens", AUTO, new int[] {AUTO, 1, 2},
            new String[] {Lang.mark("Auto"), Lang.mark("Off"), Lang.mark("On")},
            new String[] {Lang.mark("Game on the higher resolution screen"),
                    Lang.mark("Game on the launcher screen"), Lang.mark("Game on the other screen")});
    static final Choice ROTATION = rotation("game_rotation", AUTO);
    static final Choice LAUNCHER_ROTATION = rotation("launcher_rotation", LANDSCAPE);

    private static Choice rotation(String key, int fallback) {
        return new Choice(key, fallback, new int[] {AUTO, LANDSCAPE, PORTRAIT},
                new String[] {Lang.mark("Auto"), Lang.mark("Landscape"), Lang.mark("Portrait")},
                new String[] {"", "", ""});
    }

    static int launcherOrientation(SharedPreferences prefs) {
        int rotation = LAUNCHER_ROTATION.get(prefs);
        // The launcher has no SDL surface and can request a fixed portrait window.
        if (rotation == PORTRAIT) return ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        return rotation == AUTO ? ActivityInfo.SCREEN_ORIENTATION_FULL_USER : rotation;
    }

    /** The OS may keep a forced orientation or a multi-window shape despite our request. */
    static String rotationHint(int choice, int width, int height) {
        if ((choice == PORTRAIT && width > height) || (choice == LANDSCAPE && height > width))
            return Lang.t("Screen did not rotate. Check the device rotation lock or window size.");
        return "";
    }

    /** On dual-screen handhelds Android may rotate just the top screen or letterbox the
     *  activity. Keep the two screens aligned when there's a display for the companion. */
    static int orientation(Activity activity, int layout, int rotation, boolean companion) {
        if (rotation == PORTRAIT || rotation == LANDSCAPE) return rotation;
        if (layout == LANDSCAPE) return LANDSCAPE;
        if (companion && !activity.isInMultiWindowMode() && TouchControls.hasGamepad()
                && Companion.pick(activity) != null) return LANDSCAPE;
        return layout == PORTRAIT ? PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_FULL_USER;
    }

    static int orientation(Activity activity, Intent game) {
        if (game == null) return LANDSCAPE;
        return orientation(activity, game.getIntExtra(LAYOUT.key, LAYOUT.fallback),
                game.getIntExtra(ROTATION.key, ROTATION.fallback),
                game.getBooleanExtra(GameActivity.EXTRA_COMPANION, true));
    }

    /** Percent of the picture's size on screen the game draws at; the display scales it up. */
    static final Choice RESOLUTION = new Choice("render_scale", 100, new int[] {50, 67, 75, 85, 100},
            new String[] {Lang.mark("Lowest"), Lang.mark("Low"), Lang.mark("Medium"), Lang.mark("High"), Lang.mark("Full")},
            new String[] {Lang.mark("Coolest and longest battery"), "", "", "", Lang.mark("Sharpest picture")});

    static final String SHOW_FPS = "show_fps";
    /** Small icons in the game's top corner while a booster is on (BoosterIcons); on by default. */
    static final String BOOSTER_ICONS = "booster_icons";
    /** The companion dims while a scene plays (CompanionView); on by default. */
    static final String COMPANION_DIM = "companion_dim";

    /** Minutes without input before the screens may turn off while the game runs; 0 never. */
    static final Choice SCREEN_OFF = new Choice("idle_minutes", 3, new int[] {3, 10, 30, 0},
            new String[] {Lang.mark("After 3 minutes idle"), Lang.mark("After 10 minutes idle"),
                    Lang.mark("After 30 minutes idle"), Lang.mark("Never while playing")},
            new String[] {Lang.mark("Then the system's own screen timeout applies"), "", "",
                    Lang.mark("The screens stay on until you leave the game")});

    // ---- controls ---------------------------------------------------------------------------------

    static final Choice TOUCH_SIZE = new Choice("touch_size", 100, new int[] {85, 100, 120},
            new String[] {Lang.mark("Small"), Lang.mark("Medium"), Lang.mark("Large")},
            new String[] {Lang.mark("Covers less of the picture"), "", Lang.mark("Easier to hit")});

    /** Percent of the controls' usual opacity (they are see-through only over the picture). */
    static final Choice TOUCH_OPACITY = new Choice("touch_opacity", 100, new int[] {45, 100, 150},
            new String[] {Lang.mark("Faint"), Lang.mark("Medium"), Lang.mark("Solid")},
            new String[] {Lang.mark("See the game through them"), "", Lang.mark("Easiest to see")});

    static final String TOUCH_HAPTICS = "touch_haptics";

    // ---- gameplay ---------------------------------------------------------------------------------

    /** The battle speed a session starts with (R3 and the second screen change it while playing). */
    static final Choice BATTLE_SPEED = new Choice("battle_speed", 1, new int[] {1, 2, 3, 4},
            new String[] {"1×", "2×", "3×", "4×"},
            new String[] {Lang.mark("As the game plays"), "", "", Lang.mark("Fastest")});

    /** The game speed a session starts with, on the field and the world map (menus stay at 1×;
     *  battles have BATTLE_SPEED). R3 out of battle and the second screen change it while playing. */
    static final Choice GAME_SPEED = new Choice("game_speed", 1, new int[] {1, 2, 3, 4},
            new String[] {"1×", "2×", "3×", "4×"},
            new String[] {Lang.mark("As the game plays"), "", "", Lang.mark("Fastest")});

    /** Minutes of play between autosaves; 0 off. The old setting was a switch (GameActivity.EXTRA_AUTOSAVE). */
    static final Choice AUTOSAVE = new Choice("autosave_minutes", 1, new int[] {1, 5, 10, 0},
            new String[] {Lang.mark("Every minute"), Lang.mark("Every 5 minutes"), Lang.mark("Every 10 minutes"), Lang.mark("Off")},
            new String[] {Lang.mark("Also when you leave the game"), "", "", Lang.mark("Only the game's own saves")});

    static int autosaveMinutes(SharedPreferences p) {
        if (p.contains(AUTOSAVE.key)) return AUTOSAVE.get(p);
        return p.getBoolean(GameActivity.EXTRA_AUTOSAVE, true) ? 1 : 0;
    }

    // ---- language ---------------------------------------------------------------------------------

    /** The language of the game's text: FF6.exe's text slot (src/host/ff6_language.c), in the game's
     *  order. Slot 2 is empty. The in-game settings change it while playing. */
    static final Choice LANGUAGE = new Choice("language", 1, new int[] {0, 1, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12},
            new String[] {"日本語", "English", "Deutsch", "Français", "Italiano", "Español", "简体中文", "繁體中文",
                    "한국어", "ไทย", "Русский", "Português"},
            new String[] {Lang.mark("Japanese"), "", Lang.mark("German"), Lang.mark("French"), Lang.mark("Italian"),
                    Lang.mark("Spanish"), Lang.mark("Simplified Chinese"), Lang.mark("Traditional Chinese"), Lang.mark("Korean"),
                    Lang.mark("Thai"), Lang.mark("Russian"), Lang.mark("Brazilian Portuguese")});

    // ---- sound ------------------------------------------------------------------------------------

    static final Choice VOLUME = new Choice("volume", 100, new int[] {20, 40, 60, 80, 100},
            new String[] {"20%", "40%", "60%", "80%", "100%"},
            new String[] {"", "", "", "", Lang.mark("As the game mixes it")});

    // ---- to the game ------------------------------------------------------------------------------

    static Intent putExtras(Intent game, SharedPreferences p) {
        return game.putExtra(LAYOUT.key, LAYOUT.get(p))
                .putExtra(SWAP.key, SWAP.get(p))
                .putExtra(SIDE_WIDTH, p.getInt(SIDE_WIDTH, 0))
                .putExtra(ROTATION.key, ROTATION.get(p))
                .putExtra(RESOLUTION.key, RESOLUTION.get(p))
                .putExtra(SHOW_FPS, p.getBoolean(SHOW_FPS, false))
                .putExtra(BOOSTER_ICONS, p.getBoolean(BOOSTER_ICONS, true))
                .putExtra(COMPANION_DIM, p.getBoolean(COMPANION_DIM, true))
                .putExtra(SCREEN_OFF.key, SCREEN_OFF.get(p))
                .putExtra(TOUCH_SIZE.key, TOUCH_SIZE.get(p))
                .putExtra(TOUCH_OPACITY.key, TOUCH_OPACITY.get(p))
                .putExtra(TOUCH_HAPTICS, p.getBoolean(TOUCH_HAPTICS, true))
                .putExtra(BATTLE_SPEED.key, BATTLE_SPEED.get(p))
                .putExtra(GAME_SPEED.key, GAME_SPEED.get(p))
                .putExtra(AUTOSAVE.key, autosaveMinutes(p))
                .putExtra(LANGUAGE.key, LANGUAGE.get(p))
                .putExtra(VOLUME.key, VOLUME.get(p));
    }

    // ---- from the game ----------------------------------------------------------------------------

    /** The in-game settings' changes, for the launcher: the game runs in its own process, whose
     *  SharedPreferences the launcher's would overwrite, so it leaves them in this file (key=value)
     *  and the launcher takes them when it comes back (takeFromGame). */
    private static final String FROM_GAME = "settings_from_game.properties";
    /** What the game may set: GameMenu's choices and the controller layout. */
    static final List<String> FROM_GAME_KEYS = Arrays.asList(BATTLE_SPEED.key, GAME_SPEED.key, GameActivity.EXTRA_ENCOUNTERS,
            AUTOSAVE.key, LANGUAGE.key, VOLUME.key, SHOW_FPS, BOOSTER_ICONS, COMPANION_DIM, SCREEN_OFF.key, GameActivity.EXTRA_TOUCH_CONTROLS, TOUCH_SIZE.key,
            TOUCH_OPACITY.key, TOUCH_HAPTICS, GameActivity.EXTRA_COMPANION, LAYOUT.key, SWAP.key, ROTATION.key, SIDE_WIDTH, PadMap.PREF);

    /** The game process: one more change, added to those the launcher has not taken yet. */
    static synchronized void keepFromGame(Context c, String key, String value) {
        File f = new File(c.getFilesDir(), FROM_GAME), temp = new File(c.getFilesDir(), FROM_GAME + ".tmp");
        Properties p = read(f);
        p.setProperty(key, value);
        try (FileOutputStream out = new FileOutputStream(temp)) {
            p.store(out, "the in-game settings, for the launcher");
            out.getFD().sync();
        } catch (IOException e) {
            return;
        }
        if (!temp.renameTo(f)) temp.delete();
    }

    /** The launcher: the game's changes into its preferences; true if there were any. */
    static boolean takeFromGame(Context c, SharedPreferences prefs) {
        File f = new File(c.getFilesDir(), FROM_GAME);
        if (!f.isFile()) return false;
        Properties p = read(f);
        f.delete();
        SharedPreferences.Editor e = prefs.edit();
        boolean any = false;
        for (String key : p.stringPropertyNames()) {
            if (!FROM_GAME_KEYS.contains(key)) continue;
            String v = p.getProperty(key, "").trim();
            if (key.equals(GameActivity.EXTRA_TOUCH_CONTROLS)) {
                if (!v.equals("0") && !v.equals("1") && !v.equals("auto")) continue;
                e.putString(key, v);
            } else if (key.equals(PadMap.PREF)) {
                e.putString(key, PadMap.parse(v).toString());
            } else if (key.equals(SIDE_WIDTH) && v.equals("0")) {
                e.remove(SIDE_WIDTH);
            } else if (key.equals(SHOW_FPS) || key.equals(BOOSTER_ICONS) || key.equals(COMPANION_DIM) || key.equals(TOUCH_HAPTICS) || key.equals(GameActivity.EXTRA_COMPANION)) {
                e.putBoolean(key, v.equals("1"));
            } else {
                try {
                    e.putInt(key, Integer.parseInt(v));
                } catch (NumberFormatException bad) {
                    continue;
                }
                if (key.equals(AUTOSAVE.key)) e.remove(GameActivity.EXTRA_AUTOSAVE);
            }
            any = true;
        }
        e.apply();
        return any;
    }

    private static Properties read(File f) {
        Properties p = new Properties();
        if (!f.isFile()) return p;
        try (FileInputStream in = new FileInputStream(f)) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            p.clear();
        }
        return p;
    }

    /** Everything above back to its default (Settings' Restore default settings). */
    static void clear(SharedPreferences.Editor e) {
        for (Choice c : new Choice[] {LAYOUT, SWAP, ROTATION, LAUNCHER_ROTATION, RESOLUTION, SCREEN_OFF, TOUCH_SIZE, TOUCH_OPACITY, BATTLE_SPEED, GAME_SPEED, AUTOSAVE,
                LANGUAGE, VOLUME})
            e.remove(c.key);
        e.remove(SHOW_FPS).remove(BOOSTER_ICONS).remove(COMPANION_DIM).remove(TOUCH_HAPTICS).remove(SIDE_WIDTH).remove(GameActivity.EXTRA_AUTOSAVE);
    }
}
