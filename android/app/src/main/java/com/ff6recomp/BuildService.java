package com.ff6recomp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * Keeps the app's process in the foreground (and the CPU awake) while Play's work (PlayJob)
 * runs, so it carries on with the screen off or the launcher closed. Its notification shows the
 * stage and percent with a Stop action; when the work ends away from the launcher it says so
 * ("Game ready, tap to play" or what failed). Stops itself when the job does.
 */
public final class BuildService extends Service implements PlayJob.Listener {
    static final String ACTION_STOP = "com.ff6recomp.action.STOP_PLAY";
    private static final String CHANNEL = "game_build", DONE_CHANNEL = "game_ready";
    private static final int ONGOING = 1, DONE = 2;
    /** The wake lock's limit: well past the longest build, so a stuck one cannot drain the battery. */
    private static final long WAKE_LIMIT_MS = 90 * 60_000;
    private PowerManager.WakeLock wakeLock;
    private NotificationManager notifications;
    private boolean foreground, listening;
    private long lastShown;
    private String lastLabel = "";

    @Override
    public void onCreate() {
        super.onCreate();
        notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "Game build",
                NotificationManager.IMPORTANCE_LOW));
        notifications.createNotificationChannel(new NotificationChannel(DONE_CHANNEL, "Game ready",
                NotificationManager.IMPORTANCE_DEFAULT));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        PlayJob job = PlayJob.get();
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            job.cancel();
            return START_NOT_STICKY;
        }
        if (!job.state().running()) {                   // already over (a quick start)
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!foreground) {
            try {
                startForeground(ONGOING, progress(job.state()), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                foreground = true;
            } catch (RuntimeException error) {
                // Android refused (the app went to the background first): the work still runs
                Log.w("FF6Recomp", "Could not show the build notification", error);
            }
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager.class).newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "FF6Recomp:GameBuild");
            wakeLock.acquire(WAKE_LIMIT_MS);
        }
        if (!listening) {
            listening = true;
            notifications.cancel(DONE);
            job.listen(this);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void changed(PlayJob.State s) {
        if (s.running()) {
            // at most once a second, except when the step changes
            long now = SystemClock.elapsedRealtime();
            if (!foreground || now - lastShown < 1000 && s.label.equals(lastLabel)) return;
            lastShown = now;
            lastLabel = s.label;
            notifications.notify(ONGOING, progress(s));
            return;
        }
        // a build left to run with the screen off turns it back on when it is over
        if (s.compiled && s.status != PlayJob.Status.IDLE && !Boolean.TRUE.equals(PlayJob.get().fastBuild())) wakeScreen();
        if (!PlayJob.get().launcherVisible()) {
            if (s.status == PlayJob.Status.READY) notifications.notify(DONE, done("FINAL FANTASY VI is ready",
                    "Tap to start the game.", true));
            else if (s.status == PlayJob.Status.FAILED) notifications.notify(DONE, done(s.error, s.reason, false));
        }
        stopSelf();
    }

    /** Turns the screen on for a few seconds (then the usual timeout): the launcher, if it was in
     *  front, comes back and says the game is ready. A lock screen stays locked. */
    @SuppressWarnings("deprecation")       // the alternative, setTurnScreenOn, needs an activity starting
    private void wakeScreen() {
        PowerManager power = getSystemService(PowerManager.class);
        if (power.isInteractive()) return;
        PowerManager.WakeLock screen = power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE, "FF6Recomp:GameReady");
        screen.acquire(5000);
    }

    private PendingIntent openLauncher(boolean start) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_START_READY, start);
        return PendingIntent.getActivity(this, start ? 1 : 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification progress(PlayJob.State s) {
        PendingIntent stop = PendingIntent.getService(this, 2, new Intent(this, BuildService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        long left = s.left();
        String text = s.label + (s.percent >= 0 ? " · " + s.percent + "%" : "");
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(s.canceling ? "Stopping…" : s.stage == PlayJob.BUILD ? "Building FINAL FANTASY VI"
                        : "Getting your mods ready")
                .setContentText(text)
                .setProgress(100, Math.max(0, s.percent), s.percent < 0)
                .setContentIntent(openLauncher(false))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS);
        if (android.os.Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (left >= 0) b.setSubText(PlayProgressView.timeLeft(left));
        if (!s.canceling) b.addAction(new Notification.Action.Builder(null, "Stop", stop).build());
        return b.build();
    }

    private Notification done(String title, String text, boolean start) {
        return new Notification.Builder(this, DONE_CHANNEL)
                .setSmallIcon(start ? android.R.drawable.ic_media_play : android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(openLauncher(start))
                .setAutoCancel(true)
                .build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        if (listening) PlayJob.get().unlisten(this);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
