package com.ff6recomp;

import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RelativeLayout;
import android.widget.TextView;

import org.libsdl.app.SDLActivity;
import org.libsdl.app.SDLSurface;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * Runs the game in its own process (":game", AndroidManifest.xml). SDL2 owns the window, the
 * GLES context and input; its thread calls SDL_main in libff6game.so, which boots the lifted
 * FF6.exe (ff6_game_jni.c). The game draws OpenGL 1.x, which gl4es turns into GLES2.
 *
 * A black cover says "Starting…" over the surface (the boot log stays in game.log, not on screen)
 * until the native side logs "first frame presented", or "Loading your save…" until the autoload
 * logs that the chosen save is loaded (src/hle/ff6_sdl2.c), so its title and Load Game presses
 * are not seen. When the game stops (an unimplemented import, a fault) the process ends and the
 * launcher shows the last lines of the log.
 */
public final class GameActivity extends SDLActivity {
    static final String EXTRA_GAME_DIR = "game_dir";
    static final String EXTRA_GAME_LIBRARY = "game_library";
    static final String EXTRA_MODS_PROFILE = "mods_profile";
    static final String EXTRA_COMPANION = "companion";
    static final String ASPECT_RATIO = "aspect_ratio";
    /** Pick a save at the title (FF6_AUTOLOAD, src/hle/ff6_sdl2.c). */
    static final String EXTRA_AUTOLOAD = "autoload";
    /** The launcher's touch-controls setting: "1" always, "0" never, absent without a controller. */
    static final String EXTRA_TOUCH_CONTROLS = "touch_controls";
    private static final String FIRST_FRAME = "first frame presented";
    private static final String[] AUTOLOAD_ENDED = {"autoload: the save is loaded", "autoload: no game after"};
    /** The cover goes this long after the first frame even if the autoload never says it ended. */
    private static final long AUTOLOAD_COVER_MS = 45_000;

    enum AspectRatio {
        ORIGINAL("Original (3:2)", 3, 2),
        WIDESCREEN("Widescreen (16:9)", 16, 9),
        FILL("Fill screen (stretch)", 0, 0);

        final String label;
        final int width, height;

        AspectRatio(String label, int width, int height) {
            this.label = label;
            this.width = width;
            this.height = height;
        }

        static AspectRatio read(String name) {
            for (AspectRatio ratio : values()) {
                if (ratio.name().equals(name)) return ratio;
            }
            return ORIGINAL;
        }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView cover;
    private boolean coverUntilLoaded;
    private long firstFrameAt;
    private File logFile;
    private TouchControls controls;
    private Companion companion;
    private static native void nativeTouchButtons(int buttons);
    private static native byte[] nativeCompanionState();
    private static native int nativeCompanionSet(int what, int value);
    private static native int nativeCompanionLoad(byte[] slot);
    private static native boolean nativeCompanionCancelLoad(int request);
    private static final int PANEL_SAVE = 3, PANEL_BATTLE = 4;
    /** The touch controller's bit for Y (TouchControls, src/hle/ff6_sdl2.c): FF6's menu button. */
    private static final int TOUCH_Y = 1 << 7;

    /** What the companion's buttons do. */
    private final class PanelCommands implements CompanionView.Commands {
        /** FF6 opens its menu with Y: pressed as the player's own controller when there is one,
         *  otherwise through the touch controller. */
        @Override public void menu() {
            int pad = gamepadId();
            if (pad >= 0) {
                long now = android.os.SystemClock.uptimeMillis();
                dispatchKeyEvent(new android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN,
                        android.view.KeyEvent.KEYCODE_BUTTON_Y, 0, 0, pad, 0, 0, android.view.InputDevice.SOURCE_GAMEPAD));
                ui.postDelayed(() -> dispatchKeyEvent(new android.view.KeyEvent(now, android.os.SystemClock.uptimeMillis(),
                        android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BUTTON_Y, 0, 0, pad, 0, 0,
                        android.view.InputDevice.SOURCE_GAMEPAD)), 120);
            } else {
                nativeTouchButtons(TOUCH_Y);
                ui.postDelayed(() -> { if (controls != null) controls.releaseAll(); }, 120);
            }
        }

