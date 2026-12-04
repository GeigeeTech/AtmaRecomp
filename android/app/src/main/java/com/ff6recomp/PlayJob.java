package com.ff6recomp;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Play's work: the selected mods made ready (ModInstall), the game built on this device when
 * needed (DeviceBuild), then a game to start. It runs on its own thread in the app's process
 * while BuildService keeps that process in the foreground, so it carries on when the screen
 * turns off or the launcher is closed or recreated. The launcher and the notification watch its
 * State on the main thread. One at a time.
 */
final class PlayJob {
    enum Status { IDLE, RUNNING, READY, FAILED }

    static final int MODS = 0, BUILD = 1, START = 2;
    /** Set while a job runs, so a launcher started after the process died can say so. */
    static final String RUNNING_PREF = "play_running";
    /** How long the last full build took, for the estimate before this one has a pace. */
    private static final String FULL_BUILD_MS = "full_build_ms";
    private static final long DEFAULT_FULL_BUILD_MS = 5 * 60_000;      // a Screen off first build (NOTES M5)

    /** What Play was asked for. finishSetup: this Play ends the first-run setup. */
    record Request(String game, Set<String> selection, String autoload, boolean finishSetup) {}

    /** One moment of the job, as the launcher shows it. Times are SystemClock.elapsedRealtime(). */
    static final class State implements Cloneable {
        Status status = Status.IDLE;
        int stage = MODS;
        String label = "", detail = "";
        /** Of the current stage, 0-100, or -1 while unknown. */
        int percent = -1;
        long started, finished;
        /** Time left as estimated at etaAt, or -1. */
        long eta = -1, etaAt;
        boolean canceling, firstBuild;
        /** The build is translating or compiling (minutes of work), not just checking or linking. */
        boolean compiling;
        /** This job's build compiled (stays set once it has). */
        boolean compiled;
        /** FAILED: what failed, why, and whether the build log has more. */
        String error = "", reason = "";
        boolean buildFailed;
        /** READY: the game to start. */
        Intent launch;

        boolean running() {
            return status == Status.RUNNING;
        }

        /** Time left now, or -1. */
        long left() {
            return eta < 0 ? -1 : Math.max(0, eta - (SystemClock.elapsedRealtime() - etaAt));
        }

        @Override public State clone() {
            try {
                return (State) super.clone();
            } catch (CloneNotSupportedException e) {
                throw new AssertionError(e);
            }
        }
    }

    interface Listener {
        void changed(State state);
    }

