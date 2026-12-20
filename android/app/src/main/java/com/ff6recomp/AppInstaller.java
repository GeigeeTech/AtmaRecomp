package com.ff6recomp;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.SystemClock;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/**
 * Updates the app in place: a release's APK is downloaded straight into an Android install session
 * (no copy on the device to clean up), checked against GitHub's size and SHA-256, and committed.
 * Android then answers {@link #action(Context)} with STATUS_PENDING_USER_ACTION and its own
 * install prompt, which MainActivity shows; the update keeps the app's data like any in-place install.
 */
final class AppInstaller {
    interface Progress {
        void bytes(long done, long total);
    }

    /** The download was stopped by the player (or the launcher closed). */
    static final class Canceled extends IOException {
    }

    /** The file that arrived is not the release's (cut short, or a different checksum). */
    static final class Mismatch extends IOException {
    }

    /** The broadcast that carries the install session's status back to the launcher, and the
     *  permission its sender needs: it names the screen to open, so only this app may send it. */
    static String action(Context c) {
        return c.getPackageName() + ".UPDATE_STATUS";
    }

    static void downloadAndInstall(Context c, AppUpdate update, Progress progress, BooleanSupplier canceled)
            throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        // A download cut off earlier (the launcher was closed) leaves its session behind.
        for (PackageInstaller.SessionInfo old : installer.getMySessions()) {
            try {
                installer.abandonSession(old.getSessionId());
            } catch (SecurityException | IllegalArgumentException gone) {
                // already finished
            }
        }

        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        // An APK of another application ID fails instead of installing as a second app.
        params.setAppPackageName(c.getPackageName());
        if (update.apkSize() > 0) params.setSize(update.apkSize());
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = installer.createSession(params);
        boolean committed = false;
        HttpURLConnection connection = null;
        try (PackageInstaller.Session session = installer.openSession(id)) {
            connection = (HttpURLConnection) new URL(update.apkUrl()).openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setRequestProperty("User-Agent", "AtmaRecomp/" + BuildInfo.versionName(c));
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) throw new IOException("GitHub returned HTTP " + status);
            long total = update.apkSize() > 0 ? update.apkSize() : connection.getContentLengthLong();
            MessageDigest sha = sha256();
            long done = 0, shown = 0;
            try (InputStream in = connection.getInputStream();
                 OutputStream out = session.openWrite("base.apk", 0, total > 0 ? total : -1)) {
                byte[] buffer = new byte[1 << 16];
                for (int n; (n = in.read(buffer)) != -1; ) {
                    if (canceled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new Canceled();
                    if (total > 0 && done + n > total) throw new Mismatch();
                    out.write(buffer, 0, n);
                    sha.update(buffer, 0, n);
                    done += n;
                    long now = SystemClock.uptimeMillis();
                    if (now - shown >= 150) {
                        shown = now;
                        progress.bytes(done, total);
                    }
                }
                session.fsync(out);
            } catch (InterruptedIOException stopped) {
                if (canceled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new Canceled();
                throw stopped;
            }
            progress.bytes(done, total);
            if (total > 0 && done != total) throw new Mismatch();
            if (update.sha256() == null || !update.sha256().equals(hex(sha.digest()))) throw new Mismatch();
            if (canceled.getAsBoolean()) throw new Canceled();

            Intent result = new Intent(action(c)).setPackage(c.getPackageName());
            // Mutable: the installer adds the status (and its prompt) to this intent.
            PendingIntent reply = PendingIntent.getBroadcast(c, id, result,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(reply.getIntentSender());
            committed = true;
        } finally {
            if (connection != null) connection.disconnect();
            if (!committed) {
                try {
                    installer.abandonSession(id);
                } catch (SecurityException | IllegalArgumentException gone) {
                    // already gone
                }
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) s.append(String.format(Locale.ROOT, "%02x", b));
        return s.toString();
    }
}