        /** The game saves itself into its Continue slot (src/host/ff6_companion.c); once its file is
         *  written, that slot is kept as a save state (SaveStates). */
        @Override public void save(java.util.function.Consumer<String> note) {
            String game = getIntent().getStringExtra(EXTRA_GAME_DIR);
            if (saving || loading || game == null) return;
            saving = true;
            int request = nativeCompanionSet(PANEL_SAVE, 0);
            note.accept("Saving…");
            new Thread(() -> {
                String message = waitForSave(game, request);
                ui.post(() -> {
                    saving = false;
                    if (!isFinishing()) note.accept(message);
                });
            }, "FF6 save state").start();
        }

        /** Restore the newest kept state on the running game's field thread. */
        @Override public void load(java.util.function.Consumer<String> note) {
            if (loading) return;
            if (saving) {
                note.accept("Wait for the save to finish");
                return;
            }
            if ("battle".equals(companionStatus().optString("mode"))) {
                note.accept("Finish the battle before loading");
                return;
            }
            java.util.List<SaveStates.Save> kept = SaveStates.kept(GameActivity.this);
            if (kept.isEmpty()) {
                note.accept("No save states yet: Save keeps one");
                return;
            }
            SaveStates.Save save = kept.get(0);
            if (controls != null) controls.releaseAll();
            int request = nativeCompanionLoad(save.data);
            if (request == 0) {
                note.accept("Could not read the quicksave");
                return;
            }
            loading = true;
            note.accept("Loading…");
            new Thread(() -> {
                String message = waitForLoad(request, save);
                ui.post(() -> {
                    loading = false;
                    if (!isFinishing()) note.accept(message);
                });
            }, "FF6 load state").start();
        }

        @Override public int battle(int op, int arg) {
            return nativeCompanionSet(PANEL_BATTLE, op << 16 | (arg & 0xFFFF));
        }

        @Override public void set(int what, int value) {
            nativeCompanionSet(what, value);
        }
    }

    private boolean saving, loading;

    private String waitForSave(String game, int request) {
        long revision = -1;
        for (int i = 0; i < 100; i++) {
            SystemClock.sleep(100);
            if (revision < 0) {
                JSONObject state = companionStatus();
                if (state.optInt("saveRequest") != request) continue;
                switch (state.optString("saveError")) {
                    case "battle": return "Can't save during a battle";
                    case "no game": return "Enter the game before saving";
                    case "write failed": return "Could not write the quicksave. Try again.";
                    default: revision = state.optLong("saveRevision", -1);
                }
            }
            try {
                SaveStates.Save save = SaveStates.keepContinue(this, game, revision);
                if (save != null) return "Saved  ·  " + save.time();
            } catch (IOException e) {
                return "Could not keep the quicksave: " + e.getMessage();
            }
        }
        return "The game did not finish saving. Try again.";
    }

    private String waitForLoad(int request, SaveStates.Save save) {
        long deadline = SystemClock.uptimeMillis() + 3000;
        boolean waitingForField = true;
        while (true) {
            SystemClock.sleep(100);
            JSONObject state = companionStatus();
            if (state.optInt("loadRequest") == request) {
                return state.optString("loadError").isEmpty()
                        ? "Loaded  ·  " + save.time() : "Could not restore the quicksave";
            }
            if (waitingForField && SystemClock.uptimeMillis() >= deadline) {
                if (nativeCompanionCancelLoad(request)) return "Return to the field to load a quicksave";
                waitingForField = false;
            }
        }
    }

