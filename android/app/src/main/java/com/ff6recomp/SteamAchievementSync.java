package com.ff6recomp;

import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;

import java.io.File;

/** Sends the game's pending unlocks over the launcher's existing Steam session. */
final class SteamAchievementSync {
    private static final long RETRY_MS = 30_000;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable sync = this::syncPending;
    private SteamSession session;
    private File folder;
    private FileObserver observer;
    private Thread worker;
    private boolean requested;
    private boolean paused;

    File folder() { return folder; }

    void start(SteamSession active, File accountFolder) {
        stop();
        session = active;
        folder = accountFolder;
        observer = new FileObserver(new File(folder, "pending"), FileObserver.CREATE | FileObserver.MOVED_TO) {
            @Override public void onEvent(int event, String name) {
                if (!SteamAchievements.validName(name)) return;
                ui.post(() -> {
                    if (session != active) return;
                    requested = true;
                    schedule(250);
                });
            }
        };
        observer.startWatching();
        requested = true;
        schedule(0);
    }

    void stop() {
        ui.removeCallbacks(sync);
        if (observer != null) {
            observer.stopWatching();
            observer = null;
        }
        session = null;
        folder = null;
        requested = false;
        if (worker != null) worker.interrupt();
    }

    void pause(boolean pause) {
        paused = pause;
        schedule(0);
    }

    private void schedule(long delay) {
        ui.removeCallbacks(sync);
        if (!paused && requested && worker == null && session != null && session.active()) {
            ui.postDelayed(sync, delay);
        }
    }

    private void syncPending() {
        SteamSession active = session;
        if (paused || worker != null || active == null || !active.active()) return;
        File accountFolder = folder;
        requested = false;
        worker = new Thread(() -> {
            boolean completed = false;
            try {
                SteamAchievements.sync(active, accountFolder);
                completed = true;
            } catch (Exception | LinkageError unavailable) {
                // The native queue is durable. A failed request leaves its unlocks for a retry.
            } finally {
                boolean retry = !completed;
                ui.post(() -> {
                    worker = null;
                    long delay = session == active && retry && !requested ? RETRY_MS : 0;
                    if (session == active) requested |= retry;
                    schedule(delay);
                });
            }
        }, "Steam achievement sync");
        worker.start();
    }
}
