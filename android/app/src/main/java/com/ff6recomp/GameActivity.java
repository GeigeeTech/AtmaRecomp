package com.ff6recomp;

import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.libsdl.app.SDLActivity;

import java.io.File;
import java.io.RandomAccessFile;

/**
 * Runs the game in its own process (":game", AndroidManifest.xml). SDL2 owns the window, the
 * GLES context and input; its thread calls SDL_main in libff6game.so, which boots the lifted
 * FF6.exe (ff6_game_jni.c). The game draws OpenGL 1.x, which gl4es turns into GLES2.
 *
 * Until the first frame is presented the boot log shows over the (black) surface; the native side
 * logs "first frame presented" and the overlay goes away. When the game stops (an unimplemented
 * import, a fault) the process ends and the launcher shows the last lines of the log.
 */
public final class GameActivity extends SDLActivity {
    static final String EXTRA_GAME_DIR = "game_dir";
    static final String EXTRA_MODS_PROFILE = "mods_profile";
    static final String EXTRA_COMPANION = "companion";
    private static final String FIRST_FRAME = "first frame presented";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView logView;
    private File logFile;
    private TouchControls controls;
    private Companion companion;
    // the virtual pad's buttons come from the touch deck (-1 while it is hidden) and the companion
    private int deckButtons = -1, panelButtons;
    private boolean companionShown;
    private static native void nativeTouchButtons(int buttons);
    static native byte[] nativeCompanionState();

    /** One button mask for the SDL virtual pad; -1 detaches it when nothing on screen drives it. */
    private void publishButtons() {
        nativeTouchButtons(deckButtons < 0 && !companionShown ? -1 : Math.max(deckButtons, 0) | panelButtons);
    }

    static File logFile(android.app.Activity a) {
        File dir = new File(a.getExternalFilesDir(null), "logs");
        dir.mkdirs();
        return new File(dir, "game.log");
    }

    @Override
    protected String[] getLibraries() {
        return new String[] { "SDL2", "ff6game" };      // the last one holds SDL_main
    }

    @Override
    protected String[] getArguments() {                 // SDL_main's argv[1..3]
        String gameDir = getIntent().getStringExtra(EXTRA_GAME_DIR);
        String profile = getIntent().getStringExtra(EXTRA_MODS_PROFILE);
        return new String[] { gameDir == null ? "" : gameDir, logFile(this).getAbsolutePath(),
                              profile == null ? "" : profile };
    }

    /** Developer switches for the game process (the FF6_* environment variables the native code
     *  reads, e.g. FF6_LOG_OBB=1): KEY=VALUE lines in files/env.txt, if that file exists. */
    private void loadDevEnv() {
        File f = new File(getExternalFilesDir(null), "env.txt");
        if (!f.isFile()) return;
        try {
            for (String line : java.nio.file.Files.readAllLines(f.toPath())) {
                line = line.trim();
                int eq = line.indexOf('=');
                if (line.startsWith("#") || eq <= 0) continue;
                android.system.Os.setenv(line.substring(0, eq).trim(), line.substring(eq + 1).trim(), true);
            }
        } catch (Exception ignored) {
            // no switches
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        loadDevEnv();
        logFile = logFile(this);
        logFile.delete();                               // the poll must not show the last run's log
        super.onCreate(state);
        if (mBrokenLibraries || mLayout == null) return;
        // a game: the screen stays on while it runs (otherwise Android's timeout pauses it)
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        controls = new TouchControls(this, buttons -> {
            deckButtons = buttons;
            publishButtons();
        }, android.system.Os.getenv("FF6_TOUCH_CONTROLS"));
        mLayout.addView(controls, new ViewGroup.LayoutParams(-1, -1));

        // the second screen (AYN Thor): on unless the launcher's setting or FF6_COMPANION=0 says not
        String c = android.system.Os.getenv("FF6_COMPANION");
        if (c != null ? !"0".equals(c) : getIntent().getBooleanExtra(EXTRA_COMPANION, true)) {
            companion = new Companion(this, new CompanionView.Host() {
                @Override public byte[] state() { return nativeCompanionState(); }
                @Override public void press(int bit, boolean down) {
                    panelButtons = down ? panelButtons | 1 << bit : panelButtons & ~(1 << bit);
                    publishButtons();
                }
                @Override public boolean touchPadShown() { return controls.isDeckShown(); }
                @Override public void toggleTouchPad() { controls.toggleDeck(); }
            }, shown -> {
                companionShown = shown;
                controls.setToggleVisible(!shown);
                if (!shown) panelButtons = 0;
                publishButtons();
            });
        }

        logView = new TextView(this);
        logView.setTextColor(MainActivity.TEXT);
        logView.setBackgroundColor(Color.argb(200, 0, 0, 0));
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logView.setPadding(24, 16, 24, 16);
        logView.setGravity(android.view.Gravity.BOTTOM);
        mLayout.addView(logView, new ViewGroup.LayoutParams(-1, -1));
        ui.post(this::poll);
    }

    private void poll() {
        String text = tail(logFile, 6144);
        if (text.contains(FIRST_FRAME)) {
            logView.setVisibility(View.GONE);
            return;
        }
        logView.setText(text);
        ui.postDelayed(this::poll, 300);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (companion != null) companion.start();
    }

    @Override
    protected void onPause() {
        if (controls != null) controls.releaseAll();
        super.onPause();
    }

    /** The companion leaves the second screen while the game is in the background. */
    @Override
    protected void onStop() {
        if (companion != null) companion.stop();
        super.onStop();
    }

    /** Leaving the game ends its process: the game loop never returns to SDL's onDestroy, which
     *  would otherwise wait for it (an ANR). Saving is the game's own job (M3). */
    @Override
    protected void onDestroy() {
        android.os.Process.killProcess(android.os.Process.myPid());
        super.onDestroy();
    }

    static String tail(File f, int bytes) {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            long len = r.length(), from = Math.max(0, len - bytes);
            byte[] buf = new byte[(int) (len - from)];
            r.seek(from);
            r.readFully(buf);
            return new String(buf, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
