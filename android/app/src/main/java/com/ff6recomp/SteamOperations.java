package com.ff6recomp;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.File;
import java.io.InterruptedIOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/** Serializes interactive Steam jobs and owns the launcher-only authenticated connection. */
final class SteamOperations implements AutoCloseable {
    interface Operation {
        String run(SteamSession session, ModsPrep.Progress progress) throws Exception;
    }

    private final MainActivity activity;
    private volatile SteamSession session;
    private volatile boolean closed;
    private Thread worker;
    private AlertDialog dialog;
    private final SteamAchievementSync achievements = new SteamAchievementSync();

    SteamOperations(MainActivity activity) { this.activity = activity; }

    boolean busy() { return worker != null; }

    boolean signedIn() {
        SteamSession current = session;
        return current != null && current.active();
    }

    File achievementFolder() { return achievements.folder(); }

    void run(String title, Operation operation, BiConsumer<String, Boolean> completed) {
        if (busy() || closed) return;
        achievements.pause(true);
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(activity.dp(20), 0, activity.dp(20), activity.dp(12));
        TextView status = Ff6Menu.text(activity, Lang.t("Connecting to Steam…"), 16, Ff6Menu.TEXT, false);
        status.setGravity(Gravity.CENTER);
        panel.addView(status);
        SecureQr qr = new SecureQr(activity);
        panel.addView(qr, new LinearLayout.LayoutParams(activity.dp(172), activity.dp(172)));
        dialog = Ff6Menu.dialog(activity).setTitle(title).setView(panel)
                .setNegativeButton(Lang.t("Cancel"), null).setCancelable(false).create();
        dialog.show();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.getWindow().setBackgroundDrawable(Ff6Menu.window(activity, false, true));
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(view -> {
            view.setEnabled(false);
            status.setText(Lang.t("Stopping…"));
            qr.hide();
            if (worker != null) worker.interrupt();
        });
        AlertDialog operationDialog = dialog;
        AtomicBoolean showingChallenge = new AtomicBoolean(true);
        worker = new Thread(() -> {
            String message;
            boolean success;
            try {
                SteamSession current = session;
                if (current == null || !current.active()) {
                    if (current != null) current.close();
                    current = SteamSession.signIn(challenge -> {
                        Bitmap code = renderQr(challenge);
                        activity.runOnUiThread(() -> {
                            if (!showingChallenge.get() || dialog != operationDialog
                                    || !operationDialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled()) return;
                            operationDialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                            status.setText(Lang.t("On your phone, open Steam Guard and scan this QR code."));
                            qr.show(code);
                        });
                    }, () -> activity.runOnUiThread(activity::refreshSteamAccount));
                    session = current;
                    if (closed || Thread.currentThread().isInterrupted()) {
                        current.close();
                        throw new InterruptedException();
                    }
                    prepareAchievements(current);
                }
                showingChallenge.set(false);
                ModsPrep.Progress progress = new ModsPrep.Progress() {
                    private long lastProgress;

                    @Override public void step(String progressMessage) {
                        activity.runOnUiThread(() -> {
                            if (dialog != operationDialog || !operationDialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled()) return;
                            qr.hide();
                            operationDialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
                            status.setText(progressMessage);
                        });
                    }

                    @Override public void transfer(String name, long done, long total) {
                        long now = System.nanoTime();
                        if (now - lastProgress < 150_000_000L) return;
                        lastProgress = now;
                        ModsPrep.Progress.super.transfer(name, done, total);
                    }
                };
                progress.step(Lang.t("Signed in to Steam…"));
                message = operation.run(current, progress);
                success = true;
            } catch (InterruptedException | InterruptedIOException | CancellationException stopped) {
                message = Lang.t("Steam operation canceled. Verified game files and partial downloads are kept.");
                success = false;
            } catch (TimeoutException timedOut) {
                message = Lang.t("Steam did not respond in time. Try again.");
                success = false;
            } catch (SteamSession.Failure known) {
                message = known.getMessage();
                success = false;
            } catch (Exception | LinkageError failed) {
                message = Lang.t("Steam could not complete this operation. Check your connection and try again.");
                success = false;
            }
            String result = message;
            boolean ok = success;
            activity.runOnUiThread(() -> {
                worker = null;
                if (closed || dialog != operationDialog) return;
                qr.hide();
                operationDialog.dismiss();
                dialog = null;
                achievements.pause(false);
                activity.refreshSteamAccount();
                completed.accept(result, ok);
            });
        }, "Steam operation");
        worker.start();
    }

    private void prepareAchievements(SteamSession active) {
        File folder;
        try {
            folder = SteamAchievements.prepare(activity, active);
        } catch (Exception unavailable) {
            // Download and Cloud Saves can still use the session.
            folder = null;
        }
        File accountFolder = folder;
        activity.runOnUiThread(() -> {
            if (closed || session != active) return;
            if (accountFolder == null) achievements.stop();
            else achievements.start(active, accountFolder);
        });
    }

    private static Bitmap renderQr(String challenge) {
        try {
            var code = new QRCodeWriter().encode(challenge, BarcodeFormat.QR_CODE, 512, 512);
            int[] pixels = new int[512 * 512];
            for (int y = 0; y < 512; y++) for (int x = 0; x < 512; x++) {
                pixels[y * 512 + x] = code.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
            }
            return Bitmap.createBitmap(pixels, 512, 512, Bitmap.Config.ARGB_8888);
        } catch (com.google.zxing.WriterException badQr) {
            throw new IllegalStateException("Steam QR code could not be rendered");
        }
    }

    /** The challenge is drawn on its own protected surface, outside the dialog's view snapshot. */
    private static final class SecureQr extends SurfaceView implements SurfaceHolder.Callback {
        private Bitmap code;

        SecureQr(MainActivity activity) {
            super(activity);
            setSecure(true);
            setZOrderOnTop(true);
            setContentDescription(Lang.t("Steam sign-in QR code"));
            setVisibility(View.GONE);
            getHolder().addCallback(this);
        }

        void show(Bitmap bitmap) {
            code = bitmap;
            setVisibility(View.VISIBLE);
            drawCode(getHolder());
        }

        void hide() {
            code = null;
            setVisibility(View.GONE);
        }

        private void drawCode(SurfaceHolder holder) {
            if (code == null || !holder.getSurface().isValid()) return;
            Canvas canvas = holder.lockCanvas();
            if (canvas == null) return;
            try {
                canvas.drawBitmap(code, null, new Rect(0, 0, canvas.getWidth(), canvas.getHeight()), null);
            } finally {
                holder.unlockCanvasAndPost(canvas);
            }
        }

        @Override public void surfaceCreated(SurfaceHolder holder) { drawCode(holder); }
        @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { drawCode(holder); }
        @Override public void surfaceDestroyed(SurfaceHolder holder) { }
    }

    void signOut() {
        SteamSession previous = session;
        session = null;
        achievements.stop();
        if (previous != null) previous.close();
    }

    @Override public void close() {
        closed = true;
        if (worker != null) worker.interrupt();
        if (dialog != null) dialog.dismiss();
        dialog = null;
        signOut();
    }
}
