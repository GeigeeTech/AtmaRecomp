package com.ff6recomp;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Build;
import android.system.Os;
import android.system.OsConstants;
import android.view.Display;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * What a bug report needs to say about the app and the device. The logs don't record it, and
 * players often can't tell (which chip, which GPU). Two uses:
 * - the header at the top of each log saved for a report (MainActivity.saveLog);
 * - the link to GitHub's "Report a problem" form with its Device and AtmaRecomp version fields
 *   filled in (.github/ISSUE_TEMPLATE/bug_report.yml, fields "device" and "version").
 * The GPU's name takes an EGL context to read: call these off the UI thread.
 */
final class BugReport {
    private static final String FORM = "bug_report.yml";
    private static final String RULE = "------------------------------------------------------------------------";
    /** The GPU, read once: its name ("Adreno (TM) 740") and OpenGL ES version; "" when unknown. */
    private static String renderer, glVersion;

    private BugReport() {}

    /** GitHub's form, with the device and the version filled in. */
    static Uri formLink(Context c) {
        return Uri.parse("https://github.com/" + AppUpdate.REPO + "/issues/new").buildUpon()
                .appendQueryParameter("template", FORM)
                .appendQueryParameter("device", device())
                .appendQueryParameter("version", BuildInfo.versionName(c))
                .build();
    }

    /** For the form's Device field: "AYN Thor Pro, Android 13, QTI SM8550, Adreno (TM) 740". */
    static String device() {
        readGpu();
        StringBuilder s = new StringBuilder(model()).append(", Android ").append(Build.VERSION.RELEASE)
                .append(", ").append(chip());
        if (!renderer.isEmpty()) s.append(", ").append(renderer);
        return s.toString();
    }

    /** The lines above a saved log: what it is, when it was written, the app and the device. */
    static String header(Context c, String title, File log) {
        readGpu();
        SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        StringBuilder s = new StringBuilder();
        s.append(c.getString(R.string.app_name)).append(' ').append(title.toLowerCase(Locale.US))
                .append(", saved ").append(time.format(new Date()));
        if (log.isFile()) s.append(" (last written ").append(time.format(new Date(log.lastModified()))).append(')');
        s.append('\n');
        line(s, "App", c.getString(R.string.app_name) + " " + BuildInfo.versionName(c) + " (" + versionCode(c) + "), "
                + c.getPackageName());
        line(s, "Device", model() + " (" + Build.MANUFACTURER + " " + Build.DEVICE + "), firmware " + Build.DISPLAY);
        line(s, "Android", Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + "), security patch "
                + Build.VERSION.SECURITY_PATCH);
        line(s, "Chip", chip() + ", " + Runtime.getRuntime().availableProcessors() + " CPU cores, "
                + pageSize() + ", " + Build.SUPPORTED_ABIS[0]);
        line(s, "GPU", renderer.isEmpty() ? "unknown" : renderer + ", " + glVersion);
        line(s, "Memory", memory(c));
        line(s, "Screens", screens(c));
        return s.append(RULE).append("\n\n").toString();
    }

    private static void line(StringBuilder s, String name, String value) {
        s.append(name).append(':');
        for (int i = name.length(); i < 9; i++) s.append(' ');
        s.append(value).append('\n');
    }

    /** "AYN Thor Pro", "Google Pixel 5": the maker once, even where the model repeats it. */
    static String model() {
        String maker = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        if (maker.isEmpty() || model.toLowerCase(Locale.ROOT).startsWith(maker.toLowerCase(Locale.ROOT))) return model;
        if (maker.equals(maker.toLowerCase(Locale.ROOT))) maker = maker.substring(0, 1).toUpperCase(Locale.ROOT) + maker.substring(1);
        return maker + " " + model;
    }

    /** "QTI SM8550", "Mediatek MT6789"; before Android 12, the hardware name. */
    static String chip() {
        if (Build.VERSION.SDK_INT >= 31 && known(Build.SOC_MODEL)) {
            return (known(Build.SOC_MANUFACTURER) ? Build.SOC_MANUFACTURER + " " : "") + Build.SOC_MODEL;
        }
        return Build.HARDWARE;
    }

    private static boolean known(String s) {
        return s != null && !s.isEmpty() && !Build.UNKNOWN.equals(s);
    }

    private static long versionCode(Context c) {
        try {
            PackageInfo p = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return p.getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    private static String pageSize() {
        try {
            return Os.sysconf(OsConstants._SC_PAGESIZE) / 1024 + " KB pages";
        } catch (RuntimeException e) {
            return "page size unknown";
        }
    }

    private static String memory(Context c) {
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(m);
        return String.format(Locale.US, "%.1f GB, %.1f GB free", m.totalMem / 1073741824.0, m.availMem / 1073741824.0);
    }

    /** Each display's size and refresh rate: "1920x1080 60 Hz; 1080x1240 60 Hz". */
    private static String screens(Context c) {
        List<String> all = new ArrayList<>();
        for (Display d : c.getSystemService(DisplayManager.class).getDisplays()) {
            Display.Mode m = d.getMode();
            all.add(m.getPhysicalWidth() + "x" + m.getPhysicalHeight() + " " + Math.round(m.getRefreshRate()) + " Hz");
        }
        return all.isEmpty() ? "unknown" : String.join("; ", all);
    }

    /** The GPU's name and version from a 1x1 off-screen OpenGL ES context, made and dropped here. */
    private static synchronized void readGpu() {
        if (renderer != null) return;
        renderer = "";
        glVersion = "";
        EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (display == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display, version, 0, version, 1)) return;
        EGLContext context = EGL14.EGL_NO_CONTEXT;
        EGLSurface surface = EGL14.EGL_NO_SURFACE;
        try {
            EGLConfig[] configs = new EGLConfig[1];
            int[] found = new int[1];
            int[] wanted = {EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE};
            if (!EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, found, 0) || found[0] < 1) return;
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                    new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            surface = EGL14.eglCreatePbufferSurface(display, configs[0],
                    new int[] {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
            if (context == EGL14.EGL_NO_CONTEXT || surface == EGL14.EGL_NO_SURFACE
                    || !EGL14.eglMakeCurrent(display, surface, surface, context)) return;
            String name = GLES20.glGetString(GLES20.GL_RENDERER), gl = GLES20.glGetString(GLES20.GL_VERSION);
            renderer = name == null ? "" : name.trim();
            glVersion = gl == null ? "" : gl.trim();
        } catch (RuntimeException e) {
            // the report goes without the GPU's name
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface);
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
            // no eglTerminate: the display is the whole process's, and the launcher's own drawing uses it
        }
    }
}