    private static final PlayJob INSTANCE = new PlayJob();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "PlayJob"));
    private final List<Listener> listeners = new ArrayList<>();
    private State state = new State();
    /** A short message for the launcher once (such as "Canceled"), or null. */
    private String note;
    private volatile boolean cancel;
    private boolean launcherVisible;
    /** The last request, for Retry. */
    private Request last;
    /** How this job's build runs, as chosen in the launcher once it starts compiling: true, every
     *  core with the screen kept on; false, 4 compiles at once with the screen off; null, not
     *  chosen yet (run as false). */
    private volatile Boolean fastBuild;

    static PlayJob get() {
        return INSTANCE;
    }

    /** The current state (main thread). */
    State state() {
        return state;
    }

    void listen(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
        l.changed(state);
    }

    void unlisten(Listener l) {
        listeners.remove(l);
    }

    /** The launcher says when it is on screen: a ready game then starts from it, not a notification. */
    void launcherVisible(boolean visible) {
        launcherVisible = visible;
    }

    boolean launcherVisible() {
        return launcherVisible;
    }

    Request lastRequest() {
        return last;
    }

    Boolean fastBuild() {
        return fastBuild;
    }

    /** The launcher's choice (main thread). The build script reads it as it goes. */
    void chooseBuild(Context context, boolean fast) {
        fastBuild = fast;
        DeviceBuild.jobs(context, fast);
        for (Listener l : new ArrayList<>(listeners)) l.changed(state);
    }

    /** The one-time note, once. */
    String takeNote() {
        String n = note;
        note = null;
        return n;
    }

    /**
     * Starts Play's work, with BuildService holding the process in the foreground. False if one
     * is running or the service could not start (the app is not in the foreground).
     */
    boolean start(Context context, Request request) {
        if (state.running()) return false;
        Context app = context.getApplicationContext();
        try {
            app.startService(new Intent(app, BuildService.class));
        } catch (IllegalStateException | SecurityException error) {
            Log.w(BuildInfo.LOG_TAG, "Could not start the build service", error);
            return false;
        }
        cancel = false;
        note = null;
        last = request;
        fastBuild = null;
        DeviceBuild.jobs(app, false);
        State s = new State();
        s.status = Status.RUNNING;
        s.stage = MODS;
        s.label = "Checking your mods";
        s.started = SystemClock.elapsedRealtime();
        prefs(app).edit().putBoolean(RUNNING_PREF, true).apply();
        publish(s);
        worker.execute(() -> work(app, request, s.clone()));
        return true;
    }

    /** Stops at the next check; the work done so far is kept and reused. */
    void cancel() {
        if (!state.running() || cancel) return;
        cancel = true;
        State s = state.clone();
        s.canceling = true;
        publish(s);
    }

    /** Takes the ready game (READY), leaving the job idle. */
    Intent takeLaunch() {
        if (state.status != Status.READY) return null;
        Intent launch = state.launch;
        publish(new State());
        return launch;
    }

    /** Forgets a failure or a ready game no one started (the selection or folder changed). */
    void clear() {
        if (state.status == Status.READY || state.status == Status.FAILED) publish(new State());
    }

    private void publish(State s) {
        state = s;
        for (Listener l : new ArrayList<>(listeners)) l.changed(s);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("ff6recomp", Context.MODE_PRIVATE);
    }

    // ---- the worker thread --------------------------------------------------------------------

    /** The worker's own copy, published (copied) to the main thread when it changes. */
    private long lastPost, paceAt;
    private int paceStage = -1, paceFrom;

    private void post(State w, boolean now) {
        long t = SystemClock.elapsedRealtime();
        if (!now && t - lastPost < 120) return;
        lastPost = t;
        State copy = w.clone();
        main.post(() -> {
            if (!state.running()) return;              // the final state is already out
            copy.canceling = cancel;
            publish(copy);
        });
    }

    /** The estimate: this stage's own pace once it has one, before that the last full build's time. */
    private void estimate(State w, long priorBuild, long buildStarted) {
        long t = SystemClock.elapsedRealtime();
        if (w.percent >= 0 && w.stage != paceStage) {
            paceStage = w.stage;
            paceAt = t;
            paceFrom = w.percent;
        }
        int gained = w.percent - paceFrom;
        long spent = t - paceAt;
        if (w.stage == paceStage && gained >= 3 && spent >= 15_000) {
            w.eta = spent * (100 - w.percent) / gained;
        } else if (w.stage == BUILD && priorBuild > 0) {
            long left = priorBuild - (t - buildStarted);
            // a partial rebuild (a few files) starts near the end: what is left of a full build
            if (w.percent >= 0) left = Math.min(left, priorBuild * (100 - w.percent) / 100);
            w.eta = left > 0 ? left : -1;
        } else {
            w.eta = -1;
        }
        w.etaAt = t;
    }

    private void work(Context app, Request r, State w) {
        ModsPrep.Progress cancellation = new ModsPrep.Progress() {
            @Override public void step(String message) {
                // ModInstall reports through its Update observer
            }

            @Override public void check() throws IOException {
                ModsPrep.Progress.super.check();
                if (cancel) throw new InterruptedIOException("Canceled.");
            }
        };
        SharedPreferences prefs = prefs(app);
        boolean building = false;
        paceStage = -1;
        try {
            File game = new File(r.game());
            if (!new File(game, "FF6.exe").isFile()) throw new IOException("The game folder " + r.game()
                    + " is missing or was moved. Choose it again in Game Files.");
            File profile = ModInstall.run(app, game, r.selection(), cancellation, update -> {
                w.stage = MODS;
                w.label = update.phase();
                w.detail = (update.mods() > 0 ? String.format(Locale.US, "Mod %d of %d · ", Math.max(1, update.mod()),
                        update.mods()) : "") + (update.detail() == null ? "" : update.detail());
                w.percent = update.percent();
                estimate(w, 0, 0);
                post(w, false);
            });
            cancellation.check();
            building = true;
            w.stage = BUILD;
            w.firstBuild = !DeviceBuild.hasLibrary(app);
            w.label = w.firstBuild ? "Getting ready to build" : "Checking the game build";
            w.detail = "";
            w.percent = -1;
            if (w.firstBuild) {
                long needed = Math.max(256L << 20, DeviceBuild.FIRST_BUILD_BYTES - DeviceBuild.workBytes(app));
                long free = app.getFilesDir().getUsableSpace();
                if (free < needed) throw new IOException(String.format(Locale.US, "The first build needs about "
                        + "%.1f GB of free storage, and %.1f GB is free. Free up some space, then press Retry.",
                        needed / 1073741824.0, free / 1073741824.0));
            }
            long buildStarted = SystemClock.elapsedRealtime();
            long prior = prefs.getLong(FULL_BUILD_MS, DEFAULT_FULL_BUILD_MS);
            estimate(w, w.firstBuild ? prior : 0, buildStarted);
            post(w, true);
            boolean[] full = {false};
            File library = DeviceBuild.prepare(app, game, profile, cancellation, step -> {
                full[0] |= step.full();
                w.compiling = step.full() || step.label().startsWith("Translating")
                        || step.label().startsWith("Compiling") && step.percent() < 99;
                w.compiled |= w.compiling;
                w.label = step.label();
                w.detail = step.detail();
                w.percent = step.percent();
                estimate(w, full[0] || w.firstBuild ? prior : 0, buildStarted);
                post(w, true);
            });
            cancellation.check();
            if (full[0]) prefs.edit().putLong(FULL_BUILD_MS, SystemClock.elapsedRealtime() - buildStarted).apply();
            if (r.finishSetup()) prefs.edit().putBoolean(MainActivity.SETUP_COMPLETE, true).remove(MainActivity.SETUP_STEP).apply();

            String touch = prefs.getString(MainActivity.TOUCH_CONTROLS, "auto");
            w.launch = new Intent(app, GameActivity.class)
                    .putExtra(GameActivity.EXTRA_GAME_DIR, r.game())
                    .putExtra(GameActivity.EXTRA_GAME_LIBRARY, library.getAbsolutePath())
                    .putExtra(GameActivity.EXTRA_MODS_PROFILE, profile == null ? "" : profile.getAbsolutePath())
                    .putExtra(GameActivity.ASPECT_RATIO, GameActivity.AspectRatio.read(
                            prefs.getString(GameActivity.ASPECT_RATIO, null)).name())
                    .putExtra(GameActivity.EXTRA_TOUCH_CONTROLS, "auto".equals(touch) ? null : touch)
                    .putExtra(GameActivity.EXTRA_AUTOLOAD, r.autoload())
                    .putExtra(GameActivity.EXTRA_AUTOSAVE, prefs.getBoolean(GameActivity.EXTRA_AUTOSAVE, true))
                    .putExtra(GameActivity.EXTRA_ENCOUNTERS, prefs.getInt(GameActivity.EXTRA_ENCOUNTERS, 100))
                    .putExtra(GameActivity.EXTRA_COMPANION, prefs.getBoolean("companion", true));
            w.status = Status.READY;
            w.stage = START;
            // a Screen off build waits here for Start game, so "ready", not "starting"
            w.label = profile == null ? "Ready: the original game" : "Ready with your mods";
            w.detail = "";
            w.percent = 100;
            w.eta = -1;
        } catch (Exception | OutOfMemoryError e) {
            if (cancel) {
                w.status = Status.IDLE;
                main.post(() -> note = "Stopped. Steps that finished are kept, so the next Play does not repeat them.");
            } else {
                Log.w(BuildInfo.LOG_TAG, "Play failed", e);
                w.status = Status.FAILED;
                w.buildFailed = building;
                w.error = building ? "Could not build the game" : "Could not get the mods ready";
                w.reason = describe(e);
            }
        } finally {
            prefs.edit().remove(RUNNING_PREF).apply();
        }
        w.canceling = false;
        w.finished = SystemClock.elapsedRealtime();
        State done = w.clone();
        main.post(() -> publish(done));
    }

    /** An exception's message, or its kind when it has none. */
    static String describe(Throwable e) {
        String m = e.getMessage();
        if (m == null || m.trim().isEmpty()) return e.getClass().getSimpleName().replaceAll("([a-z])([A-Z])", "$1 $2") + ".";
        return m.trim();
    }
}