    private static JSONObject companionStatus() {
        try {
            return new JSONObject(new String(nativeCompanionState(), StandardCharsets.UTF_8));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private static int gamepadId() {
        for (int id : android.view.InputDevice.getDeviceIds()) {
            android.view.InputDevice d = android.view.InputDevice.getDevice(id);
            if (d != null && !d.isVirtual() && d.supportsSource(android.view.InputDevice.SOURCE_GAMEPAD)) return id;
        }
        return -1;
    }

    static File logFile(android.app.Activity a) {
        File dir = new File(a.getExternalFilesDir(null), "logs");
        dir.mkdirs();
        return new File(dir, "game.log");
    }

    @Override
    protected String[] getLibraries() {
        return new String[] { "SDL2" };
    }

    @Override
    public void loadLibraries() {
        super.loadLibraries();
        System.load(getMainSharedObject());
    }

    @Override
    protected String getMainSharedObject() {
        String path = getIntent().getStringExtra(EXTRA_GAME_LIBRARY);
        return path != null ? path : new File(getApplicationInfo().nativeLibraryDir, "libff6game.so").getPath();
    }

    @Override
    protected SDLSurface createSDLSurface(Context context) {
        return new GameSurface(context, AspectRatio.read(getIntent().getStringExtra(ASPECT_RATIO)));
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
        AspectRatio aspect = AspectRatio.read(getIntent().getStringExtra(ASPECT_RATIO));
        try {
            android.system.Os.setenv("FF6_WIDESCREEN", aspect == AspectRatio.WIDESCREEN ? "1" : "0", true);
        } catch (android.system.ErrnoException ignored) {
            // Use the original camera projection if the setting cannot be passed to the game.
        }
        String autoload = getIntent().getStringExtra(EXTRA_AUTOLOAD);
        if (autoload != null) {
            try {
                android.system.Os.setenv("FF6_AUTOLOAD", autoload, true);
            } catch (android.system.ErrnoException ignored) {
                // the title waits for the player instead
            }
        }
        logFile = logFile(this);
        logFile.delete();                               // the poll must not show the last run's log
        super.onCreate(state);
        if (mBrokenLibraries || mLayout == null) return;
        mLayout.setBackgroundColor(Color.BLACK);
        RelativeLayout.LayoutParams surfacePosition = new RelativeLayout.LayoutParams(-1, -1);
        surfacePosition.addRule(RelativeLayout.CENTER_IN_PARENT);
        mSurface.setLayoutParams(surfacePosition);
        setWindowStyle(true);
        // a game: the screen stays on while it runs (otherwise Android's timeout pauses it)
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        String touch = android.system.Os.getenv("FF6_TOUCH_CONTROLS");
        controls = new TouchControls(this, GameActivity::nativeTouchButtons,
                touch != null ? touch : getIntent().getStringExtra(EXTRA_TOUCH_CONTROLS));
        mLayout.addView(controls, new ViewGroup.LayoutParams(-1, -1));

        // the second screen (AYN Thor): on unless the launcher's setting or FF6_COMPANION=0 says not
        String c = android.system.Os.getenv("FF6_COMPANION");
        if (c != null ? !"0".equals(c) : getIntent().getBooleanExtra(EXTRA_COMPANION, true)) {
            companion = new Companion(this, GameActivity::nativeCompanionState, new PanelCommands());
        }

        coverUntilLoaded = autoload != null && !autoload.isEmpty();
        cover = new TextView(this);
        cover.setText(coverUntilLoaded ? "Loading your save…" : "Starting…");
        cover.setTextColor(MainActivity.DIM);
        cover.setBackgroundColor(Color.BLACK);
        cover.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        cover.setGravity(android.view.Gravity.CENTER);
        mLayout.addView(cover, new ViewGroup.LayoutParams(-1, -1));
        ui.post(this::poll);
    }

    /** The cover goes when the game logs its first frame, or with a save chosen, when it is loaded. */
    private void poll() {
        String log = tail(logFile, 6144);
        if (firstFrameAt == 0 && log.contains(FIRST_FRAME)) firstFrameAt = android.os.SystemClock.uptimeMillis();
        boolean ready = firstFrameAt != 0 && (!coverUntilLoaded
                || android.os.SystemClock.uptimeMillis() - firstFrameAt > AUTOLOAD_COVER_MS);
        for (String ended : AUTOLOAD_ENDED) ready |= firstFrameAt != 0 && log.contains(ended);
        if (ready) {
            cover.setVisibility(View.GONE);
            return;
        }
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

    private static final class GameSurface extends SDLSurface {
        private final AspectRatio aspect;

        GameSurface(Context context, AspectRatio aspect) {
            super(context);
            this.aspect = aspect;
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int height = MeasureSpec.getSize(heightSpec);
            if (aspect != AspectRatio.FILL) {
                int scale = Math.min(width / aspect.width, height / aspect.height);
                width = scale * aspect.width;
                height = scale * aspect.height;
            }
            if (width == 0 || height == 0) {
                super.onMeasure(widthSpec, heightSpec);
                return;
            }
            if (aspect != AspectRatio.FILL) {
                setMeasuredDimension(width, height);
                return;
            }
            // The explicit stretch setting keeps the original surface and scales it as a View.
            int scale = Math.min(width / 3, height / 2);
            if (scale == 0) {
                super.onMeasure(widthSpec, heightSpec);
                return;
            }
            setMeasuredDimension(3 * scale, 2 * scale);
            setScaleX(width / (3f * scale));
            setScaleY(height / (2f * scale));
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            super.surfaceChanged(holder, format, width, height);
            // Match the display refresh to the game's existing 60 Hz loop when Android can.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && holder.getSurface().isValid()) {
                holder.getSurface().setFrameRate(60, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
            }
        }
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
