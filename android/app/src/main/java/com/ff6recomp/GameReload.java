package com.ff6recomp;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * Load anywhere's restart (GameActivity.restartInto). The game can only enter a save through its
 * title, and one process runs one game, so this black screen in the launcher's process waits for
 * the game's process to end, gets the save ready (SaveStates.prepareRestart) and starts the game
 * again with the intent it was given, now with that save to load. The game's own cover then keeps
 * "Loading your save…" up while it presses Continue at 8x, muted.
 */
public final class GameReload extends Activity {
    /** The game's next intent (GameActivity's, with the settings as they were). */
    static final String EXTRA_GAME = "game";
    /** The kept state to load (SaveStates.readKept), and its place for the cover. */
    static final String EXTRA_SAVE = "save", EXTRA_PLACE = "place";
    /** How long the ended game's process may take to go. */
    private static final long GAME_END_MS = 3000;

    private Intent game;
    private String save, place;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        game = Build.VERSION.SDK_INT >= 33 ? getIntent().getParcelableExtra(EXTRA_GAME, Intent.class)
                : getIntent().getParcelableExtra(EXTRA_GAME);
        setRequestedOrientation(GameSettings.orientation(this, game));
        // the game's language, which the in-game settings may have changed since the launcher's
        if (game != null) Lang.use(this, game.getIntExtra(GameSettings.LANGUAGE.key, GameSettings.LANGUAGE.fallback));
        save = getIntent().getStringExtra(EXTRA_SAVE);
        place = getIntent().getStringExtra(EXTRA_PLACE);
        SaveStates.Save s = save == null ? null : SaveStates.readKept(new File(save));
        String time = s == null ? "" : s.time();
        String label = place == null || place.isEmpty() ? time : time.isEmpty() ? place : place + "  ·  " + time;
        setContentView(GameActivity.coverView(this, Lang.t("Loading your save…"), label));
        immersive();
        if (state != null) return;                  // recreated: the first one is already at work
        new Thread(this::restart, "FF6 restart into a save").start();
    }

    /** The cover stays up: Back does not leave a half-started game. */
    @Override
    public void onBackPressed() {
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) immersive();
    }

    private void restart() {
        String failure = null, autoload = null;
        SaveStates.Save s = save == null ? null : SaveStates.readKept(new File(save));
        String gameDir = game == null ? null : game.getStringExtra(GameActivity.EXTRA_GAME_DIR);
        if (s == null || gameDir == null) {
            failure = Lang.t("The save state is missing or damaged.");
        } else if (!endGame()) {
            failure = Lang.t("The game did not close.");
        } else {
            try {
                autoload = SaveStates.prepareRestart(this, gameDir, s);
            } catch (IOException | RuntimeException e) {
                failure = PlayJob.describe(e);
            }
        }
        String why = failure, chosen = autoload == null || place == null || place.isEmpty() ? autoload
                : autoload + "|" + place;
        runOnUiThread(() -> {
            if (isDestroyed()) return;
            if (why != null) {
                Log.w(BuildInfo.LOG_TAG, "Load: could not restart into the save: " + why);
                Toast.makeText(this, Lang.t("Could not load the save.") + " " + why, Toast.LENGTH_LONG).show();
            } else {
                Log.i(BuildInfo.LOG_TAG, "Load: starting the game into the save (" + chosen + ")");
                game.putExtra(GameActivity.EXTRA_AUTOLOAD, chosen);
                if (chosen.startsWith("a")) game.putExtra(GameActivity.EXTRA_CONTINUE_FILE, save);
                try {
                    startActivity(game);
                } catch (RuntimeException e) {
                    Toast.makeText(this, Lang.t("Could not start the game.") + " " + PlayJob.describe(e), Toast.LENGTH_LONG).show();
                }
            }
            overridePendingTransition(0, 0);
            finish();
            overridePendingTransition(0, 0);
        });
    }

    /** End the game's process now and wait until it is gone: a new game must not start inside it.
     *  Its own end (GameActivity.onDestroy) came about 2 s after its window closed (seen on the
     *  test device), and nothing in it is kept: its settings were written before this started, an
     *  autosave replaces its file in one step, and the game it was playing is being left. */
    private boolean endGame() {
        long start = SystemClock.uptimeMillis();
        int ended = 0;
        while (SystemClock.uptimeMillis() - start < GAME_END_MS) {
            int pid = gamePid();
            if (pid == 0) return true;
            if (pid != ended) {
                android.os.Process.killProcess(pid);
                ended = pid;
            }
            SystemClock.sleep(30);
        }
        return gamePid() == 0;
    }

    private int gamePid() {
        List<ActivityManager.RunningAppProcessInfo> processes =
                getSystemService(ActivityManager.class).getRunningAppProcesses();
        if (processes == null) return 0;
        for (ActivityManager.RunningAppProcessInfo p : processes) {
            if ((getPackageName() + ":game").equals(p.processName)) return p.pid;
        }
        return 0;
    }

    private void immersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController bars = getWindow().getInsetsController();
            if (bars == null) return;
            bars.hide(android.view.WindowInsets.Type.systemBars());
            bars.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }
}
