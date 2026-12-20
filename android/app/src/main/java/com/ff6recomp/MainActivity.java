package com.ff6recomp;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONException;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The launcher, in FF6's menu look made modern: one of the game's own menu wallpapers behind
 * (LauncherBackdrop), Play as the gold command at the top left saying what it will do, the other
 * commands under it (Mods Options, Downloaded Mods, Save States, Settings, Game Files), and on
 * the right the party of the newest save or the page a command opened. Before the short setup
 * (game folder, preset, customize) Play leads into it.
 *
 * Play's work (the mods, the build on this device, the start) is a PlayJob in BuildService: it
 * carries on with the screen off or this screen closed, and its stages show on the right
 * whenever it runs, failed, or has a game ready.
 */
public final class MainActivity extends Activity implements PlayJob.Listener {
    private static final int REQ_GAME_TREE = 1, REQ_MODS_AND_PLAY = 2, REQ_SETUP_MODS = 4, REQ_NOTIFY = 5, REQ_STORAGE_TREE = 6;
    /** pendingAccess: All files access was asked for Settings → Storage's chosen folder. */
    private static final String STORAGE_ACCESS = "storage";
    private static final int HOME = -1, GAME = 0, PRESET = 1, READY = 2;
    private static final int PAGE_PARTY = 0, PAGE_STATES = 1, PAGE_SETTINGS = 2, PAGE_FILES = 3,
            PAGE_CONTROLS = 4;              // Settings' Controller buttons
    static final String SETUP_COMPLETE = "setup_complete", SETUP_STEP = "setup_step";
    /** Set once the welcome page is behind the player, or at the first look for anyone who used
     *  the app before it existed (an update): the welcome is for a fresh install only. */
    static final String WELCOMED = "welcomed";
    /** Developer: show the welcome page anyway (`am start ... --ez welcome true`); nothing is reset. */
    private static final String EXTRA_WELCOME = "welcome";
    /** The rangeMarker (DeviceBuild) the player has already been told about, by its time. */
    private static final String RANGE_TAKEN_SEEN = "range_taken_seen";
    /** Free storage setup asks for: the first build (DeviceBuild.FIRST_BUILD_BYTES) and room for mods. */
    private static final long SETUP_BYTES = DeviceBuild.FIRST_BUILD_BYTES + (512L << 20);
    static final String TOUCH_CONTROLS = "touch_controls", WALLPAPER = "wallpaper";
    private static final String CHECK_FOR_UPDATES = "check_for_updates";
    /** From the "Game ready" notification: start the game that is ready. */
    static final String EXTRA_START_READY = "start_ready";
    /** The older plain colors, still used by the screens that map them (ModsActivity, PresetPicker). */
    static final int BG = 0xFF101418, CARD = 0xFF1B2128, ACCENT = 0xFFE0B050, TEXT = 0xFFE8E8E8, DIM = 0xFF9AA4AE;
    private static final int HERO_TEXT = 0xFF141A3C, HERO_LINE = 0xFF3B2A06, HERO_OFF = 0xFFC8CDE4, HERO_OFF_LINE = 0xFF9EA5C4;
    /** A ready game starts by itself when the launcher comes back within this time. */
    private static final long READY_AUTOSTART_MS = 10 * 60_000;
    /** On return to the launcher, the game folder is checked again when the last check is older. */
    private static final long RECHECK_GAME_MS = 60_000;
    private static final int DONE_NOTIFICATION = 2;

    /** The backdrop's wallpaper, kept across launcher screens; the random one is chosen once a run. */
    private static Bitmap wallpaperBitmap;
    private static String wallpaperKey;
    private static int randomWallpaper = -1;
    /** The latest wallpaper asked for: a slower read for an earlier choice must not replace it. */
    private int wallpaperRequest;

    /** Reads (pages, checks, pictures) and writes (imports, repairs, loading saves) on their own threads. */
    private final ExecutorService io = Executors.newSingleThreadExecutor(), work = Executors.newSingleThreadExecutor();
    private final ExecutorService updateIo = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SteamOperations steam = new SteamOperations(this);
    private SharedPreferences prefs;
    private LauncherBackdrop backdrop;
    private boolean updateCheckStarted;
    private AppUpdate availableUpdate;
    /** Update now: from the download until Android answers (or its prompt closes). */
    private boolean updating, updatePrompted;
    /** Settings → Storage is moving the files; moveCanceled asks it to stop. */
    private boolean moving;
    private volatile boolean moveCanceled;
    private volatile boolean updateCanceled;
    private AppUpdate installing;
    private InstallProgressView updateProgress;
    /** Android's answer to an update's install session (AppInstaller): its prompt, or how it ended. */
    private final BroadcastReceiver updateStatus = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            updateAnswer(i);
        }
    };

    // the main menu
    private Ff6Menu.Row hero, modsRow, downloadedRow, statesRow, settingsRow, filesRow;
    /** Settings' rows (refreshed together: one value can change another's), and its Controller buttons row. */
    private final List<SettingRow> settingRows = new ArrayList<>();
    private Ff6Menu.Row controllerRow;
    private LinearLayout hintBar;
    private LinearLayout heroCard;
    private Boolean heroLit;
    private TextView heroLine, banner, notifyValue, steamSessionValue;
    private final List<Ff6Menu.Row> rows = new ArrayList<>();
    private FrameLayout pageHost;
    private boolean tallHome;
    private SettingRow launcherOrientationRow, cheatsRow;
    private boolean cheatsEnabled;
    private PlayProgressView progress;
    private Ff6Menu.PartyPanel partyPanel;

    // the welcome page (a fresh install's first screen)
    private boolean welcome;
    private Ff6Menu.Row welcomeBegin;

    // the setup
    private TextView gameStatus, modsStatus, setupStatus, accessNote;
    private Button setupPlay, nextButton, pickGame, backButton;
    private View setupScroll, setupFooter, setupHeading;
    private PlayProgressView setupProgress;

    private PlayJob.State job = new PlayJob.State();
    private int setupStep, page = PAGE_PARTY, gameChecks;
    private boolean checkingGame, loadingSave, repairing, resumed, invalidGame, statusError, startReadyAsked;
    private Runnable afterCheck;        // afterGameCheck: the press to run when the check ends
    private String gameMessage = Lang.t("Checking the game folder…"), statusMessage = "", setupMessage = "";
    private String highlightedPreset;
    /** The mod choices before setup's "Customize mods" started from the original game: put back
     *  if the player backs out of it. */
    private ArrayList<String> beforeCustomize;
    /** The verified game folder as a file path the native game can open, or null. */
    private String gamePath;
    /** What to carry on with once "All files access" is allowed: "play", "slot:N" or "file:PATH". */
    private String pendingAccess, pendingAutoload;
    /** The save to pick at the title after the Mods screen downloaded what Play needs. */
    private String autoloadNext;
    private long lastClick, lastGameCheck;
    /** Whether the game folder was readable at the last look (names and portraits need it). */
    private boolean hadAccess;
    private AlertDialog dialog;
    /** A build's question (Fast or Screen off), and Screen off's black cover. */
    private AlertDialog buildDialog;
    private android.app.Dialog darkScreen;
    private CompanionArt art;
    private CompanionData names;
    private SaveStates.Save latest;
    private boolean latestRead;
    /** The Play command's line: the newest save and the mod setup. */
    private String summary = "";
    private Configuration shownConfig;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        dropOutsideRequests(getIntent());
        prefs = getSharedPreferences("ff6recomp", MODE_PRIVATE);
        Lang.fromSettings(this);
        // Before Android 13 a receiver can't be closed to other apps; the permission does it there.
        String answer = AppInstaller.action(this);
        IntentFilter answers = new IntentFilter(answer);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(updateStatus, answers, answer, null, RECEIVER_NOT_EXPORTED);
        else registerReceiver(updateStatus, answers, answer, null);
        setupStep = Math.min(prefs.getInt(SETUP_STEP, HOME), READY);
        // before anything below writes a setting: firstRun() reads an empty store as a fresh install
        welcome = state != null ? state.getBoolean("welcome", false)
                : getIntent().getBooleanExtra(EXTRA_WELCOME, false) || firstRun();
        getIntent().removeExtra(EXTRA_WELCOME);
        if (state != null) {
            highlightedPreset = state.getString("highlighted_preset");
            page = state.getInt("page", PAGE_PARTY);
            pendingAccess = state.getString("pending_access");
            pendingAutoload = state.getString("pending_autoload");
            autoloadNext = state.getString("autoload_next");
            beforeCustomize = state.getStringArrayList("before_customize");
        }
        startReadyAsked = getIntent().getBooleanExtra(EXTRA_START_READY, false);
        getIntent().removeExtra(EXTRA_START_READY);
        shownConfig = new Configuration(getResources().getConfiguration());
        job = PlayJob.get().state();
        render();
        if (!job.running() && prefs.getBoolean(PlayJob.RUNNING_PREF, false)) {
            prefs.edit().remove(PlayJob.RUNNING_PREF).apply();
            report(Lang.t("Preparing stopped before it finished because Android closed the app. Press Play to carry on: "
                    + "finished work is reused."), true);
        }
        refreshGame(false);
    }

    private boolean setupDone() {
        return prefs.getBoolean(SETUP_COMPLETE, GameActivity.logFile(this).isFile());
    }

    /**
     * A fresh install: no setting saved, nothing set up, chosen, downloaded, built or played. Any
     * trace of earlier use (an update keeps the app's data) marks the player as welcomed, once,
     * so they never see the welcome page, even if they clear their mods or builds later.
     */
    private boolean firstRun() {
        if (prefs.getBoolean(WELCOMED, false)) return false;
        File own = getExternalFilesDir(null);
        File[] mods = new File(Storage.modsHome(this), "Mods").listFiles();
        boolean used = !prefs.getAll().isEmpty()
                || !getSharedPreferences("ff6companion", MODE_PRIVATE).getAll().isEmpty()
                || DeviceBuild.workDir(this).exists() || DeviceBuild.logFile(this).exists()
                || mods != null && mods.length > 0
                || own != null && (new File(own, "logs/game.log").exists() || new File(own, "states").exists()
                        || new File(own, "game/FF6.exe").exists() || Storage.place(this) != Storage.DEFAULT);
        if (used) prefs.edit().putBoolean(WELCOMED, true).apply();
        return !used;
    }

    /** Busy with something Play or the pages must wait for. */
    private boolean busy() {
        return job.running() || loadingSave || repairing || steam.busy() || updating || moving;
    }

    /** A press made while the game folder is checked (about a second on return to the launcher)
     *  runs when the check ends, instead of doing nothing. True when it was put off. */
    private boolean afterGameCheck(Runnable action) {
        if (!checkingGame) return false;
        afterCheck = action;
        report(Lang.t("Checking the game folder…"), false);
        return true;
    }

    /** True for a second press too soon after the last (a double tap or a bouncing button). */
    private boolean debounce() {
        long now = SystemClock.uptimeMillis();
        if (now - lastClick < 400) return true;
        lastClick = now;
        return false;
    }

    private void render() {
        int rotation = GameSettings.launcherOrientation(prefs);
        if (getRequestedOrientation() != rotation) setRequestedOrientation(rotation);
        Configuration config = getResources().getConfiguration();
        tallHome = config.screenHeightDp > config.screenWidthDp;
        if (dialog != null) dialog.dismiss();
        gameStatus = modsStatus = setupStatus = accessNote = heroLine = banner = notifyValue = null;
        setupPlay = nextButton = pickGame = backButton = null;
        setupScroll = setupFooter = setupHeading = null;
        setupProgress = progress = null;
        hero = modsRow = downloadedRow = statesRow = settingsRow = filesRow = welcomeBegin = controllerRow = null;
        hintBar = null;
        settingRows.clear();
        heroCard = null;
        heroLit = null;
        partyPanel = null;
        pageHost = null;
        launcherOrientationRow = cheatsRow = null;
        rows.clear();
        if (welcome) renderWelcome();
        else if (setupStep == HOME) renderHome();
        else renderSetup();
        updateState();
        focusHome();
    }

    /** The screen's base: the backdrop, with the wallpaper as soon as it is known. */
    private FrameLayout frame() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Ff6Menu.BACKDROP);
        backdrop = new LauncherBackdrop(this);
        frame.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        applyWallpaper();
        return frame;
    }

    // ---- the welcome page (a fresh install's first screen) ------------------------------------

    /**
     * What this is, what it needs (the player's own Steam copy, free storage, one long first
     * build) and one way in: Begin, into the setup's three steps. Look around first opens the main
     * menu instead (Play then leads into the setup). Seen once: either way marks the player welcomed.
     */
    private void renderWelcome() {
        FrameLayout frame = frame();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(tallHome ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        root.setPadding(dp(tallHome ? 14 : 28), dp(16), dp(tallHome ? 14 : 24), dp(16));
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        // left: the greeting and the way in, centered when the screen has room
        LinearLayout left = column();
        left.setGravity(Gravity.CENTER_VERTICAL);
        left.setPadding(0, 0, dp(4), 0);
        root.addView(scroller(left), tallHome ? new LinearLayout.LayoutParams(-1, 0, 0.52f)
                : new LinearLayout.LayoutParams(0, -1, 0.46f));
        TextView hello = Ff6Menu.text(this, Lang.t("WELCOME TO"), 13, Ff6Menu.LABEL, true);
        hello.setLetterSpacing(0.3f);
        hello.setPadding(dp(4), 0, 0, 0);
        left.addView(hello);
        TextView brand = Ff6Menu.title(this, getString(R.string.app_name), 32);
        brand.setLetterSpacing(0.12f);
        brand.setMaxLines(1);
        brand.setAutoSizeTextTypeUniformWithConfiguration(16, 32, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        brand.setPadding(dp(4), 0, 0, 0);
        left.addView(brand, new LinearLayout.LayoutParams(-1, dp(48)));
        TextView tag = Ff6Menu.text(this, Lang.t("Final Fantasy VI for Android"), 15, Ff6Menu.LABEL, false);
        tag.setLetterSpacing(0.08f);
        tag.setPadding(dp(4), 0, 0, 0);
        left.addView(tag);
        left.addView(hairline(), hairlineParams());
        TextView pitch = Ff6Menu.text(this, Lang.t("Your own copy of the 2015 Steam release, rebuilt to run natively on this "
                + "device. Play it as it shipped, or with the Atma Weapon mods."), 16, Ff6Menu.TEXT, false);
        pitch.setLineSpacing(0, 1.12f);
        pitch.setPadding(dp(4), 0, 0, 0);
        left.addView(pitch);

        Ff6Menu.Row begin = goldRow(Lang.t("Begin"), Lang.t("Three short steps, then the first build"));
        begin.setOnClickListener(v -> {
            if (!debounce()) leaveWelcome(true);
        });
        begin.setChosen(true);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = dp(16);
        left.addView(begin, bp);
        welcomeBegin = begin;
        Ff6Menu.Row later = new Ff6Menu.Row(this, Lang.t("Look around first"), 17, Ff6Menu.TEXT);
        later.setOnClickListener(v -> {
            if (!debounce()) leaveWelcome(false);
        });
        later.onFocused = () -> begin.setChosen(false);
        begin.onFocused = () -> begin.setChosen(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(4);
        left.addView(later, lp);

        // right: what it takes, before the player commits to it
        LinearLayout right = column();
        right.setBackground(Ff6Menu.window(this));
        right.setPadding(dp(22), dp(14), dp(22), dp(12));
        LinearLayout.LayoutParams rp = tallHome ? new LinearLayout.LayoutParams(-1, 0, 0.48f)
                : new LinearLayout.LayoutParams(0, -1, 0.54f);
        if (tallHome) rp.topMargin = dp(8);
        else rp.leftMargin = dp(20);
        root.addView(right, rp);
        LinearLayout list = column();
        right.addView(scroller(list), new LinearLayout.LayoutParams(-1, 0, 1));
        header(list, Lang.t("What you need"), null);
        checkItem(list, "1", Ff6Menu.GOLD, Lang.t("Your copy of the game"),
                Lang.t("The FINAL FANTASY VI folder from Steam on your PC: the 2015 release, not the Pixel Remaster."));
        long free = freeSpace();
        TextView space = checkItem(list, "2", Ff6Menu.GOLD, Lang.f("About %s of free space", gigabytes(SETUP_BYTES)),
                free >= SETUP_BYTES ? "✓  " + Lang.f("%s free on this device.", Formatter.formatShortFileSize(this, free))
                        : Lang.f("Only %s free on this device: free up some space before the first build.",
                        Formatter.formatShortFileSize(this, free)));
        space.setTextColor(free >= SETUP_BYTES ? Ff6Menu.HP : Ff6Menu.ERROR);
        checkItem(list, "3", Ff6Menu.GOLD, Lang.t("First launch builds the game"),
                Lang.t("Build time depends on the device. Later launches reuse the build."));
        Button help = button(Lang.t("How do I copy the game?"));
        help.setOnClickListener(v -> {
            if (!debounce()) copyHelp();
        });
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
        hp.topMargin = dp(8);
        list.addView(help, hp);
        list.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));    // the note sits at the bottom
        TextView fine = Ff6Menu.text(this, Lang.t("AtmaRecomp builds the game from your own copy."),
                12, Ff6Menu.DISABLED, false);
        fine.setPadding(0, dp(10), 0, 0);
        list.addView(fine);

        reveal(left, 0);
        reveal(list, 160);
        right.setAlpha(0f);
        right.animate().alpha(1f).setStartDelay(80).setDuration(420).start();
        setContentView(frame);
    }

    /** Off the welcome page: into the setup, or to the main menu. Either way, it is not shown again. */
    private void leaveWelcome(boolean setup) {
        if (busy()) return;
        prefs.edit().putBoolean(WELCOMED, true).apply();
        welcome = false;
        if (setup) goTo(GAME);
        else render();
    }

    /** How the game folder gets from the PC to this device, step by step. */
    private void copyHelp() {
        showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Copying the game to this device"))
                .setMessage(Lang.t("AtmaRecomp builds the game from the files of your own Steam copy of FINAL FANTASY VI "
                        + "(the 2015 release).\n\n"
                        + "1.  In Steam on your PC, right-click FINAL FANTASY VI, then choose Manage › Browse local "
                        + "files.\n\n"
                        + "2.  Connect this device to the PC with a USB cable and allow File transfer on the device.\n\n"
                        + "3.  Copy that whole folder (the one with FF6.exe in it) to this device's internal storage, "
                        + "for example into a folder named Games.\n\n"
                        + "Then choose that folder in setup. A folder on an SD card does not work yet."))
                .setPositiveButton(Lang.t("Got it"), null));
    }

    /** A checklist line: a small badge (a number or a mark), a serif title, and a line under it
     *  (returned, to update). Without a title the line is the item, in white. */
    private TextView checkItem(LinearLayout parent, String badge, int color, String title, String detail) {
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(6), 0, dp(6));
        TextView mark = Ff6Menu.text(this, badge, 13, color, true);
        mark.setShadowLayer(0, 0, 0, 0);
        mark.setGravity(Gravity.CENTER);
        mark.setIncludeFontPadding(false);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(0x28000000 | color & 0xFFFFFF);
        ring.setStroke(Math.max(1, Math.round(1.5f * getResources().getDisplayMetrics().density)), color);
        mark.setBackground(ring);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(24), dp(24));
        mp.topMargin = dp(1);
        row.addView(mark, mp);
        LinearLayout col = column();
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1);
        cp.leftMargin = dp(12);
        row.addView(col, cp);
        if (title != null) {
            TextView t = Ff6Menu.text(this, title, 17, Ff6Menu.TEXT, true);
            t.setTypeface(Ff6Menu.SERIF);
            col.addView(t);
        }
        TextView d = Ff6Menu.text(this, detail, title == null ? 15 : 14, title == null ? Ff6Menu.TEXT : Ff6Menu.LABEL, false);
        d.setLineSpacing(0, 1.08f);
        col.addView(d);
        parent.addView(row);
        return d;
    }

    /** Content that scrolls only when the screen is too small for it, centered otherwise. */
    private ScrollView scroller(View content) {
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.setVerticalScrollBarEnabled(false);
        s.addView(content);
        return s;
    }

    private View hairline() {
        View line = new View(this);
        line.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {0xC0D8BC74, 0x00D8BC74}));
        return line;
    }

    private LinearLayout.LayoutParams hairlineParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(10);
        return lp;
    }

    /** A column's lines come in one after another (instant when the system's animations are off). */
    private void reveal(LinearLayout group, int delay) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View v = group.getChildAt(i);
            v.setAlpha(0f);
            v.setTranslationY(dp(12));
            v.animate().alpha(1f).translationY(0).setStartDelay(delay + i * 60L).setDuration(360).start();
        }
    }

    /** Free storage where the build goes (the app's own; mods share it on nearly every device). */
    private long freeSpace() {
        return getFilesDir().getUsableSpace();
    }

    private static String gigabytes(long bytes) {
        return Math.round(bytes / 1e9) + " GB";            // the same units as Formatter's "23 GB free"
    }

    /** "512.3 MB", or "1.4 GB" from 1 GB up (1024s, as the MB figure always was). Decided on the
     *  rounded MB, so it never reads "1024.0 MB". */
    static String megabytesOrGigabytes(long bytes) {
        double mb = Math.round(bytes / 104857.6) / 10.0;
        return mb >= 1024 ? String.format(Locale.US, "%.1f GB", mb / 1024) : String.format(Locale.US, "%.1f MB", mb);
    }

    // ---- the main menu ------------------------------------------------------------------------

    private void renderHome() {
        FrameLayout frame = frame();
        LinearLayout root = new LinearLayout(this);
        Configuration config = getResources().getConfiguration();
        root.setOrientation(tallHome ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        int edge = dp(tallHome ? 10 : 20);
        root.setPadding(edge, dp(tallHome ? 8 : 14), edge, dp(12));
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout left = column();
        root.addView(left, tallHome ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -1, 0.36f));
        TextView brand = Ff6Menu.title(this, "FINAL FANTASY VI", 17);
        brand.setLetterSpacing(0.16f);
        brand.setSingleLine(true);
        brand.setEllipsize(TextUtils.TruncateAt.END);
        brand.setPadding(dp(8), 0, 0, 0);
        left.addView(brand);
        TextView tag = Ff6Menu.text(this, getString(R.string.app_name), 12, Ff6Menu.LABEL, false);
        tag.setLetterSpacing(0.08f);
        tag.setPadding(dp(8), 0, 0, 0);
        if (!tallHome) left.addView(tag);

        hero = heroRow();
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
        hp.topMargin = dp(tallHome ? 4 : 10);
        left.addView(hero, hp);

        // the commands share the window's height, their names sized to fit any screen
        LinearLayout menu = column();
        menu.setBackground(Ff6Menu.window(this));
        menu.setPadding(dp(4), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams mp = tallHome ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(-1, 0, 1);
        mp.topMargin = dp(tallHome ? 4 : 10);
        left.addView(menu, mp);
        LinearLayout mods = tallHome ? commandStrip(menu) : menu;
        LinearLayout pages = tallHome ? commandStrip(menu) : menu;
        modsRow = row(mods, Lang.t("Mods Options"), () -> openMods(false, false));
        downloadedRow = row(mods, Lang.t("Downloaded Mods"), () -> openMods(false, true));
        statesRow = row(pages, Lang.t("Save States"), () -> showPage(PAGE_STATES, true));
        settingsRow = row(pages, Lang.t("Settings"), () -> showPage(PAGE_SETTINGS, true));
        filesRow = row(pages, Lang.t("Game Files"), () -> showPage(PAGE_FILES, true));

        LinearLayout right = column();
        right.setBackground(Ff6Menu.window(this));
        int inset = dp(tallHome ? 10 : 18);
        right.setPadding(inset, dp(14), inset, dp(12));
        LinearLayout.LayoutParams rp = tallHome ? new LinearLayout.LayoutParams(-1, 0, 1)
                : new LinearLayout.LayoutParams(0, -1, 0.64f);
        if (tallHome) rp.topMargin = dp(8);
        else rp.leftMargin = dp(16);
        root.addView(right, rp);
        pageHost = new FrameLayout(this);
        right.addView(pageHost, new LinearLayout.LayoutParams(-1, 0, 1));
        progress = new PlayProgressView(this, actions);
        right.addView(progress, new LinearLayout.LayoutParams(-1, 0, 1));
        banner = Ff6Menu.text(this, "", 14, Ff6Menu.TEXT, false);
        banner.setMaxLines(4);
        banner.setEllipsize(TextUtils.TruncateAt.END);
        banner.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = dp(8);
        right.addView(banner, bp);
        showBanner();
        if (hasGamepad() && (!tallHome || config.screenWidthDp >= 430))
            right.addView(hints(), new LinearLayout.LayoutParams(-1, -2));

        setContentView(frame);
        showPage(page, false);
    }

    /** A gold card with the cursor beside it (Play, and Begin on the welcome page): its title,
     *  and a line under it saying what it will do. The card is the row's child 1, the line the card's. */
    private Ff6Menu.Row goldRow(String title, String line) {
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, 28, HERO_TEXT);
        r.removeView(r.label);
        r.label.setShadowLayer(0, 0, 0, 0);
        r.label.setSingleLine(true);
        r.label.setEllipsize(TextUtils.TruncateAt.END);
        // a title too wide for the card ("Wird vorbereitet…") shrinks instead of being cut off;
        // the card keeps its height so it doesn't jump between titles
        float full = r.label.getTextSize();
        r.label.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        r.label.setMinHeight(r.label.getMeasuredHeight());
        r.label.setGravity(Gravity.CENTER_VERTICAL);
        r.label.addOnLayoutChangeListener((v, left, top, right, bottom, ol, ot, or, ob) -> {
            if (right - left != or - ol) v.post(() -> fitTitle((TextView) v, full));
        });
        r.label.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable s) { fitTitle(r.label, full); }
        });
        LinearLayout card = column();
        card.setPadding(dp(18), dp(8), dp(14), dp(10));
        card.setBackground(Ff6Menu.hero(this, true));
        card.addView(r.label, new LinearLayout.LayoutParams(-1, -2));
        TextView under = Ff6Menu.text(this, line, 13, HERO_LINE, true);
        under.setShadowLayer(0, 0, 0, 0);
        under.setMaxLines(2);
        under.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(under);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1);
        cp.leftMargin = dp(4);
        r.addView(card, cp);
        r.setPadding(0, dp(2), dp(4), dp(2));
        return r;
    }

    /** The gold card's title at its full size, or smaller (down to 60%) if that won't fit its width. */
    private static void fitTitle(TextView t, float full) {
        int room = t.getWidth() - t.getPaddingLeft() - t.getPaddingRight();
        if (room <= 0) return;                      // not laid out yet: the layout listener comes back
        android.graphics.Paint p = new android.graphics.Paint(t.getPaint());
        p.setTextSize(full);
        float wide = p.measureText(t.getText().toString());
        float size = wide <= room ? full : Math.max(full * 0.6f, full * room / wide * 0.98f);
        if (Math.abs(t.getTextSize() - size) > 0.5f) t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
    }

    /** Play: the gold card, saying what it will do. */
    private Ff6Menu.Row heroRow() {
        Ff6Menu.Row r = goldRow(Lang.t("Play"), "");
        heroCard = (LinearLayout) r.getChildAt(1);
        heroLine = (TextView) heroCard.getChildAt(1);
        r.setOnClickListener(v -> {
            if (debounce()) return;
            choose(r);
            onHero();
        });
        r.onFocused = () -> choose(r);
        return r;
    }

    private LinearLayout commandStrip(LinearLayout menu) {
        LinearLayout strip = new LinearLayout(this);
        menu.addView(strip, new LinearLayout.LayoutParams(-1, dp(48)));
        return strip;
    }

    private Ff6Menu.Row row(LinearLayout parent, String title, Runnable action) {
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, 20, Ff6Menu.TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
        lp.leftMargin = dp(6);
        r.label.setLayoutParams(lp);
        r.label.setGravity(Gravity.CENTER_VERTICAL);
        r.label.setMaxLines(1);
        r.label.setAutoSizeTextTypeUniformWithConfiguration(12, 20, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        r.setPadding(0, dp(2), dp(10), dp(2));
        r.setOnClickListener(v -> {
            if (debounce() || busy()) return;
            PlayJob.get().clear();                  // a failure or an unstarted game gives way
            choose(r);
            action.run();
        });
        r.onFocused = () -> choose(r);
        if (tallHome) {
            r.getChildAt(0).getLayoutParams().width = dp(20);
            r.label.setMaxLines(2);
            r.label.setGravity(Gravity.CENTER);
            r.label.setAutoSizeTextTypeUniformWithConfiguration(11, 16, 1, TypedValue.COMPLEX_UNIT_SP);
            r.setPadding(0, dp(2), dp(4), dp(2));
        }
        parent.addView(r, tallHome ? new LinearLayout.LayoutParams(0, -1, 1)
                : new LinearLayout.LayoutParams(-1, 0, 1));
        rows.add(r);
        return r;
    }

    /** The controller's buttons, as small gold keys. */
    private View hints() {
        hintBar = new LinearLayout(this);
        hintBar.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        hintBar.setPadding(0, dp(6), 0, 0);
        updateHints();
        return hintBar;
    }

    /** The page's own keys: Settings changes values with left and right. */
    private void updateHints() {
        if (hintBar == null) return;
        hintBar.removeAllViews();
        if (page == PAGE_SETTINGS) hint(hintBar, "◀ ▶", Lang.t("Change"));
        hint(hintBar, "A", page == PAGE_CONTROLS ? Lang.t("Pick a button") : Lang.t("Choose"));
        hint(hintBar, "B", Lang.t("Back"));
        hint(hintBar, "START", Lang.t("Play"));
    }

    private void hint(LinearLayout h, String key, String what) {
        TextView k = Ff6Menu.text(this, key, 10, HERO_TEXT, true);
        k.setShadowLayer(0, 0, 0, 0);
        GradientDrawable chip = new GradientDrawable();
        chip.setColor(0xD8D8BC74);
        chip.setCornerRadius(dp(8));
        k.setBackground(chip);
        k.setPadding(dp(6), dp(1), dp(6), dp(1));
        h.addView(k);
        TextView w = Ff6Menu.text(this, what, 12, Ff6Menu.LABEL, false);
        w.setPadding(dp(5), 0, dp(12), 0);
        w.setSingleLine(true);
        h.addView(w);
    }

    private static boolean hasGamepad() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && (d.getSources() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) return true;
        }
        return false;
    }

    /** The cursor marks the command last chosen or reached with the controller. */
    private void choose(Ff6Menu.Row chosen) {
        if (hero != null) hero.setChosen(hero == chosen);
        for (Ff6Menu.Row r : rows) r.setChosen(r == chosen);
    }

    private Ff6Menu.Row rowFor(int which) {
        switch (which) {
            case PAGE_STATES: return statesRow;
            case PAGE_SETTINGS:
            case PAGE_CONTROLS: return settingsRow;
            case PAGE_FILES: return filesRow;
            default: return hero;
        }
    }

    /** Where the controller starts: the work's own button while it shows, otherwise Play. */
    private void focusHome() {
        if (welcomeBegin != null) welcomeBegin.requestFocus();
        else if (progress != null && progress.getVisibility() == View.VISIBLE) progress.primary().requestFocus();
        else if (setupProgress != null && setupProgress.getVisibility() == View.VISIBLE) setupProgress.primary().requestFocus();
        else if (hero != null) hero.requestFocus();
        else if (setupPlay != null && setupPlay.isEnabled()) setupPlay.requestFocus();
        else if (nextButton != null && nextButton.isEnabled()) nextButton.requestFocus();
        else if (pickGame != null) pickGame.requestFocus();
    }

    /** Play's card: what pressing it does now. */
    private void onHero() {
        if (job.running()) {
            if (progress != null) progress.primary().requestFocus();
            return;
        }
        if (job.status == PlayJob.Status.READY) {
            startReady(true);
            return;
        }
        if (busy() || afterGameCheck(this::onHero)) return;
        if (!setupDone()) {
            goTo(GAME);
            return;
        }
        if (gamePath == null) {
            report(gameMessage, true);
            showPage(PAGE_FILES, true);
            return;
        }
        play(null);
    }

    private void updateHero() {
        if (hero == null) return;
        String title, line;
        boolean lit = true;
        if (job.running()) {
            title = job.canceling ? Lang.t("Stopping…") : Lang.t("Preparing…");
            line = job.label + (job.percent >= 0 ? "  ·  " + job.percent + "%" : "");
        } else if (job.status == PlayJob.Status.READY) {
            title = Lang.t("Start game");
            line = Lang.t("Ready. Press to start.");
        } else if (loadingSave || repairing) {
            title = Lang.t("Play");
            line = repairing ? Lang.t("Repairing game files…") : Lang.t("Loading the save…");
            lit = false;
        } else if (!setupDone()) {
            title = Lang.t("Set up");
            line = Lang.t("Choose your game folder and a mod preset to begin");
        } else if (gamePath == null) {
            title = Lang.t("Play");
            line = checkingGame ? Lang.t("Checking the game folder…") : Lang.t("Game folder needed: see Game Files");
            lit = false;
        } else {
            title = Lang.t("Play");
            line = summary.isEmpty() ? Lang.t("Start FINAL FANTASY VI") : summary;
        }
        hero.label.setText(title);
        heroLine.setText(line);
        if (heroLit == null || heroLit != lit) {
            heroLit = lit;
            hero.label.setTextColor(lit ? HERO_TEXT : HERO_OFF);
            heroLine.setTextColor(lit ? HERO_LINE : HERO_OFF_LINE);
            heroCard.setBackground(Ff6Menu.hero(this, lit));
        }
    }

    /** The page or Play's stages, the commands' state and the setup's buttons, after any change. */
    private void updateState() {
        boolean active = job.status != PlayJob.Status.IDLE, idle = !busy();
        if (progress != null) {
            pageHost.setVisibility(active ? View.GONE : View.VISIBLE);
            progress.setVisibility(active ? View.VISIBLE : View.GONE);
            if (active) progress.show(job);
        }
        for (Ff6Menu.Row r : rows) {
            r.setEnabled(idle);
            r.setFocusable(idle);
            r.label.setTextColor(idle ? Ff6Menu.TEXT : Ff6Menu.DISABLED);
        }
        updateHero();
        if (setupProgress != null) {
            setupProgress.setVisibility(active ? View.VISIBLE : View.GONE);
            setupScroll.setVisibility(active ? View.GONE : View.VISIBLE);
            setupFooter.setVisibility(active ? View.GONE : View.VISIBLE);
            setupHeading.setVisibility(active ? View.GONE : View.VISIBLE);   // the progress has its own title
            if (active) setupProgress.show(job);
        }
        boolean needAccess = setupStep == GAME && gamePath != null && !checkingGame && !canAccessGame();
        if (nextButton != null) {
            nextButton.setEnabled(idle && (setupStep != GAME || gamePath != null && !checkingGame));
            nextButton.setText(needAccess ? Lang.t("Allow access") : Lang.t("Next"));
        }
        if (accessNote != null) accessNote.setVisibility(needAccess ? View.VISIBLE : View.GONE);
        if (setupPlay != null) setupPlay.setEnabled(idle && gamePath != null && !checkingGame);
        if (pickGame != null) {
            pickGame.setEnabled(idle && !checkingGame);
            if (gamePath == null) Ff6Menu.accent(pickGame);         // the step's one thing to do
            else Ff6Menu.plain(pickGame);
        }
        if (backButton != null) backButton.setEnabled(idle);
    }

    private void showPage(int which, boolean animate) {
        page = which;
        if (pageHost == null) return;
        pageHost.removeAllViews();
        partyPanel = null;
        notifyValue = null;
        steamSessionValue = null;
        controllerRow = null;
        settingRows.clear();
        launcherOrientationRow = cheatsRow = null;
        Ff6Menu.Row row = rowFor(which);
        if (row != null) choose(row);
        switch (which) {
            case PAGE_STATES: pageStates(); break;
            case PAGE_SETTINGS: pageSettings(); break;
            case PAGE_CONTROLS: pageControls(); break;
            case PAGE_FILES: pageFiles(); break;
            default: pageParty(); break;
        }
        updateHints();
        View shown = pageHost.getChildAt(0);
        if (animate && shown != null) {
            shown.setAlpha(0f);
            shown.setTranslationX(dp(16));
            shown.animate().alpha(1f).translationX(0).setDuration(220).start();
        }
    }

    /** A page's title with a gold hairline under it, and a line of help. */
    private void header(LinearLayout col, String title, String help) {
        col.addView(Ff6Menu.title(this, title, 24));
        View line = hairline();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(6);
        col.addView(line, lp);
        if (help != null) {
            TextView h = Ff6Menu.text(this, help, 14, Ff6Menu.LABEL, false);
            h.setPadding(0, 0, 0, dp(8));
            col.addView(h);
        }
    }

    private void pageParty() {
        if (!setupDone()) {
            LinearLayout col = column();
            header(col, Lang.t("Set up the game"), null);
            col.addView(Ff6Menu.text(this, Lang.t("Three short steps and the game is yours:"), 17, Ff6Menu.TEXT, false));
            String[] steps = {Lang.t("Choose your Steam FINAL FANTASY VI folder (the 2015 release)."),
                    Lang.t("Pick a mod preset, or play the original game."),
                    Lang.t("Press Play to build the game on this device.")};
            for (int i = 0; i < steps.length; i++) {
                TextView t = Ff6Menu.text(this, (i + 1) + ".  " + steps[i], 15, Ff6Menu.LABEL, false);
                t.setPadding(dp(8), dp(8), 0, 0);
                col.addView(t);
            }
            Button start = Ff6Menu.button(this, Lang.t("Start setup"), v -> {
                if (!debounce()) goTo(GAME);
            });
            Ff6Menu.accent(start);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2);
            sp.topMargin = dp(20);
            col.addView(start, sp);
            pageHost.addView(col);
            return;
        }
        Ff6Menu.PartyPanel panel = new Ff6Menu.PartyPanel(this);
        pageHost.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        partyPanel = panel;
        showParty();
        refreshParty();
    }

    private void showParty() {
        if (partyPanel == null) return;
        String empty = gamePath == null ? (checkingGame ? Lang.t("Checking the game folder…") : Lang.t("Choose your game folder in Game Files"))
                : !canAccessGame() ? Lang.t("Press Play and allow \"All files access\" to see your party here")
                : !latestRead ? Lang.t("Reading your saves…") : Lang.t("No saved game yet: press Play to begin");
        partyPanel.show(gamePath == null ? null : latest, art, names, empty);
    }

    /** The newest save (for the party and Play's line), the names and the portraits, read off the UI thread. */
    private void refreshParty() {
        String game = gamePath;
        if (game == null) return;
        CompanionData knownNames = names;
        CompanionArt knownArt = art;
        String profile = profilePath();
        boolean access = canAccessGame();
        int language = GameSettings.LANGUAGE.get(prefs);
        background(io, () -> {
            CompanionData n = knownNames;
            CompanionArt a = knownArt;
            SaveStates.Save newest = null;
            String line = "";
            try {
                if (n == null || n.language != language) n = CompanionData.load(game, language);
                if (a == null) a = new CompanionArt(game, profile);
                newest = access ? SaveStates.latest(this, game) : null;
                line = (!access ? "" : newest == null ? Lang.t("New game") + "\n"
                        : Lang.f("Last save: %s", n.place(newest.map) + "  ·  " + newest.time()) + "\n") + modsSummary();
            } catch (RuntimeException error) {
                Log.w(BuildInfo.LOG_TAG, Lang.t("Could not read the saves"), error);
            }
            CompanionData readNames = n;
            CompanionArt readArt = a;
            SaveStates.Save read = newest;
            String readLine = line;
            runOnUiThread(() -> {
                if (isDestroyed() || !game.equals(gamePath)) {
                    if (readArt != null && readArt != art) readArt.close();
                    return;
                }
                if (readNames != null && (names == null || names.language != readNames.language)) names = readNames;
                if (art == null) art = readArt;
                else if (readArt != art && readArt != null) readArt.close();
                latest = read;
                latestRead = true;
                summary = readLine;
                updateHero();
                showParty();
            });
        });
    }

    /** The mod setup in a few words (off the UI thread: the presets are read from assets). */
    private String modsSummary() {
        Set<String> selected = ModsPrep.loadSelection(this);
        if (selected.isEmpty()) return Lang.t("Original game");
        String preset = currentPreset();
        int missing = missingMods(selected);
        String base = PresetPicker.OWN.equals(preset) || PresetPicker.KEEP.equals(preset)
                ? Lang.f(selected.size() == 1 ? Lang.t("Custom mods (%d file)") : Lang.t("Custom mods (%d files)"), selected.size())
                : Lang.f("%s preset", Lang.catalog(preset));
        return missing > 0 ? base + "  ·  " + Lang.f("%d to download", missing) : base;
    }

    private String profilePath() {
        File profile = new File(ModsPrep.root(this), "profile.txt");
        return profile.isFile() && !ModsPrep.loadSelection(this).isEmpty() ? profile.getAbsolutePath() : null;
    }

    private String place(SaveStates.Save s) {
        return names == null ? "" : names.place(s.map);
    }

    private void pageStates() {
        LinearLayout col = column();
        header(col, Lang.t("Save States"), Lang.t("Choose a save to start the game there. States kept by the second screen's Save "
                + "button can be deleted with their Delete button."));
        LinearLayout list = column();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageHost.addView(col);
        if (gamePath == null) {
            list.addView(Ff6Menu.text(this, Lang.t("Choose your game folder in Game Files first."), 16, Ff6Menu.TEXT, false));
            return;
        }
        list.addView(Ff6Menu.text(this, Lang.t("Reading your saves…"), 15, Ff6Menu.LABEL, false));
        String game = gamePath;
        CompanionData knownNames = names;
        int language = GameSettings.LANGUAGE.get(prefs);
        background(io, () -> {
            List<SaveStates.Save> all = new ArrayList<>();
            CompanionData n = knownNames;
            String failure = null;
            try {
                if (n == null || n.language != language) n = CompanionData.load(game, language);
                SaveStates.Save auto = SaveStates.autosave(this);
                if (auto != null) all.add(auto);
                // the quicksave (Continue, the last slot) beside the autosave, not under five Files
                List<SaveStates.Save> slots = new ArrayList<>(SaveStates.gameSaves(game));
                if (!slots.isEmpty() && !slots.get(slots.size() - 1).empty) all.add(slots.remove(slots.size() - 1));
                all.addAll(SaveStates.kept(this));
                all.addAll(slots);
            } catch (RuntimeException error) {
                failure = PlayJob.describe(error);
            }
            CompanionData readNames = n;
            String readFailure = failure;
            runOnUiThread(() -> {
                if (isDestroyed() || page != PAGE_STATES || !list.isAttachedToWindow()) return;
                if (readNames != null && (names == null || names.language != readNames.language)) names = readNames;
                list.removeAllViews();
                if (readFailure != null) {
                    list.addView(Ff6Menu.text(this, Lang.t("Could not read your saves.") + " " + readFailure, 15, Ff6Menu.ERROR, false));
                } else if (all.isEmpty()) {
                    list.addView(Ff6Menu.text(this, Lang.t("No saves yet. Save in the game, or with the second screen's Save "
                            + "button while playing."), 15, Ff6Menu.TEXT, false));
                }
                for (SaveStates.Save s : all) list.addView(stateRow(s));
            });
        });
    }

    private View stateRow(SaveStates.Save s) {
        String title = s.title + "  ·  " + (s.empty ? Lang.t("Empty") : place(s));
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, 18, s.empty ? Ff6Menu.DISABLED : Ff6Menu.TEXT);
        if (tallHome) {
            r.getChildAt(0).getLayoutParams().width = dp(22);
            r.label.setMaxLines(2);
        } else r.label.setSingleLine(true);
        r.label.setEllipsize(TextUtils.TruncateAt.END);
        if (s.empty) {
            r.setFocusable(false);
            r.setClickable(false);
            return r;
        }
        String lead = s.party.isEmpty() ? "" : s.party.get(0).name + " " + Lang.f("Lv %d", s.party.get(0).level) + "  ·  ";
        String when = when(s);
        TextView sub = Ff6Menu.text(this, lead + s.time() + "  ·  " + String.format(Locale.US, Lang.t("%,d gil"), s.gil)
                + (when.isEmpty() ? "" : (tallHome ? "\n" : "  ·  ") + when), 13, Ff6Menu.LABEL, false);
        if (tallHome) sub.setMaxLines(3);
        else sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setPadding(dp(tallHome ? 28 : 46), 0, 0, dp(6));
        LinearLayout box = column();
        box.addView(r);
        box.addView(sub);
        // a save loads at once; only a kept state (a file of ours) can be deleted, on its own button
        r.setOnClickListener(v -> {
            if (!debounce()) loadAndPlay(s);
        });
        if (s.file == null) return box;
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(box, new LinearLayout.LayoutParams(0, -2, 1));
        Button delete = button(Lang.t("Delete"));
        delete.setContentDescription(Lang.f("Delete %s", s.title));
        delete.setOnClickListener(v -> {
            if (!debounce()) confirmDelete(s);
        });
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-2, -2);
        dl.leftMargin = dp(10);
        line.addView(delete, dl);
        return line;
    }

    private static String when(SaveStates.Save s) {
        return s.savedAt > 0 ? DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Lang.locale())
                .format(new Date(s.savedAt * 1000)) : "";
    }

    private void confirmDelete(SaveStates.Save s) {
        showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Delete this save state?"))
                .setMessage(place(s) + "  ·  " + s.time() + (when(s).isEmpty() ? "" : "\n" + Lang.f("Saved %s", when(s)))
                        + "\n\n" + Lang.t("This cannot be undone."))
                .setPositiveButton(Lang.t("Delete"), (d, w) -> {
                    boolean gone = s.file.delete() || !s.file.exists();
                    report(gone ? Lang.t("Save state deleted.") : Lang.t("Could not delete that save state."), !gone);
                    if (page == PAGE_STATES) showPage(PAGE_STATES, false);
                    if (statesRow != null) statesRow.requestFocus();
                    latestRead = false;
                    refreshParty();
                })
                .setNegativeButton(android.R.string.cancel, null));
    }

    private void loadAndPlay(SaveStates.Save s) {
        if (busy() || afterGameCheck(() -> loadAndPlay(s))) return;
        if (!setupDone()) {
            report(Lang.t("Finish the setup first."), true);
            return;
        }
        if (gamePath == null) {
            report(gameMessage, true);
            return;
        }
        if (!canAccessGame()) {
            askAccess(s.file != null ? "file:" + s.file.getAbsolutePath() : "slot:" + s.slot, null);
            return;
        }
        String game = gamePath;
        loadingSave = true;
        updateState();
        report(Lang.f("Loading %s…", s.title), false);
        background(work, () -> {
            String failure = null, autoload = null;
            try {
                autoload = SaveStates.prepare(this, game, s);
            } catch (IOException | RuntimeException error) {
                failure = PlayJob.describe(error);
            }
            // the cover names the save while it loads (GameActivity.EXTRA_AUTOLOAD)
            String readFailure = failure, chosen = autoload == null || place(s).isEmpty() ? autoload
                    : autoload + "|" + place(s);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                loadingSave = false;
                updateState();
                if (readFailure != null) report(Lang.t("Could not load that save.") + " " + readFailure, true);
                else play(chosen);
            });
        });
    }

    // ---- Settings -------------------------------------------------------------------------------

    /** A setting's values: what each is called, a line about each, which one is chosen now, and
     *  choosing another (saved at once; the game reads the settings when it starts). */
    private abstract static class Options {
        abstract String[] labels();

        String detail(int i) {
            return "";
        }

        abstract int index();

        abstract void set(int i);
    }

    /** One row of Settings: its name with a line about it, and its value on the right. A row with
     *  values shows ‹ › around the value while the controller is on it, and left and right change
     *  it; A or a tap opens the list of values (with a line about each), or flips a switch. An
     *  action row's A or tap does its command. */
    private final class SettingRow {
        final Ff6Menu.Row row;
        final TextView about, value;
        Options options;
        boolean toggle;
        Supplier<CharSequence> text;            // an action row's value
        Runnable action;                         // an action row's command
        BooleanSupplier enabled;                 // greyed out while false

        SettingRow(Ff6Menu.Row row, TextView about, TextView value) {
            this.row = row;
            this.about = about;
            this.value = value;
        }

        void refresh() {
            boolean on = enabled == null || enabled.getAsBoolean();
            if (row.isEnabled() != on) {
                row.setEnabled(on);
                row.setFocusable(on);
            }
            row.label.setTextColor(on ? Ff6Menu.TEXT : Ff6Menu.DISABLED);
            about.setTextColor(on ? ABOUT : Ff6Menu.DISABLED);
            value.setTextColor(on ? Ff6Menu.LABEL : Ff6Menu.DISABLED);
            if (options == null) {
                value.setText(text == null ? "" : text.get());
                return;
            }
            String[] labels = options.labels();
            int i = Math.max(0, Math.min(labels.length - 1, options.index()));
            if (!on || !row.isFocused()) {
                value.setText(labels[i]);
                return;
            }
            SpannableStringBuilder s = new SpannableStringBuilder();
            arrow(s, "‹   ", i > 0);
            s.append(labels[i]);
            arrow(s, "   ›", i < labels.length - 1);
            value.setText(s);
        }

        /** Left or right: the value before or after. The list does not wrap: the arrows show its ends. */
        void step(int by) {
            if (options == null || !row.isEnabled()) return;
            int i = options.index(), next = Math.max(0, Math.min(options.labels().length - 1, i + by));
            if (next == i) return;
            options.set(next);
            refreshSettings();
        }

        void choose() {
            if (options == null) {
                if (action != null) action.run();
            } else if (toggle) {
                options.set(1 - options.index());
                refreshSettings();
            } else {
                chooseOption(row.label.getText().toString(), options);
            }
        }
    }

    private static final int ABOUT = 0xFFA9B6DC;

    private static void arrow(SpannableStringBuilder s, String arrow, boolean lit) {
        int start = s.length();
        s.append(arrow);
        s.setSpan(new ForegroundColorSpan(lit ? Ff6Menu.GOLD : 0x40F2CF6E), start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void refreshSettings() {
        for (SettingRow s : settingRows) s.refresh();
        if (launcherOrientationRow != null) {
            Configuration config = getResources().getConfiguration();
            String hint = GameSettings.rotationHint(GameSettings.LAUNCHER_ROTATION.get(prefs),
                    config.screenWidthDp, config.screenHeightDp);
            launcherOrientationRow.about.setText(hint);
            launcherOrientationRow.about.setVisibility(hint.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private SettingRow settingFor(View v) {
        for (SettingRow s : settingRows) if (s.row == v) return s;
        return null;
    }

    /** A group's name over its settings, in small gold capitals. */
    private void section(LinearLayout list, String name) {
        TextView t = Ff6Menu.text(this, name.toUpperCase(Locale.US), 12, Ff6Menu.GOLD, true);
        t.setLetterSpacing(0.14f);
        t.setPadding(dp(8), list.getChildCount() == 0 ? dp(4) : dp(20), 0, dp(3));
        list.addView(t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        lp.leftMargin = dp(8);
        lp.bottomMargin = dp(2);
        list.addView(hairline(), lp);
    }

    private SettingRow settingRow(LinearLayout list, String title, String about) {
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, 17, Ff6Menu.TEXT);
        r.removeView(r.label);
        if (tallHome) {
            r.getChildAt(0).getLayoutParams().width = dp(22);
            r.label.setMaxLines(2);
        } else r.label.setSingleLine(true);
        r.label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout words = column();
        words.addView(r.label, new LinearLayout.LayoutParams(-1, -2));
        TextView a = Ff6Menu.text(this, about, 13, ABOUT, false);
        a.setMaxLines(2);
        a.setEllipsize(TextUtils.TruncateAt.END);
        if (about.isEmpty()) a.setVisibility(View.GONE);
        words.addView(a, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, -2, 1);
        wp.leftMargin = dp(6);
        r.addView(words, 1, wp);
        TextView v = Ff6Menu.text(this, "", 15, Ff6Menu.LABEL, true);
        v.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        if (tallHome) v.setMaxLines(2);
        else v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setMaxWidth(dp(tallHome ? Math.min(180, getResources().getConfiguration().screenWidthDp / 3) : 300));
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(-2, -2);
        vp.leftMargin = dp(12);
        r.addView(v, vp);
        r.setPadding(0, dp(5), dp(10), dp(5));
        list.addView(r, new LinearLayout.LayoutParams(-1, -2));
        SettingRow s = new SettingRow(r, a, v);
        r.setOnClickListener(x -> {
            if (!debounce() && !busy()) s.choose();
        });
        r.onFocusChange = s::refresh;
        settingRows.add(s);
        return s;
    }

    private SettingRow option(LinearLayout list, String title, String about, Options o) {
        SettingRow s = settingRow(list, title, about);
        s.options = o;
        return s;
    }

    private SettingRow toggle(LinearLayout list, String title, String about, String key, boolean fallback) {
        SettingRow s = option(list, title, about, new Options() {
            @Override String[] labels() {
                return new String[] {Lang.t("Off"), Lang.t("On")};
            }

            @Override int index() {
                return prefs.getBoolean(key, fallback) ? 1 : 0;
            }

            @Override void set(int i) {
                prefs.edit().putBoolean(key, i == 1).apply();
            }
        });
        s.toggle = true;
        return s;
    }

    private SettingRow action(LinearLayout list, String title, String about, Supplier<CharSequence> text, Runnable action) {
        SettingRow s = settingRow(list, title, about);
        s.text = text;
        s.action = action;
        return s;
    }

    private void pageSettings() {
        LinearLayout col = column();
        header(col, Lang.t("Settings"), Lang.t("Changes apply the next time the game starts."));
        ScrollView scroll = fading(new ScrollView(this));
        LinearLayout list = column();
        scroll.addView(list);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageHost.addView(col);

        section(list, Lang.t("Language"));
        option(list, Lang.t("Game language"), Lang.t("Menus, dialogue and names. The in-game settings change it while you play"),
                choice(GameSettings.LANGUAGE));

        section(list, Lang.t("Display"));
        option(list, Lang.t("Game layout"), Lang.t("Where the game, companion and controls appear"),
                choice(GameSettings.LAYOUT));
        option(list, Lang.t("Game orientation"), Lang.t("The direction you hold the screen while playing"),
                choice(GameSettings.ROTATION));
        launcherOrientationRow = option(list, Lang.t("Launcher orientation"), "", choice(GameSettings.LAUNCHER_ROTATION));
        option(list, Lang.t("Aspect ratio"), Lang.t("The picture's shape on the screen"), aspectOptions());
        option(list, Lang.t("Resolution"), Lang.t("Lower is softer, but cooler and easier on the battery"), resolutionOptions());
        toggle(list, Lang.t("Frame rate counter"), Lang.t("Frames per second in the top corner while you play"), GameSettings.SHOW_FPS, false);
        toggle(list, Lang.t("Booster icons"), Lang.t("Small icons in the top corner while game speed, battle speed, random battles or cheats are changed"),
                GameSettings.BOOSTER_ICONS, true);
        option(list, Lang.t("Screens turn off"), Lang.t("How long the screens stay on without any input"),
                choice(GameSettings.SCREEN_OFF));

        section(list, Lang.t("Controls"));
        controllerRow = action(list, Lang.t("Controller buttons"), Lang.t("Choose which button does what in the game"),
                () -> padMap().label() + "   ›", this::openControls).row;
        option(list, Lang.t("Touch controls"), Lang.t("The on-screen buttons over the game"), touchOptions());
        BooleanSupplier touch = () -> !"0".equals(prefs.getString(TOUCH_CONTROLS, "auto"));
        option(list, Lang.t("Touch control size"), Lang.t("How big the on-screen buttons are"), choice(GameSettings.TOUCH_SIZE)).enabled = touch;
        option(list, Lang.t("Touch control opacity"), Lang.t("How solid they look over the picture"), choice(GameSettings.TOUCH_OPACITY))
                .enabled = touch;
        toggle(list, Lang.t("Touch vibration"), Lang.t("A short tick on each press"), GameSettings.TOUCH_HAPTICS, true).enabled = touch;

        section(list, Lang.t("Gameplay"));
        option(list, Lang.t("Game speed"), Lang.t("Walking, the world map and scenes; menus stay at 1×. R3 out of battle changes it in play"),
                choice(GameSettings.GAME_SPEED));
        option(list, Lang.t("Battle speed"), Lang.t("Where battles start. R3 in battle changes it in play; Auto battle runs at 4×"),
                choice(GameSettings.BATTLE_SPEED));
        option(list, Lang.t("Random battles"), Lang.t("How often they happen. The second screen changes it in play"),
                encounterOptions());
        cheatsEnabled = Cheats.enabled(Cheats.load(this));
        cheatsRow = action(list, Lang.t("Cheats"), Lang.t("Character stats and abilities, battle rewards and drops"),
                () -> Lang.t(cheatsEnabled ? "On" : "Off"),
                () -> new Cheats(this, gamePath, GameSettings.LANGUAGE.get(prefs), null,
                        this::refreshCheats).show(this::showDialog));
        option(list, Lang.t("Autosave"), Lang.t("Keeps the Autosave in Save States up to date while you play"), autosaveOptions());

        section(list, Lang.t("Sound"));
        option(list, Lang.t("Game volume"), Lang.t("Music and sound effects, under the system volume"), choice(GameSettings.VOLUME));

        section(list, Lang.t("Second screen"));
        toggle(list, Lang.t("Companion"), Lang.t("Below the game in portrait or on a second screen"), "companion", true);
        toggle(list, Lang.t("Dim during cutscenes"), Lang.t("The companion dims while a scene plays and brightens when you have control again. A tap wakes it."),
                GameSettings.COMPANION_DIM, true);
        option(list, Lang.t("Swap screens"), Lang.t("Switch the game and companion between two screens"),
                choice(GameSettings.SWAP));

        section(list, Lang.t("Storage"));
        action(list, Lang.t("Game files and mods"), Lang.t("Where the game, its saves and the downloaded mods are kept"), this::storageLabel, this::chooseStorage);

        section(list, Lang.t("Launcher"));
        option(list, Lang.t("Menu wallpaper"), Lang.t("The game's menu art behind this launcher"), wallpaperOptions());
        toggle(list, Lang.t("Check for updates"), Lang.t("Look for new GitHub releases when the app opens"), CHECK_FOR_UPDATES, true);
        notifyValue = action(list, Lang.t("Notifications"), Lang.t("Build progress and \"Game ready\" while the launcher is away"),
                () -> notificationsOn() ? Lang.t("On") : Lang.t("Off"), this::notificationSettings).value;
        action(list, Lang.t("Restore default settings"), Lang.t("Every setting here back to how it started. Mods and saves stay"),
                () -> "", this::confirmDefaults);
        refreshSettings();

        String core;
        try {
            core = NativeCore.buildInfo();
        } catch (Throwable t) {
            core = "native core failed to load: " + t;
        }
        TextView about = Ff6Menu.text(this, getString(R.string.app_name) + " " + BuildInfo.versionName(this) + "\n" + core,
                12, Ff6Menu.LABEL, false);
        about.setPadding(dp(8), dp(20), 0, 0);
        list.addView(about);
    }

    /** A setting's values as a list, each with its line under it. */
    private void chooseOption(String title, Options o) {
        String[] labels = o.labels();
        CharSequence[] items = new CharSequence[labels.length];
        for (int i = 0; i < labels.length; i++) {
            String detail = o.detail(i);
            if (detail == null || detail.isEmpty()) {
                items[i] = labels[i];
                continue;
            }
            SpannableStringBuilder s = new SpannableStringBuilder(labels[i]).append('\n');
            int start = s.length();
            s.append(detail);
            s.setSpan(new RelativeSizeSpan(0.8f), start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            s.setSpan(new ForegroundColorSpan(Ff6Menu.LABEL), start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            items[i] = s;
        }
        showDialog(Ff6Menu.dialog(this)
                .setTitle(title)
                .setSingleChoiceItems(items, o.index(), (d, which) -> {
                    o.set(which);
                    refreshSettings();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null));
    }

    // ---- Settings → Storage ---------------------------------------------------------------------

    private String storageLabel() {
        File custom = Storage.custom(this);
        if (custom == null) return Lang.t("Default");
        return custom.getName() + (Storage.missing(this) ? "  ⚠" : "");
    }

    /** "Internal storage/AtmaRecomp", "SD card/Games/AtmaRecomp" or the path itself. */
    static String shownPath(File f) {
        String p = f.getAbsolutePath(), primary = Environment.getExternalStorageDirectory().getAbsolutePath();
        if (within(p, primary)) return Lang.t("Internal storage") + p.substring(primary.length());
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^/storage/([0-9A-Fa-f]{4}-[0-9A-Fa-f]{4})(/.*)?$").matcher(p);
        if (m.matches()) return Lang.t("SD card") + (m.group(2) == null ? "" : m.group(2));
        return p;
    }

    private static boolean within(String path, String dir) {
        return path.equals(dir) || path.startsWith(dir + "/");
    }

    /** Why the game files and mods can't be reached now, for the game check and the move. */
    static String storageMissingMessage(Context c) {
        File custom = Storage.custom(c);
        return Lang.f("AtmaRecomp can't reach your files in %s. Turn on \"All files access\" or insert the card it is on, "
                + "or choose another place in Settings → Storage.", shownPath(custom));
    }

    /** A choice's name with a smaller grey line under it. */
    private static CharSequence twoLines(String label, String detail) {
        SpannableStringBuilder s = new SpannableStringBuilder(label).append('\n');
        int start = s.length();
        s.append(detail);
        s.setSpan(new RelativeSizeSpan(0.8f), start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new ForegroundColorSpan(Ff6Menu.LABEL), start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    private String freeOn(File dir) {
        return Lang.f("%s free", Formatter.formatShortFileSize(this, dir.getUsableSpace()));
    }

    private void chooseStorage() {
        File internal = Storage.internal(this), custom = Storage.custom(this);
        int place = Storage.place(this);
        CharSequence[] items = {
                twoLines(Lang.t("Default"), Lang.t("AtmaRecomp's own folder in internal storage, removed if the app is uninstalled")
                        + (internal == null ? "" : " · " + freeOn(internal))),
                twoLines(Lang.t("Choose a folder"), custom != null ? shownPath(custom)
                        : Lang.t("Anywhere on this device or its SD card. Needs \"All files access\""))};
        showDialog(Ff6Menu.dialog(this)
                .setTitle(Lang.t("Game files and mods"))
                .setSingleChoiceItems(items, place, (d, which) -> {
                    d.dismiss();
                    if (which == Storage.CUSTOM) chooseFolder();
                    else if (place != Storage.DEFAULT) confirmMove(Storage.DEFAULT, null);
                })
                .setNegativeButton(Lang.t("Cancel"), null));
    }

    /** A folder of the player's own: All files access first, then the system's folder picker. */
    private void chooseFolder() {
        if (busy()) return;
        if (Storage.allFilesAccess(this)) {
            open(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_STORAGE_TREE, Lang.t("This device has no folder picker."));
            return;
        }
        showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Allow access to your folder"))
                .setMessage(Lang.t("AtmaRecomp reads and writes its files straight from the folder you choose. On the next "
                        + "screen, turn on \"All files access\" for AtmaRecomp, then come back."))
                .setPositiveButton(Lang.t("Open settings"), (d, w) -> openAccessSettings(STORAGE_ACCESS, null))
                .setNegativeButton(android.R.string.cancel, null));
    }

    /** Back from the folder picker. */
    private void pickedStorageFolder(Uri tree) {
        File to = Storage.treeToPath(tree);
        String why = Storage.refusal(this, to);
        if (why != null) {
            report(why, true);
            return;
        }
        if (Storage.looksLikeOurs(to)) {
            showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Use the files in this folder?"))
                    .setMessage(Lang.f("%s already has AtmaRecomp's game files or mods. Use them, and leave the current ones "
                            + "where they are?", shownPath(to)))
                    .setNegativeButton(Lang.t("Cancel"), null)
                    .setPositiveButton(Lang.t("Use these files"), (d, w) -> {
                        try {
                            Storage.useCustom(this, to);
                            storageChanged(Lang.f("Your files are now in %s.", shownPath(to)), false);
                        } catch (IOException e) {
                            report(e.getMessage(), true);
                        }
                    }));
            return;
        }
        if (!Storage.emptyEnough(to)) {
            report(Lang.t("Pick an empty folder, or create a new one."), true);
            return;
        }
        confirmMove(Storage.CUSTOM, to);
    }

    private void storageChanged(String message, boolean error) {
        PlayJob.get().clear();
        refreshSettings();
        refreshGame(false);
        report(message, error);
        updateState();
    }

    private void confirmMove(int place, File custom) {
        if (busy()) return;
        if (gameAlive()) {
            report(Lang.t("Close the game first. Your files can't move while it is open."), true);
            return;
        }
        if (Storage.missing(this)) {
            if (place != Storage.DEFAULT) {
                report(storageMissingMessage(this), true);
                return;
            }
            showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Go back to the default folder?"))
                    .setMessage(Lang.t("The folder with your game files and mods can't be reached. AtmaRecomp will use its default "
                            + "folder, and you can set up the game and mods there again."))
                    .setNegativeButton(Lang.t("Cancel"), null)
                    .setPositiveButton(Lang.t("Use the default folder"), (d, w) -> {
                        Storage.forget(this);
                        storageChanged("", false);
                    }));
            return;
        }
        String where = place == Storage.CUSTOM ? shownPath(custom) : null;
        background(io, () -> {
            long size = Storage.movingSize(this);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                showDialog(Ff6Menu.dialog(this).setTitle(place == Storage.DEFAULT ? Lang.t("Move back to the default folder?")
                                : Lang.f("Move to %s?", where))
                        .setMessage(Lang.f("Moves the game files, your saves and the downloaded mods (%s). This takes a few minutes. "
                                + "Your files stay where they are until the copy is complete.", megabytesOrGigabytes(size)))
                        .setNegativeButton(Lang.t("Cancel"), null)
                        .setPositiveButton(Lang.t("Move"), (d, w) -> startMove(place, custom)));
            });
        });
    }

    private void startMove(int place, File custom) {
        if (busy()) return;
        InstallProgressView view = new InstallProgressView(this);
        view.setPadding(dp(24), dp(14), dp(24), dp(4));
        view.busy(Lang.t("Checking the storage…"));
        AlertDialog dialog = showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Moving your files"))
                .setView(view)
                .setCancelable(false)
                .setNegativeButton(Lang.t("Cancel"), (x, w) -> moveCanceled = true));
        if (dialog == null) return;
        if (dialog.getWindow() != null) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        moving = true;
        moveCanceled = false;
        PlayJob.get().clear();
        updateState();
        int[] shown = {-1};
        background(work, () -> {
            String message;
            boolean error;
            try {
                Storage.move(this, place, custom, new Storage.Progress() {
                    @Override public void copied(long done, long total) {
                        int pct = total > 0 ? (int) (done * 100 / total) : 0;
                        if (pct == shown[0]) return;
                        shown[0] = pct;
                        ui.post(() -> view.show(Lang.t("Copying"), pct, Lang.f("%1$s of %2$s",
                                megabytesOrGigabytes(done), megabytesOrGigabytes(total))));
                    }

                    @Override public void removing() {
                        ui.post(() -> view.busy(Lang.t("Removing the old copy…")));
                    }

                    @Override public boolean canceled() {
                        return moveCanceled;
                    }
                });
                message = place == Storage.DEFAULT ? Lang.t("Your files are back in the default folder.")
                        : Lang.f("Your files are now in %s.", shownPath(custom));
                error = false;
            } catch (Storage.Canceled canceled) {
                message = Lang.t("Move canceled. Your files stay where they were.");
                error = false;
            } catch (Storage.Failure failure) {
                message = failure.getMessage();
                error = true;
            } catch (IOException | RuntimeException e) {
                Log.w(BuildInfo.LOG_TAG, "Storage move failed", e);
                message = Lang.f("The move did not finish (%s). Your files stay where they were.", String.valueOf(e.getMessage()));
                error = true;
            }
            String said = message;
            boolean bad = error;
            runOnUiThread(() -> {
                moving = false;
                if (dialog.isShowing()) dialog.dismiss();
                if (isDestroyed()) return;
                storageChanged(said, bad);
            });
        });
    }

    private void refreshCheats(int[] values) {
        boolean enabled = Cheats.enabled(values);
        if (enabled == cheatsEnabled) return;
        cheatsEnabled = enabled;
        if (cheatsRow != null) cheatsRow.refresh();
    }

    private Options choice(GameSettings.Choice c) {
        return new Options() {
            @Override String[] labels() {
                return c.labels();
            }

            @Override String detail(int i) {
                return c.detail(i);
            }

            @Override int index() {
                return Math.max(0, c.index(c.get(prefs)));
            }

            @Override void set(int i) {
                prefs.edit().putInt(c.key, c.values[i]).apply();
                if (c == GameSettings.LAUNCHER_ROTATION)
                    setRequestedOrientation(GameSettings.launcherOrientation(prefs));
                if (c == GameSettings.LANGUAGE && Lang.use(MainActivity.this, c.values[i])) languageChanged();
            }
        };
    }

    /** Another language: the launcher again in its words, with what was read in the old one (the
     *  party's names, Play's line, the game folder's message) read again. Settings keeps the
     *  Language row under the cursor. */
    private void languageChanged() {
        names = null;
        latestRead = false;
        render();
        if (page == PAGE_SETTINGS && !settingRows.isEmpty()) settingRows.get(0).row.requestFocus();
        if (!checkingGame && setupStep == HOME) refreshGame(true);
    }

    private Options aspectOptions() {
        GameActivity.AspectRatio[] ratios = GameActivity.AspectRatio.values();
        String[] labels = new String[ratios.length], details = new String[ratios.length];
        for (int i = 0; i < ratios.length; i++) {
            labels[i] = Lang.t(ratios[i].label);
            details[i] = ratios[i] == GameActivity.AspectRatio.ORIGINAL ? Lang.t("The game's own shape, with bars at the sides")
                    : ratios[i] == GameActivity.AspectRatio.WIDESCREEN ? Lang.t("Wider: more of the field at the sides")
                    : Lang.t("The original picture stretched to the screen");
        }
        return new Options() {
            @Override String[] labels() {
                return labels;
            }

            @Override String detail(int i) {
                return details[i];
            }

            @Override int index() {
                return aspectRatio().ordinal();
            }

            @Override void set(int i) {
                prefs.edit().putString(GameActivity.ASPECT_RATIO, ratios[i].name()).apply();
            }
        };
    }

    /** Resolution's values with the pixels the game draws for each, on this screen at the chosen
     *  aspect ratio (GameActivity.GameSurface: "Full  ·  1620×1080"). */
    private Options resolutionOptions() {
        GameSettings.Choice c = GameSettings.RESOLUTION;
        Options plain = choice(c);
        return new Options() {
            @Override String[] labels() {
                int[] size = pictureSize();
                String[] l = new String[c.values.length];
                for (int i = 0; i < l.length; i++) {
                    l[i] = Lang.t(c.labels[i]) + "  ·  " + Math.round(size[0] * c.values[i] / 100f) + "×"
                            + Math.round(size[1] * c.values[i] / 100f);
                }
                return l;
            }

            @Override String detail(int i) {
                return plain.detail(i);
            }

            @Override int index() {
                return plain.index();
            }

            @Override void set(int i) {
                plain.set(i);
            }
        };
    }

    /** The game's picture on this screen at full resolution, as GameActivity.GameSurface sizes it
     *  (a stretched picture is drawn at 3:2 and scaled). */
    @SuppressWarnings("deprecation")
    private int[] pictureSize() {
        android.util.DisplayMetrics m = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(m);
        int w = Math.max(m.widthPixels, m.heightPixels), h = Math.min(m.widthPixels, m.heightPixels);
        int layout = GameSettings.LAYOUT.get(prefs);
        boolean companion = prefs.getBoolean(GameActivity.EXTRA_COMPANION, true);
        int rotation = GameSettings.orientation(this, layout, GameSettings.ROTATION.get(prefs), companion);
        boolean portrait = rotation == GameSettings.PORTRAIT
                || (rotation == ActivityInfo.SCREEN_ORIENTATION_FULL_USER && m.heightPixels > m.widthPixels);
        String touch = prefs.getString(TOUCH_CONTROLS, "auto");
        boolean pad = "1".equals(touch) || ("auto".equals(touch) && !TouchControls.hasGamepad());
        GameActivity.AspectRatio a = aspectRatio();
        android.graphics.Rect area = new android.graphics.Rect();
        boolean stacked = PlayArea.viewport(area, portrait ? h : w, portrait ? w : h, m.density, a, layout,
                companion, pad, false, prefs.getInt(GameSettings.SIDE_WIDTH, 0));
        if (companion && !stacked && layout != GameSettings.FLOATING && area.width() == (portrait ? h : w)) {
            android.view.Display other = Companion.pick(this);
            if (other != null && Companion.shouldSwap(this, other, GameSettings.SWAP.get(prefs))) {
                other.getRealMetrics(m);
                area.set(0, 0, m.widthPixels, m.heightPixels);
            }
        }
        int scale = Math.max(1, a.pictureScale(area.width(), area.height()));
        return new int[] {scale * a.width, scale * a.height};
    }

    private Options touchOptions() {
        String[] values = {"0", "auto", "1"};
        String[] labels = {Lang.t("Never"), Lang.t("Without a controller"), Lang.t("Always")};
        String[] details = {Lang.t("Play with a controller only"), Lang.t("Shown while no controller is connected"),
                Lang.t("Shown even with a controller")};
        return new Options() {
            @Override String[] labels() {
                return labels;
            }

            @Override String detail(int i) {
                return details[i];
            }

            @Override int index() {
                String now = prefs.getString(TOUCH_CONTROLS, "auto");
                for (int i = 0; i < values.length; i++) if (values[i].equals(now)) return i;
                return 1;
            }

            @Override void set(int i) {
                prefs.edit().putString(TOUCH_CONTROLS, values[i]).apply();
            }
        };
    }

    private Options encounterOptions() {
        int[] values = {0, 50, 100, 200};
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = encountersLabel(values[i]);
        String[] details = {Lang.t("No random battles: explore freely"), Lang.t("Half as many"), Lang.t("As the game plays"),
                Lang.t("Twice as many: for leveling up")};
        return new Options() {
            @Override String[] labels() {
                return labels;
            }

            @Override String detail(int i) {
                return details[i];
            }

            @Override int index() {
                int now = prefs.getInt(GameActivity.EXTRA_ENCOUNTERS, 100);
                for (int i = 0; i < values.length; i++) if (values[i] == now) return i;
                return 2;
            }

            @Override void set(int i) {
                prefs.edit().putInt(GameActivity.EXTRA_ENCOUNTERS, values[i]).apply();
            }
        };
    }

    /** Autosave's interval (the old setting was a switch: GameSettings.autosaveMinutes reads it). */
    private Options autosaveOptions() {
        GameSettings.Choice c = GameSettings.AUTOSAVE;
        Options plain = choice(c);
        return new Options() {
            @Override String[] labels() {
                return c.labels();
            }

            @Override String detail(int i) {
                return c.detail(i);
            }

            @Override int index() {
                return Math.max(0, c.index(GameSettings.autosaveMinutes(prefs)));
            }

            @Override void set(int i) {
                prefs.edit().putInt(c.key, c.values[i]).remove(GameActivity.EXTRA_AUTOSAVE).apply();
            }
        };
    }

    /** Random, each of the game's wallpapers, None; stepping through them shows each behind the launcher. */
    private Options wallpaperOptions() {
        int n = LauncherWallpaper.COUNT;
        String[] labels = new String[n + 2], values = new String[n + 2];
        labels[0] = Lang.t("Random");
        values[0] = "random";
        for (int i = 0; i < n; i++) {
            labels[i + 1] = Lang.f("Wallpaper %d", i + 1);
            values[i + 1] = String.valueOf(i);
        }
        labels[n + 1] = Lang.t("None");
        values[n + 1] = "off";
        return new Options() {
            @Override String[] labels() {
                return labels;
            }

            @Override String detail(int i) {
                return i == 0 ? Lang.t("A different one each time the launcher starts") : "";
            }

            @Override int index() {
                String now = prefs.getString(WALLPAPER, "random");
                for (int i = 0; i < values.length; i++) if (values[i].equals(now)) return i;
                return 0;
            }

            @Override void set(int i) {
                prefs.edit().putString(WALLPAPER, values[i]).apply();
                if (i == 0) randomWallpaper = new Random().nextInt(n);
                applyWallpaper();
            }
        };
    }

    /** Random battles in percent of the game's own: Normal, Half, None, Double, then Normal. The
     *  companion changes them for one session (src/host/ff6_companion.c, encounters_frame). */
    static int nextEncounters(int rate) {
        return rate == 100 ? 50 : rate == 50 ? 0 : rate == 0 ? 200 : 100;
    }

    static String encountersLabel(int rate) {
        return rate == 0 ? Lang.t("None") : rate == 50 ? Lang.t("Half") : rate == 200 ? Lang.t("Double") : Lang.t("Normal");
    }

    /** A setting: its name, its value on the right; choosing it changes the value in place. */
    private TextView setting(LinearLayout list, String title, String value, Consumer<TextView> action) {
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, 18, Ff6Menu.TEXT);
        r.label.setSingleLine(true);
        r.label.setEllipsize(TextUtils.TruncateAt.END);
        TextView v = Ff6Menu.text(this, value, 15, Ff6Menu.LABEL, true);
        v.setGravity(Gravity.END);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setMaxWidth(dp(280));
        r.addView(v, new LinearLayout.LayoutParams(-2, -2));
        r.setOnClickListener(x -> {
            if (!debounce() && !busy()) action.accept(v);
        });
        list.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return v;
    }

    // ---- Controller buttons ---------------------------------------------------------------------

    /** What each of the game's functions does (PadMap.FUNCTIONS). */
    private static final String[] FUNCTION_ABOUT = {Lang.mark("Talk, search and choose"), Lang.mark("Go back"),
            Lang.mark("The hint banner on the field, Auto battle in battles"), Lang.mark("Open the main menu"),
            Lang.mark("Depends on the screen"), Lang.mark("Depends on the screen"), Lang.mark("Depends on the screen"), Lang.mark("Depends on the screen"), "",
            Lang.mark("Game speed, or battle speed in battle: 1× to 4×")};

    private PadMap padMap() {
        return PadMap.parse(prefs.getString(PadMap.PREF, ""));
    }

    /** Settings' Controller buttons: each of the game's functions with its button. Choosing one
     *  waits for the button to press (captureButton). */
    private void pageControls() {
        LinearLayout col = column();
        TextView up = Ff6Menu.text(this, "‹  " + Lang.t("Settings"), 14, Ff6Menu.LABEL, true);
        up.setPadding(0, 0, dp(16), dp(4));
        up.setOnClickListener(v -> backToSettings());
        col.addView(up, new LinearLayout.LayoutParams(-2, -2));
        header(col, Lang.t("Controller buttons"), Lang.t("Choose a function, then press its new button. The function that had that "
                + "button takes the old one. The launcher's own menus keep A and B."));
        ScrollView scroll = fading(new ScrollView(this));
        LinearLayout list = column();
        scroll.addView(list);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageHost.addView(col);
        for (int f = 0; f < PadMap.BUTTONS.length; f++) {
            if (PadMap.FUNCTIONS[f].isEmpty()) continue;
            int function = f;
            action(list, PadMap.functionName(f), Lang.t(FUNCTION_ABOUT[f]), () -> buttonValue(function), () -> captureButton(function));
        }
        action(list, Lang.t("Standard layout"), Lang.t("Every function back on its own button"),
                () -> padMap().isDefault() ? Lang.t("In use") : "", () -> {
                    if (padMap().isDefault()) {
                        report(Lang.t("The buttons already have the standard layout."), false);
                        return;
                    }
                    prefs.edit().remove(PadMap.PREF).apply();
                    refreshSettings();
                    report(Lang.t("Controller buttons are back to the standard layout."), false);
                });
        refreshSettings();
    }

    /** "Y", or a moved function's standard button and the new one: "Y → X". */
    private CharSequence buttonValue(int function) {
        int b = padMap().button(function);
        if (b == PadMap.BUTTONS[function]) return PadMap.name(b);
        SpannableStringBuilder s = new SpannableStringBuilder(PadMap.BUTTON_NAMES[function] + "  →  ");
        s.setSpan(new ForegroundColorSpan(ABOUT), 0, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int start = s.length();
        s.append(PadMap.name(b));
        s.setSpan(new ForegroundColorSpan(Ff6Menu.GOLD), start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    /** A list that fades out where it scrolls under the page's title, and at the bottom. */
    private ScrollView fading(ScrollView scroll) {
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(28));
        return scroll;
    }

    /** From Settings: the controller lands on the first function. */
    private void openControls() {
        showPage(PAGE_CONTROLS, true);
        if (!settingRows.isEmpty()) settingRows.get(0).row.requestFocus();
    }

    private void backToSettings() {
        showPage(PAGE_SETTINGS, true);
        if (controllerRow != null) controllerRow.requestFocus();
    }

    private void captureButton(int function) {
        padMap().capture(this, function, button -> assignButton(function, button), this::showDialog);
    }

    /** The function on this button; the function that had it takes the old one (PadMap.assign). */
    private void assignButton(int function, int button) {
        PadMap map = padMap();
        int old = map.button(function);
        if (old == button) {
            report(Lang.f("%1$s stays on %2$s.", PadMap.shortName(function), PadMap.name(button)), false);
            return;
        }
        int other = PadMap.index(map.gameButton(button));
        map.assign(function, button);
        prefs.edit().putString(PadMap.PREF, map.toString()).apply();
        refreshSettings();
        String moved = other < 0 || PadMap.FUNCTIONS[other].isEmpty() ? ""
                : " " + Lang.f("%1$s moved to %2$s.", PadMap.shortName(other), PadMap.name(old));
        report(Lang.f("%1$s is on %2$s now.", PadMap.shortName(function), PadMap.name(button)) + moved, false);
    }

    private static int wallpaperIndex(String choice) {
        try {
            return Math.max(0, Math.min(LauncherWallpaper.COUNT - 1, Integer.parseInt(choice)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** The game's own menu wallpaper behind the launcher (read from main.obb, never shipped). */
    private void applyWallpaper() {
        if (backdrop == null) return;
        int request = ++wallpaperRequest;
        String choice = prefs.getString(WALLPAPER, "random");
        if ("off".equals(choice) || gamePath == null) {
            backdrop.setWallpaper(null);
            return;
        }
        if (randomWallpaper < 0) randomWallpaper = new Random().nextInt(LauncherWallpaper.COUNT);
        int index = "random".equals(choice) ? randomWallpaper : wallpaperIndex(choice);
        String profile = profilePath(), game = gamePath;
        String key = index + "|" + game + "|" + profile + "|" + (profile == null ? 0 : new File(profile).lastModified());
        if (key.equals(wallpaperKey) && wallpaperBitmap != null) {
            backdrop.setWallpaper(wallpaperBitmap);
            return;
        }
        background(io, () -> {
            Bitmap b = LauncherWallpaper.load(this, game, profile, index);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (b != null) {
                    wallpaperKey = key;
                    wallpaperBitmap = b;
                }
                if (request == wallpaperRequest && backdrop != null) backdrop.setWallpaper(b);
            });
        });
    }

    private boolean notificationsOn() {
        boolean allowed = Build.VERSION.SDK_INT < 33
                || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED;
        return allowed && getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    /** Build progress and "Game ready" need notifications: ask once, then the system's page. */
    private void notificationSettings() {
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked_notifications", false)
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            askNotifications();
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        } catch (ActivityNotFoundException error) {
            report(Lang.t("This device has no notification settings page for apps."), true);
        }
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT < 33 || prefs.getBoolean("asked_notifications", false)
                || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED) return;
        prefs.edit().putBoolean("asked_notifications", true).apply();
        requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFY);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(req, permissions, results);
        if (notifyValue != null) notifyValue.setText(notificationsOn() ? Lang.t("On") : Lang.t("Off"));
    }

    private void confirmDefaults() {
        showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Restore default settings?"))
                .setMessage(Lang.t("Every setting on this page goes back to its default: display, controls and controller "
                        + "buttons, gameplay, sound, the second screen and launcher settings. Your mods and saves are not touched."))
                .setPositiveButton(Lang.t("Restore"), (d, w) -> {
                    SharedPreferences.Editor e = prefs.edit().remove("companion").remove(GameActivity.EXTRA_ENCOUNTERS)
                            .remove(GameActivity.ASPECT_RATIO).remove(TOUCH_CONTROLS)
                            .remove(PadMap.PREF).remove(WALLPAPER).remove(CHECK_FOR_UPDATES);
                    GameSettings.clear(e);
                    Cheats.reset(this);
                    e.apply();
                    setRequestedOrientation(GameSettings.launcherOrientation(prefs));
                    applyWallpaper();
                    report(Lang.t("Settings are back to their defaults."), false);
                    showPage(PAGE_SETTINGS, false);
                    if (settingsRow != null) settingsRow.requestFocus();
                })
                .setNegativeButton(android.R.string.cancel, null));
    }

    private void pageFiles() {
        LinearLayout col = column();
        header(col, Lang.t("Game Files"), null);
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = column();
        scroll.addView(list);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageHost.addView(col);
        gameStatus = Ff6Menu.text(this, gameMessage, 15, invalidGame ? Ff6Menu.ERROR : Ff6Menu.TEXT, false);
        gameStatus.setPadding(dp(8), 0, 0, dp(8));
        list.addView(gameStatus);
        setting(list, Lang.t("Choose game folder"), gamePath == null ? Lang.t("Not set") : new File(gamePath).getName(), v -> pickGameFolder());
        setting(list, Lang.t("Download from Steam…"), Lang.t("Experimental"), v -> fromSteam(false));
        setting(list, Lang.t("Repair from Steam"), Lang.t("Experimental"), v -> fromSteam(true));
        setting(list, Lang.t("Steam achievements"), Lang.t("Experimental"), v -> steamAchievements());
        setting(list, Lang.t("Steam Cloud saves"), Lang.t("Experimental"), v -> steamCloud());
        steamSessionValue = setting(list, "", "", v -> changeSteamSession());
        refreshSteamAccount();
        setting(list, setupDone() ? Lang.t("Run setup again") : Lang.t("Run setup"), "", v -> goTo(GAME));
        TextView size = setting(list, Lang.t("Repair game files"), "", v -> confirmRepair());
        setting(list, Lang.t("Report a problem"), Lang.t("On GitHub"), v -> reportProblem());
        setting(list, Lang.t("Download build log"), "", v -> downloadLog("Build log", DeviceBuild.logFile(this)));
        setting(list, Lang.t("Download game log"), "", v -> downloadLog("Game log", GameActivity.logFile(this)));
        TextView about = Ff6Menu.text(this, Lang.t("Repair deletes the downloaded mods and their extracted files, so the original "
                + "game plays until you choose mods again. Your saves are kept."), 13, Ff6Menu.LABEL, false);
        about.setPadding(dp(8), dp(10), 0, 0);
        list.addView(about);
        background(io, () -> {
            File home = Storage.modsHome(this), internal = ModsPrep.root(this);
            long bytes = treeSize(internal) + (home.equals(internal) ? 0
                    : treeSize(new File(home, "Mods")) + treeSize(new File(home, "Patches")));
            runOnUiThread(() -> {
                if (!isDestroyed()) size.setText(bytes == 0 ? Lang.t("No mods") : Lang.f("%s of mods", bytes < 1 << 20
                        ? Formatter.formatShortFileSize(this, bytes) : megabytesOrGigabytes(bytes)));
            });
        });
    }

    void refreshSteamAccount() {
        if (steamSessionValue == null || isFinishing() || isDestroyed()) return;
        boolean signedIn = steam.signedIn();
        Ff6Menu.Row row = (Ff6Menu.Row) steamSessionValue.getParent();
        row.label.setText(signedIn ? Lang.t("Sign out of Steam") : Lang.t("Sign in to Steam"));
        steamSessionValue.setText(signedIn ? Lang.t("End this session") : Lang.t("Experimental"));
    }

    private void changeSteamSession() {
        if (steam.signedIn()) {
            steam.signOut();
            refreshSteamAccount();
            report(Lang.t("Steam session ended."), false);
            return;
        }
        showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Sign in to Steam"))
                .setMessage(steamWarning() + " " + copyInstead())
                .setNegativeButton(Lang.t("Cancel"), null)
                .setPositiveButton(Lang.t("Continue"), (d, w) -> signInToSteam()));
    }

    /** Every Steam prompt says so: a whole sign-in, download and sync has not been tested. */
    private static String steamWarning() {
        return Lang.t("The Steam features are experimental and may not work.");
    }

    private static String copyInstead() {
        return Lang.t("Copying the game folder from your PC is recommended instead.");
    }

    private void signInToSteam() {
        steam.run(Lang.t("Sign in to Steam"), (session, progress) -> Lang.t("Signed in to Steam."), (result, ok) -> {
            report(result, !ok);
            updateState();
        });
        updateState();
    }

    private void fromSteam(boolean repair) {
        if (busy()) return;
        File storage = Storage.root(this);
        if (storage == null) {
            report(Lang.t("Device storage is unavailable."), true);
            return;
        }
        String selected = gamePath;
        if (selected == null) {
            String tree = prefs.getString("game_tree", null);
            if (repair && tree != null) selected = treeToPath(tree);
        }
        File managed = Storage.gameDir(this), target = selected == null ? managed : new File(selected);
        if (target.equals(managed) && Storage.missing(this)) {
            report(storageMissingMessage(this), true);
            return;
        }
        if (!target.equals(managed) && !canUseSharedFolder(target)) {
            report(Lang.t("Allow file access or choose a folder AtmaRecomp can write to."), true);
            return;
        }
        String title = repair ? Lang.t("Repair from Steam") : Lang.t("Download from Steam");
        showDialog(Ff6Menu.dialog(this).setTitle(title)
                .setMessage((repair ? Lang.t("Verify the original game files and repair missing or damaged data.")
                        : Lang.t("Download the 2015 FINAL FANTASY VI from your Steam library."))
                        + "\n\n" + steamWarning() + " " + copyInstead()
                        + "\n\n" + Lang.t("Your mods and saves stay in place. Steam may ask you to scan a QR code."))
                .setNegativeButton(Lang.t("Cancel"), null)
                .setPositiveButton(repair ? Lang.t("Verify and repair") : Lang.t("Continue"), (d, w) -> {
                    steam.run(title, (session, progress) -> SteamGameFiles.install(session, target, progress), (result, ok) -> {
                        if (ok) {
                            if (target.equals(managed)) prefs.edit().remove("game_tree").apply();
                            refreshGame(false);
                        }
                        report(result, !ok);
                        updateState();
                    });
                    updateState();
                }));
    }

    private void steamAchievements() {
        if (busy()) return;
        boolean signedIn = steam.signedIn();
        AlertDialog.Builder dialog = Ff6Menu.dialog(this).setTitle(Lang.t("Steam achievements"))
                .setMessage(Lang.t("After you sign in, achievements appear while you play and sync automatically. "
                        + "If Steam is unavailable, queued unlocks sync when you reconnect to the same account.")
                        + "\n\n" + steamWarning());
        if (signedIn) dialog.setPositiveButton(Lang.t("Close"), null);
        else dialog.setNegativeButton(Lang.t("Cancel"), null)
                .setPositiveButton(Lang.t("Sign in to Steam"), (d, w) -> signInToSteam());
        showDialog(dialog);
    }

    private void steamCloud() {
        if (busy()) return;
        if (!canAccessGame()) {
            report(Lang.t("Choose a verified game folder before using Steam Cloud."), true);
            return;
        }
        String folder = gamePath;
        showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Steam Cloud saves"))
                .setMessage(Lang.t("Choose which copy of the game's saves to keep. A different copy is backed up before replacement. "
                        + "Launcher Save States stay on this device.") + "\n\n" + steamWarning())
                .setNeutralButton(Lang.t("Cancel"), null)
                .setNegativeButton(Lang.t("Use Steam copy"), (d, w) -> transferSteamSave(folder, false))
                .setPositiveButton(Lang.t("Upload local copy"), (d, w) -> transferSteamSave(folder, true)));
    }

    private void transferSteamSave(String folder, boolean upload) {
        steam.run(Lang.t("Steam Cloud saves"), (session, progress) -> {
            progress.step(Lang.t("Checking local and Steam Cloud saves…"));
            return SteamCloudSaves.transfer(this, session, folder, upload);
        }, (result, ok) -> {
            if (ok && !upload) {
                latestRead = false;
                refreshParty();
                if (page == PAGE_STATES) showPage(page, false);
            }
            report(result, !ok);
            updateState();
        });
        updateState();
    }

    /** A copy of a log in Download/AtmaRecomp for a bug report, the app and device at its top. */
    private void downloadLog(String title, File file) {
        if (!file.isFile() || file.length() == 0) {
            report(Lang.f("The %s is empty: nothing to download yet.", Lang.t(title.toLowerCase(Locale.US))), false);
            return;
        }
        background(io, () -> {
            String saved = null, failure = null;
            try {
                saved = saveLog(title, file);
            } catch (IOException | RuntimeException error) {
                failure = PlayJob.describe(error);
            }
            String name = saved, readFailure = failure;
            runOnUiThread(() -> report(readFailure == null ? Lang.f("%1$s saved to %2$s.", Lang.t(title), logFolder() + "/" + name)
                    : Lang.f("Could not save the %s.", Lang.t(title.toLowerCase(Locale.US))) + " " + readFailure, readFailure != null));
        });
    }

    /** The logs' names in a sentence ("The game log is empty"); their titles name the saved files,
     *  so those stay English and are looked up where they show. */
    private static final String[] LOG_WORDS = {Lang.mark("game log"), Lang.mark("build log"), Lang.mark("Game log"),
            Lang.mark("Build log")};

    /** Download/AtmaRecomp: where logs are saved for a report. */
    private String logFolder() {
        return android.os.Environment.DIRECTORY_DOWNLOADS + "/" + getString(R.string.app_name);
    }

    /** IO thread: the log in Download/AtmaRecomp under a dated name, after BugReport's header (the
     *  app, the device, the chip and GPU). Returns the file's name. */
    private String saveLog(String title, File file) throws IOException {
        String name = getString(R.string.app_name) + " " + title.toLowerCase(Locale.US) + " "
                + new java.text.SimpleDateFormat("yyyy-MM-dd HHmmss", Locale.US).format(new Date()) + ".txt";
        android.content.ContentResolver cr = getContentResolver();
        Uri uri = null;
        try {
            android.content.ContentValues v = new android.content.ContentValues();
            v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, logFolder());
            v.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);
            uri = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IOException(Lang.t("Android did not create the file."));
            try (java.io.OutputStream out = cr.openOutputStream(uri)) {
                if (out == null) throw new IOException(Lang.t("Android did not open the file."));
                ReportZip.log(this, title, file, out);
            }
            v.clear();
            v.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, v, null, null);
            return name;
        } catch (IOException | RuntimeException error) {
            if (uri != null) try { cr.delete(uri, null, null); } catch (RuntimeException ignored) { }
            throw error;
        }
    }

    /** Report a problem: one zip in Download/AtmaRecomp (ReportZip: logs, settings, mod list and
     *  Android's crash records), then GitHub's form with the device and version filled in, where the
     *  player attaches it; or Share, to send it another way. */
    private void reportProblem() {
        report(Lang.t("Saving the report…"), false);
        background(io, () -> {
            ReportZip.Saved saved = null;
            String failure = null;
            try {
                saved = ReportZip.save(this, logFolder());
            } catch (IOException | RuntimeException error) {
                Log.w(BuildInfo.LOG_TAG, "Report not saved", error);
                failure = PlayJob.describe(error);
            }
            Uri link = BugReport.formLink(this);
            ReportZip.Saved zip = saved;
            String why = failure;
            runOnUiThread(() -> {
                report("", false);
                showReportDialog(zip, why, link);
            });
        });
    }

    /** "just now", "12 minutes ago", "today at 2:40 PM", "yesterday at 1:28 AM", "Dec 5 at 9:02 PM":
     *  enough for the player to tell whether the log is from the play that went wrong. */
    private String ago(long time) {
        long minutes = (System.currentTimeMillis() - time) / 60_000;
        if (minutes < 1) return Lang.t("just now");
        if (minutes < 60) return minutes == 1 ? Lang.t("a minute ago") : Lang.f("%d minutes ago", minutes);
        String clock = DateFormat.getTimeInstance(DateFormat.SHORT, Lang.locale()).format(new Date(time));
        if (android.text.format.DateUtils.isToday(time)) return Lang.f("today at %s", clock);
        if (android.text.format.DateUtils.isToday(time + 86_400_000L)) return Lang.f("yesterday at %s", clock);
        return Lang.f("%1$s at %2$s", DateFormat.getDateInstance(DateFormat.MEDIUM, Lang.locale()).format(new Date(time)), clock);
    }

    private void showReportDialog(ReportZip.Saved zip, String failure, Uri link) {
        if (isFinishing() || isDestroyed()) return;
        String account = " " + Lang.t("You need a free GitHub account.");
        String message = zip == null
                ? Lang.t("Could not save the report.") + " " + failure + "\n\n"
                        + Lang.t("GitHub opens next, with your device and version filled in. Say what happened.") + account
                : Lang.f("Saved in %s:", logFolder()) + "\n• " + zip.name() + "\n\n"
                        + Lang.t("Inside: the logs, your settings and mod list, and Android's crash records. "
                        + "No saves, passwords or Steam sign-in.") + "\n"
                        + (zip.gameLogTime() > 0 ? Lang.f("The game log is from your last play, %s.", ago(zip.gameLogTime()))
                        : Lang.t("There is no game log yet.")) + "\n\n"
                        + Lang.t("GitHub opens next, with your device and version filled in. Say what happened, then attach "
                        + "this file.") + account;
        AlertDialog.Builder b = Ff6Menu.dialog(this).setTitle(Lang.t("Report a problem"))
                .setMessage(message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(Lang.t("Open GitHub"), (d, w) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, link).addCategory(Intent.CATEGORY_BROWSABLE));
                    } catch (ActivityNotFoundException unavailable) {
                        getSystemService(ClipboardManager.class).setPrimaryClip(
                                ClipData.newPlainText(Lang.t("Report a problem"), link.toString()));
                        showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("No web browser"))
                                .setMessage(Lang.t("The form's link is copied. Open it in a browser:") + "\n" + link)
                                .setPositiveButton(android.R.string.ok, null));
                    }
                });
        if (zip != null) b.setNeutralButton(Lang.t("Share"), null);
        AlertDialog d = showDialog(b);
        // Share keeps the dialog, so Open GitHub is still there afterwards.
        if (d != null && zip != null) d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM, zip.uri())
                    .putExtra(Intent.EXTRA_SUBJECT, zip.name())
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newRawUri(zip.name(), zip.uri()));
            try {
                startActivity(Intent.createChooser(send, Lang.t("Share")));
            } catch (ActivityNotFoundException unavailable) {
                report(Lang.f("Saved in %s:", logFolder()) + " " + zip.name(), false);
            }
        });
    }

    /** A log's end in a scrolling dialog, with Copy for a bug report. */
    private void showLog(String title, File file) {
        background(io, () -> {
            String end = file.isFile() ? GameActivity.tail(file, 24 * 1024) : "";
            // from a whole line: PrivatePaths would not recognize half a path
            if (file.length() > 24 * 1024) end = end.substring(end.indexOf('\n') + 1);
            String text = new PrivatePaths(this).hide(end.trim());
            String header = text.isEmpty() ? "" : BugReport.header(this, title, file);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                TextView t = Ff6Menu.text(this, text.isEmpty() ? Lang.t("Nothing here yet.") : text, 11, Ff6Menu.TEXT, false);
                t.setTypeface(Typeface.MONOSPACE);
                t.setShadowLayer(0, 0, 0, 0);
                t.setTextIsSelectable(true);
                t.setPadding(dp(18), dp(8), dp(18), dp(8));
                ScrollView sv = new ScrollView(this);
                sv.addView(t);
                sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
                AlertDialog.Builder b = Ff6Menu.dialog(this).setTitle(Lang.t(title)).setView(sv)
                        .setPositiveButton(Lang.t("Close"), null);
                if (!text.isEmpty()) b.setNeutralButton(Lang.t("Copy"), (d, w) -> {
                    getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(title, header + text));
                    report(Lang.f("%s copied.", Lang.t(title)), false);
                });
                showDialog(b);
            });
        });
    }

    private void confirmRepair() {
        showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Repair game files?"))
                .setMessage(Lang.t("Every downloaded mod and its extracted files are deleted, and the game runs without mods "
                        + "until you choose some again. Your saves are not touched."))
                .setPositiveButton(Lang.t("Repair"), (d, w) -> repair())
                .setNegativeButton(android.R.string.cancel, null));
    }

    /** Mods never change the game folder (they are overlays in app storage): removing them, the
     *  selection and the profile is the repair. The game folder is checked again. */
    private void repair() {
        if (busy()) return;
        PlayJob.get().clear();
        repairing = true;
        updateState();
        report(Lang.t("Repairing…"), false);
        background(work, () -> {
            File root = ModsPrep.root(this);
            boolean removed = true;
            for (String name : new String[] {"Mods", "Patches", "cache", "profile.txt"}) {
                File file = new File(root, name);
                ModsPrep.deleteTree(file);
                removed &= !file.exists();
            }
            File home = Storage.modsHome(this);
            if (!home.equals(root)) for (String name : new String[] {"Mods", "Patches"}) {   // on the SD card
                File file = new File(home, name);
                ModsPrep.deleteTree(file);
                removed &= !file.exists();
            }
            boolean reset = ModsPrep.saveSelection(this, Collections.emptySet());
            boolean ok = removed && reset;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                repairing = false;
                art = null;
                report(ok ? Lang.t("Mods removed. The original game is selected; your saves are kept.")
                        : Lang.t("Repair could not remove all mod files or reset the selection. Try again."), !ok);
                refreshGame(false);
                if (page == PAGE_FILES) showPage(PAGE_FILES, false);
                if (filesRow != null) filesRow.requestFocus();
            });
        });
    }

    private static long treeSize(File f) {
        File[] kids = f.listFiles();
        if (kids == null) return f.isFile() ? f.length() : 0;
        long n = 0;
        for (File k : kids) n += treeSize(k);
        return n;
    }

    /** Work off the UI thread; quietly dropped once the screen is gone. */
    private static void background(ExecutorService executor, Runnable task) {
        try {
            executor.execute(task);
        } catch (java.util.concurrent.RejectedExecutionException closed) {
            // the launcher closed
        }
    }

    private LinearLayout column() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        return c;
    }

    // ---- first-run setup ----------------------------------------------------------------------

    private void renderSetup() {
        FrameLayout frame = frame();
        LinearLayout root = column();
        root.setBackground(Ff6Menu.window(this));
        int edge = dp(tallHome ? 12 : 26);
        root.setPadding(edge, dp(16), edge, dp(12));
        FrameLayout.LayoutParams wp = new FrameLayout.LayoutParams(-1, -1);
        int margin = dp(tallHome ? 8 : 36);
        wp.setMargins(margin, dp(16), margin, dp(16));
        frame.addView(root, wp);

        LinearLayout steps = new LinearLayout(this);
        steps.setGravity(Gravity.CENTER_VERTICAL);
        String[] names = {Lang.t("Game folder"), Lang.t("Preset"), Lang.t("Play")};
        for (int i = 0; i < names.length; i++) {
            if (i > 0) {
                View line = new View(this);
                line.setBackgroundColor(i <= setupStep ? Ff6Menu.GOLD : 0x50D8BC74);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(tallHome ? 10 : 28), Math.max(1, dp(2)));
                lp.setMargins(dp(8), 0, dp(8), 0);
                steps.addView(line, lp);
            }
            TextView t = Ff6Menu.text(this, (i < setupStep ? "✓ " : (i + 1) + "  ") + names[i], 13,
                    i == setupStep ? Ff6Menu.GOLD : i < setupStep ? Ff6Menu.TEXT : Ff6Menu.DISABLED, i == setupStep);
            if (tallHome) {
                t.setMaxLines(2);
                t.setEllipsize(TextUtils.TruncateAt.END);
                steps.addView(t, new LinearLayout.LayoutParams(0, -2, i == 0 ? 1.4f : 1f));
            } else steps.addView(t);
        }
        root.addView(steps);
        String[] headings = {Lang.t("Choose your game folder"), Lang.t("Choose a preset"), Lang.t("Ready to play")};
        TextView heading = Ff6Menu.title(this, headings[setupStep], 26);
        heading.setPadding(0, dp(6), 0, dp(4));
        root.addView(heading);
        setupHeading = heading;

        LinearLayout contents = column();
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(contents);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setupScroll = scroll;
        setupProgress = new PlayProgressView(this, actions);
        root.addView(setupProgress, new LinearLayout.LayoutParams(-1, 0, 1));
        setupStatus = text(setupMessage, 14, Ff6Menu.TEXT);
        setupStatus.setMaxLines(4);
        setupStatus.setEllipsize(TextUtils.TruncateAt.END);
        setupStatus.setVisibility(setupMessage.isEmpty() ? View.GONE : View.VISIBLE);
        root.addView(setupStatus);

        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        setupFooter = footer;
        if (setupStep > GAME) {
            backButton = button(Lang.t("Back"));
            backButton.setOnClickListener(v -> {
                if (!debounce()) goTo(setupStep - 1);
            });
            footer.addView(backButton);
        } else {
            backButton = button(Lang.t("Cancel"));
            backButton.setOnClickListener(v -> {
                if (!debounce()) goTo(HOME);
            });
            footer.addView(backButton);
        }
        footer.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        if (setupStep < READY) {
            nextButton = button(Lang.t("Next"));
            Ff6Menu.accent(nextButton);
            nextButton.setOnClickListener(v -> {
                if (!debounce()) nextStep();
            });
            footer.addView(nextButton, spaced());
        } else {
            setupPlay = button(Lang.t("Play"));
            Ff6Menu.accent(setupPlay);
            setupPlay.setOnClickListener(v -> {
                if (!debounce()) play(null);
            });
            footer.addView(setupPlay, spaced());
        }
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(-1, -2);
        fp.topMargin = dp(8);
        root.addView(footer, fp);

        switch (setupStep) {
            case GAME:
                String[] how = {Lang.t("On your PC, in Steam: right-click FINAL FANTASY VI › Manage › Browse local files."),
                        Lang.t("Copy that whole folder to this device's internal storage, for example into Games."),
                        Lang.t("Press Choose game folder, open the folder you copied, then Use this folder › Allow.")};
                for (int i = 0; i < how.length; i++) checkItem(contents, String.valueOf(i + 1), Ff6Menu.GOLD, null, how[i]);
                LinearLayout pick = new LinearLayout(this);
                pick.setGravity(Gravity.CENTER_VERTICAL);
                pickGame = button(Lang.t("Choose game folder"));
                pickGame.setOnClickListener(v -> {
                    if (!debounce()) pickGameFolder();
                });
                pick.addView(pickGame);
                Button help = button(Lang.t("Help copying"));
                help.setOnClickListener(v -> {
                    if (!debounce()) copyHelp();
                });
                pick.addView(help, spaced());
                Button steamDownload = button(Lang.t("Download from Steam (experimental)…"));
                steamDownload.setOnClickListener(v -> { if (!debounce()) fromSteam(false); });
                pick.addView(steamDownload, spaced());
                LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-2, -2);
                pp.topMargin = dp(8);
                contents.addView(pick, pp);
                gameStatus = text("", 15, Ff6Menu.LABEL);
                gameStatus.setPadding(0, dp(8), 0, 0);
                contents.addView(gameStatus);
                showGameStatus();
                accessNote = text(Lang.t("One more thing: the game reads its files straight from that folder, so Android asks "
                        + "you to allow \"All files access\" for AtmaRecomp. Press Allow access."), 15, Ff6Menu.GOLD);
                contents.addView(accessNote);
                break;
            case PRESET:
                // a first setup with nothing chosen yet opens on a preset, so its pictures show first
                if (highlightedPreset == null) highlightedPreset = !setupDone() && ModsPrep.loadSelection(this).isEmpty()
                        ? firstPreset() : currentPreset();
                new PresetPicker(this, io, contents, highlightedPreset, !ModsPrep.loadSelection(this).isEmpty(),
                        name -> highlightedPreset = name);
                break;
            case READY:
                // what Play does, in the stages its progress shows (Mods, Build, Start)
                TextView press = text(Lang.t("Press Play to get started"), 16, Ff6Menu.TEXT);
                contents.addView(press);
                modsStatus = checkItem(contents, "1", Ff6Menu.GOLD, Lang.t("Get your mods ready"), "");
                refreshMods();
                boolean built = DeviceBuild.hasLibrary(this);
                checkItem(contents, "2", Ff6Menu.GOLD, built ? Lang.t("Check the game build") : Lang.t("Build the game"),
                        built ? Lang.t("Already built on this device: a few seconds.")
                        : Lang.t("Build time depends on this device. Choose Fast or Screen off when it starts."));
                checkItem(contents, "3", Ff6Menu.GOLD, Lang.t("Start FINAL FANTASY VI"), Lang.t("Your saves stay in your game folder."));
                long free = freeSpace();
                if (!built && free < SETUP_BYTES) {
                    checkItem(contents, "!", Ff6Menu.ERROR, Lang.t("Low on space"), Lang.f("Only %1$s is free, and the first "
                            + "build needs about %2$s. Free up some space first.", Formatter.formatShortFileSize(this, free),
                            gigabytes(SETUP_BYTES))).setTextColor(Ff6Menu.ERROR);
                }
                break;
        }
        setContentView(frame);
    }

    private LinearLayout.LayoutParams spaced() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(10);
        return lp;
    }

    private GameActivity.AspectRatio aspectRatio() {
        return GameActivity.AspectRatio.read(prefs.getString(GameActivity.ASPECT_RATIO, null));
    }

    private void goTo(int step) {
        if (busy()) return;
        PlayJob.get().clear();
        setupStep = step;
        setupMessage = "";
        if (step == HOME) prefs.edit().remove(SETUP_STEP).apply();
        else prefs.edit().putInt(SETUP_STEP, step).apply();
        render();
    }

    private void nextStep() {
        if (setupStep == GAME && gamePath != null) {
            // asked here, while the folder is on the player's mind, not as a surprise at Play; the
            // step's note already says why, so the system page is the one thing left to do
            if (canAccessGame()) goTo(PRESET);
            else openAccessSettings("setup", null);
        } else if (setupStep == PRESET) {
            ArrayList<String> before = new ArrayList<>(ModsPrep.loadSelection(this));
            if (!applyPreset()) return;
            // a preset is complete as it is; "Customize mods" goes through the groups one at a time
            if (PresetPicker.OWN.equals(highlightedPreset)) {
                beforeCustomize = before;
                openSetupMods();
            } else {
                goTo(READY);
            }
        }
    }

    private String currentPreset() {
        Set<String> saved = ModsPrep.loadSelection(this);
        if (saved.isEmpty()) return PresetPicker.OWN;
        AtmaOrder order = AtmaOrder.get(this);
        for (var entry : AtmaPresets.get(this).presets.entrySet()) {
            if (saved.equals(order.preset(entry.getValue()))) return entry.getKey();
        }
        return PresetPicker.KEEP;
    }

    private String firstPreset() {
        var names = AtmaPresets.get(this).presets.keySet();
        return names.isEmpty() ? PresetPicker.OWN : names.iterator().next();
    }

    private boolean applyPreset() {
        if (PresetPicker.KEEP.equals(highlightedPreset)) return true;
        var values = AtmaPresets.get(this).presets.get(highlightedPreset);
        Set<String> selection = values == null ? Collections.emptySet() : AtmaOrder.get(this).preset(values);
        if (!selection.equals(ModsPrep.loadSelection(this)) && !ModsPrep.saveSelection(this, selection)) {
            report(Lang.t("Could not save your mod choices. Check available storage."), true);
            return false;
        }
        return true;
    }

    private void pickGameFolder() {
        if (busy() || afterGameCheck(this::pickGameFolder)) return;
        open(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_GAME_TREE, Lang.t("This device has no folder picker."));
    }

    private void open(Intent intent, int request, String missing) {
        try {
            startActivityForResult(intent, request);
        } catch (ActivityNotFoundException error) {
            report(missing, true);
        }
    }

    private void openSetupMods() {
        if (busy()) return;
        Intent intent = new Intent(this, ModsActivity.class).putExtra(ModsActivity.EXTRA_SETUP, true);
        if (canAccessGame()) intent.putExtra(ModsActivity.EXTRA_GAME, gamePath);
        startActivityForResult(intent, REQ_SETUP_MODS);
    }

    /** A message under the page (or the setup); errors stay, the rest fades after a while. */
    private void report(String message, boolean error) {
        if (setupStep == HOME) {
            statusMessage = message;
            statusError = error;
            showBanner();
        } else {
            setupMessage = message;
            if (setupStatus != null) {
                setupStatus.setText(message);
                setupStatus.setTextColor(error ? Ff6Menu.ERROR : Ff6Menu.TEXT);
                setupStatus.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
            }
        }
        if (!error && !message.isEmpty()) ui.postDelayed(() -> {
            if (message.equals(setupStep == HOME ? statusMessage : setupMessage)) report("", false);
        }, 8000);
    }

    private void showBanner() {
        if (banner == null) return;
        banner.setText(statusMessage);
        banner.setVisibility(statusMessage.isEmpty() ? View.GONE : View.VISIBLE);
        GradientDrawable b = new GradientDrawable();
        b.setColor(statusError ? 0x40FF5A50 : 0x26F2CF6E);
        b.setStroke(Math.max(1, dp(1)), statusError ? 0x90FF8A80 : 0x60D8BC74);
        b.setCornerRadius(dp(8));
        banner.setBackground(b);
    }

    /** One dialog at a time: a new one replaces any still showing (no stacks from fast taps). */
    private AlertDialog showDialog(AlertDialog.Builder b) {
        if (isFinishing() || isDestroyed()) return null;
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        dialog = Ff6Menu.show(b);
        return dialog;
    }

    private void confirmStop() {
        if (!job.running() || job.canceling) return;
        showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Stop preparing the game?"))
                .setMessage(job.stage == PlayJob.BUILD
                        ? Lang.t("The build stops now. Steps that already finished are kept, so the next Play does not "
                        + "repeat them.")
                        : Lang.t("Downloads and extraction stop now. Finished files are kept."))
                .setPositiveButton(Lang.t("Stop"), (d, w) -> PlayJob.get().cancel())
                .setNegativeButton(Lang.t("Keep going"), null));
    }

    private final PlayProgressView.Actions actions = new PlayProgressView.Actions() {
        @Override public void stop() {
            confirmStop();
        }

        @Override public void retry() {
            if (debounce()) return;
            PlayJob.Request last = PlayJob.get().lastRequest();
            PlayJob.get().clear();
            play(last == null ? null : last.autoload());
        }

        @Override public void log() {
            showLog("Build log", DeviceBuild.logFile(MainActivity.this));
        }

        @Override public void start() {
            if (!debounce()) startReady(true);
        }

        @Override public void dismiss() {
            PlayJob.get().clear();
            focusHome();
        }
    };

    // ---- the controller ------------------------------------------------------------------------

    private boolean inside(View parent, View child) {
        for (ViewParent p = child == null ? null : child.getParent(); p != null; p = p.getParent()) {
            if (p == parent) return true;
        }
        return false;
    }

    /** A controller works the menus: A chooses, B goes back, Start plays; left and right move
     *  between the commands and the page. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int key = e.getKeyCode();
        View focus = getCurrentFocus();
        if (key == KeyEvent.KEYCODE_BUTTON_A || key == KeyEvent.KEYCODE_BUTTON_B || key == KeyEvent.KEYCODE_BUTTON_START) {
            if (e.getAction() == KeyEvent.ACTION_UP && e.getRepeatCount() == 0) {
                if (key == KeyEvent.KEYCODE_BUTTON_B) onBackPressed();
                else if (key == KeyEvent.KEYCODE_BUTTON_START) {
                    if (welcomeBegin != null) welcomeBegin.performClick();
                    else if (hero != null) hero.performClick();
                    else if (setupPlay != null && setupPlay.isEnabled()) setupPlay.performClick();
                } else if (focus != null && focus.isEnabled()) focus.performClick();
                else if (focus == null && welcomeBegin != null) welcomeBegin.performClick();
            }
            return true;
        }
        // a setting with values: left and right change it (B goes back to the commands)
        if ((key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) && focus instanceof Ff6Menu.Row) {
            SettingRow s = settingFor(focus);
            if (s != null && s.options != null) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) s.step(key == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                return true;
            }
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && pageHost != null && focus != null
                && (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) && inside(pageHost, focus)) {
            View next = focus.focusSearch(key == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN);
            if (next == null || !inside(pageHost, next)) return true;      // the list's ends: stay on the page
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && pageHost != null && focus != null) {
            View side = pageHost.getVisibility() == View.VISIBLE ? pageHost : progress;
            if (key == KeyEvent.KEYCODE_DPAD_LEFT && inside(side, focus)) {
                View next = focus.focusSearch(View.FOCUS_LEFT);
                if (next == null || !inside(side, next)) {
                    Ff6Menu.Row row = job.status == PlayJob.Status.IDLE ? rowFor(page) : hero;
                    if (row != null && row.isFocusable()) row.requestFocus();
                    else hero.requestFocus();
                    return true;
                }
            }
            if (!tallHome && key == KeyEvent.KEYCODE_DPAD_RIGHT && !inside(side, focus)) {
                if (side == progress && progress.primary().requestFocus()) return true;
                if (side == pageHost && pageHost.requestFocus(View.FOCUS_DOWN)) return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onBackPressed() {
        if (job.running()) {
            confirmStop();
            return;
        }
        if (job.status != PlayJob.Status.IDLE) {
            PlayJob.get().clear();
            focusHome();
            return;
        }
        if (loadingSave) return;
        if (welcome) super.onBackPressed();         // leaves the app; the welcome shows again next time
        else if (setupStep > GAME) goTo(setupStep - 1);
        else if (setupStep == GAME) goTo(HOME);
        else if (page == PAGE_CONTROLS) backToSettings();
        else if (pageHost != null && inside(pageHost, getCurrentFocus())) {
            Ff6Menu.Row row = rowFor(page);
            if (row != null) row.requestFocus();
        } else if (page != PAGE_PARTY) {
            Ff6Menu.Row row = rowFor(page);
            showPage(PAGE_PARTY, true);
            if (row != null) {
                row.requestFocus();
                choose(row);
            }
        } else super.onBackPressed();
    }

    // ---- the activity ---------------------------------------------------------------------------

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("highlighted_preset", highlightedPreset);
        state.putBoolean("welcome", welcome);
        state.putInt("page", page);
        state.putString("pending_access", pendingAccess);
        state.putString("pending_autoload", pendingAutoload);
        state.putString("autoload_next", autoloadNext);
        state.putStringArrayList("before_customize", beforeCustomize);
        super.onSaveInstanceState(state);
    }

    /** Moving to another screen or density: lay out again. A controller plugged in changes nothing. */
    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        int diff = config.diff(shownConfig);
        shownConfig = new Configuration(config);
        if ((diff & (ActivityInfo.CONFIG_ORIENTATION | ActivityInfo.CONFIG_SCREEN_SIZE | ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE
                | ActivityInfo.CONFIG_SCREEN_LAYOUT | ActivityInfo.CONFIG_DENSITY | ActivityInfo.CONFIG_UI_MODE)) != 0) {
            // Rebuild for the new shape without sending the cursor back to Play.
            View focus = getCurrentFocus();
            int row = settingRows.indexOf(settingFor(focus));
            boolean touch = pageHost != null && pageHost.isInTouchMode();
            if (row < 0 && touch && launcherOrientationRow != null
                    && launcherOrientationRow.row.getLocalVisibleRect(new android.graphics.Rect()))
                row = settingRows.indexOf(launcherOrientationRow);
            render();
            if (row >= 0 && row < settingRows.size()) {
                View target = settingRows.get(row).row;
                target.post(() -> {
                    if (!touch) target.requestFocus();
                    target.requestRectangleOnScreen(new android.graphics.Rect(0, 0, target.getWidth(), target.getHeight()), true);
                });
            }
        }
    }

    /** This screen is the app's exported entry point: any app can start it. The developer shortcut
     *  that starts the game from outside (autoplay, autoload) works only in a debuggable build. */
    private void dropOutsideRequests(Intent intent) {
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) return;
        intent.removeExtra("autoplay");
        intent.removeExtra(GameActivity.EXTRA_AUTOLOAD);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        dropOutsideRequests(intent);
        if (intent.getBooleanExtra(EXTRA_START_READY, false)) startReadyAsked = true;
        intent.removeExtra(EXTRA_START_READY);
        if (intent.getBooleanExtra("autoplay", false)) getIntent().putExtra("autoplay", true);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SETUP_MODS) {
            // backed out of Customize: the choices from before it, not the original game it started from
            if (res != RESULT_OK && beforeCustomize != null) ModsPrep.saveSelection(this, new LinkedHashSet<>(beforeCustomize));
            beforeCustomize = null;
            highlightedPreset = currentPreset();
            if (res == RESULT_OK) goTo(READY);      // customized: Play is the last step, on its own page
            else render();
            return;
        }
        if (res != RESULT_OK) return;
        if (req == REQ_MODS_AND_PLAY) {
            String autoload = autoloadNext;
            autoloadNext = null;
            if (!checkingGame && gamePath != null) play(autoload);
            else getIntent().putExtra("autoplay", true).putExtra(GameActivity.EXTRA_AUTOLOAD, autoload);
        } else if (req == REQ_GAME_TREE && data != null && data.getData() != null) {
            verifyPickedFolder(data.getData());
        } else if (req == REQ_STORAGE_TREE && data != null && data.getData() != null) {
            pickedStorageFolder(data.getData());
        }
    }

    /** Verify a candidate with the picker's grant before replacing the current game folder. */
    private void verifyPickedFolder(Uri uri) {
        int check = ++gameChecks;
        checkingGame = true;
        updateState();
        report(Lang.t("Checking the selected folder…"), false);
        background(io, () -> {
            String path = null, summary = null;
            String failure = null;
            try {
                path = treeToPath(uri.toString());
                if (path == null) {
                    failure = Lang.t("Choose the game folder in internal storage.");
                } else {
                    GameFiles.Result result = GameFiles.checkTree(getContentResolver(), uri);
                    if (!result.ok()) failure = result.advice();
                    else summary = Lang.t("Game folder verified") + "\n" + result.describe();
                }
            } catch (RuntimeException error) {
                failure = Lang.t("Could not read that folder. Choose the 2015 Steam game folder.");
            }
            String rejected = failure, verifiedPath = path, verifiedSummary = summary;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || check != gameChecks) return;
                checkingGame = false;
                if (rejected != null) {
                    afterCheck = null;
                    updateState();
                    report(rejected, true);
                    return;
                }
                try {
                    getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (SecurityException error) {
                    afterCheck = null;
                    updateState();
                    report(Lang.t("Could not keep access to that folder. Choose it again."), true);
                    return;
                }
                String old = prefs.getString("game_tree", null);
                prefs.edit().putString("game_tree", uri.toString()).apply();
                if (old != null && !old.equals(uri.toString())) {
                    try {
                        getContentResolver().releasePersistableUriPermission(Uri.parse(old), Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (SecurityException ignored) {
                        // The previous grant is already gone.
                    }
                }
                report("", false);
                PlayJob.get().clear();
                applyGameCheck(verifiedPath, verifiedSummary, false, false);
            });
        });
    }

    @Override protected void onStart() {
        super.onStart();
        PlayJob.get().listen(this);
    }

    @Override protected void onStop() {
        PlayJob.get().unlisten(this);
        super.onStop();
    }

    /** A game's menu: the whole screen, the system bars a swipe away. */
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

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) {
            immersive();
            showAvailableUpdate();
        }
    }

    private void checkForUpdate() {
        if (updateCheckStarted || !prefs.getBoolean(CHECK_FOR_UPDATES, true)) return;
        updateCheckStarted = true;
        String installed = BuildInfo.versionName(this);
        background(updateIo, () -> {
            try {
                AppUpdate update = AppUpdate.latest(installed);
                if (update != null) ui.post(() -> {
                    availableUpdate = update;
                    showAvailableUpdate();
                });
            } catch (IOException | JSONException unavailable) {
                Log.d(BuildInfo.LOG_TAG, "Could not check for an app update: " + unavailable.getMessage());
            }
        });
    }

    private void showAvailableUpdate() {
        if (availableUpdate == null || !resumed || !hasWindowFocus() || busy()
                || isFinishing() || isDestroyed() || !prefs.getBoolean(CHECK_FOR_UPDATES, true)) return;
        AppUpdate update = availableUpdate;
        availableUpdate = null;
        offerUpdate(update);
    }

    /** "Update available". With an APK in the release, Update now installs it here; otherwise the
     *  release page opens. */
    private void offerUpdate(AppUpdate update) {
        String installed = BuildInfo.versionName(this);
        AlertDialog.Builder b = Ff6Menu.dialog(this).setTitle(Lang.t("Update available"))
                .setNegativeButton(Lang.t("Later"), null);
        if (update.apkUrl() == null) {
            showDialog(b.setMessage(Lang.f("AtmaRecomp %1$s is available on GitHub.\nInstalled version: %2$s", update.tag(), installed))
                    .setPositiveButton(Lang.t("View release"), (d, w) -> openRelease(update)));
            return;
        }
        StringBuilder m = new StringBuilder(Lang.f("AtmaRecomp %1$s is available.\nInstalled version: %2$s", update.tag(), installed));
        if (update.apkSize() > 0) m.append('\n').append(Lang.f("Download: %s", Formatter.formatShortFileSize(this, update.apkSize())));
        m.append("\n\n").append(Lang.t("Your saves, settings and mods are kept."));
        if (!getPackageManager().canRequestPackageInstalls()) m.append("\n\n")
                .append(Lang.t("The first time, Android asks you to let AtmaRecomp install apps. Allow it, then go back to finish the update."));
        if (gameAlive()) m.append("\n\n").append(Lang.t("The game is still open in the background. Updating closes it, so save first."));
        AlertDialog d = showDialog(b.setMessage(m)
                .setNeutralButton(Lang.t("What's new"), null)
                .setPositiveButton(Lang.t("Update now"), (x, w) -> startUpdate(update)));
        // What's new keeps the question open for the return from the browser.
        if (d != null) d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> openRelease(update));
    }

    private void openRelease(AppUpdate update) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(update.releaseUrl())));
        } catch (ActivityNotFoundException unavailable) {
            showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Open this release in a browser"))
                    .setMessage(update.releaseUrl()).setPositiveButton(android.R.string.ok, null));
        }
    }

    /** Update now: the download with its bar, then Android's own install prompt (updateAnswer). */
    private void startUpdate(AppUpdate update) {
        if (updating || busy()) return;
        InstallProgressView view = new InstallProgressView(this);
        view.setPadding(dp(24), dp(14), dp(24), dp(4));
        view.show(Lang.t("Downloading"), 0, "");
        AlertDialog d = showDialog(Ff6Menu.dialog(this).setTitle(Lang.f("Updating to %s", update.tag()))
                .setView(view)
                .setCancelable(false)
                .setNegativeButton(Lang.t("Cancel"), (x, w) -> updateCanceled = true));
        if (d == null) return;
        if (d.getWindow() != null) d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        updating = true;
        updatePrompted = false;
        updateCanceled = false;
        installing = update;
        updateProgress = view;
        background(updateIo, () -> {
            try {
                AppInstaller.downloadAndInstall(this, update, (done, total) -> ui.post(() -> {
                    if (updateProgress != view) return;
                    view.show(Lang.t("Downloading"), total > 0 ? (int) (done * 100 / total) : 0, total > 0
                            ? Lang.f("%1$s of %2$s", Formatter.formatShortFileSize(this, done), Formatter.formatShortFileSize(this, total))
                            : Formatter.formatShortFileSize(this, done));
                }), () -> updateCanceled);
                ui.post(() -> {
                    if (updateProgress == view) view.busy(Lang.t("Installing…"));
                });
            } catch (AppInstaller.Canceled canceled) {
                ui.post(() -> {
                    updateDone();
                    report(Lang.t("Update canceled."), false);
                });
            } catch (IOException | RuntimeException error) {
                Log.w(BuildInfo.LOG_TAG, "App update failed", error);
                String why = error instanceof AppInstaller.Mismatch
                        ? Lang.t("The downloaded file did not match the release, so nothing was installed. Try again.")
                        : noSpace(error) ? spaceNeeded(update)
                        : Lang.t("The update could not be downloaded. Check the internet connection and try again.");
                ui.post(() -> updateFailed(update, why));
            }
        });
    }

    private static boolean noSpace(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            String s = String.valueOf(e.getMessage());
            if (s.contains("ENOSPC") || s.contains("No space") || s.contains("allocate")) return true;
        }
        return false;
    }

    private String spaceNeeded(AppUpdate update) {
        return Lang.f("There isn't enough free space for the update. Free up %s and try again.",
                Formatter.formatShortFileSize(this, Math.max(update.apkSize(), 1)));
    }

    /** STATUS_PENDING_USER_ACTION brings Android's prompt; SUCCESS ends this process as the app is replaced. */
    private void updateAnswer(Intent answer) {
        int status = answer.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String detail = answer.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        Log.i(BuildInfo.LOG_TAG, "App update status " + status + (detail != null ? ": " + detail : ""));
        if (status == PackageInstaller.STATUS_SUCCESS) return;
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent prompt = Build.VERSION.SDK_INT >= 33 ? answer.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                    : answer.getParcelableExtra(Intent.EXTRA_INTENT);
            if (prompt != null) {
                try {
                    startActivity(prompt);
                    updatePrompted = true;
                    return;
                } catch (ActivityNotFoundException | SecurityException unavailable) {
                    Log.w(BuildInfo.LOG_TAG, "No install prompt", unavailable);
                }
            }
        }
        AppUpdate update = installing;
        updateDone();
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            report(Lang.t("Update canceled."), false);
            return;
        }
        if (update == null) return;
        String why = status == PackageInstaller.STATUS_FAILURE_CONFLICT || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE
                ? Lang.t("Android could not install the update over this copy of AtmaRecomp, because it was signed differently. Your current version still works.")
                : status == PackageInstaller.STATUS_FAILURE_STORAGE ? spaceNeeded(update)
                : Lang.f("Android could not install the update: %s", detail != null ? detail : String.valueOf(status));
        updateFailed(update, why);
    }

    private void updateDone() {
        updating = false;
        updatePrompted = false;
        installing = null;
        updateProgress = null;
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
    }

    private void updateFailed(AppUpdate update, String why) {
        updateDone();
        showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Update failed"))
                .setMessage(why)
                .setNegativeButton(Lang.t("Later"), null)
                .setNeutralButton(Lang.t("View release"), (d, w) -> openRelease(update))
                .setPositiveButton(Lang.t("Try again"), (d, w) -> startUpdate(update)));
    }

    /** The game's process still running (in Recents), which an update would end. */
    private boolean gameAlive() {
        List<ActivityManager.RunningAppProcessInfo> processes = getSystemService(ActivityManager.class).getRunningAppProcesses();
        if (processes == null) return false;
        for (ActivityManager.RunningAppProcessInfo p : processes) {
            if ((getPackageName() + ":game").equals(p.processName)) return true;
        }
        return false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (updating && updatePrompted) updateDone();
        immersive();
        PlayJob.get().launcherVisible(true);
        getSystemService(NotificationManager.class).cancel(DONE_NOTIFICATION);
        refreshMods();
        // The game process writes cheats separately, even when no other setting changed.
        if (cheatsRow != null) refreshCheats(Cheats.load(this));
        if (GameSettings.takeFromGame(this, prefs)) refreshSettings();
        if (Lang.use(this, GameSettings.LANGUAGE.get(prefs))) languageChanged();
        if (notifyValue != null) notifyValue.setText(notificationsOn() ? Lang.t("On") : Lang.t("Off"));
        refreshSteamAccount();
        boolean access = canAccessGame();
        if (access != hadAccess) {                  // read without access, the names and art were empty
            hadAccess = access;
            names = null;
            art = null;
            latestRead = false;
        }
        updateState();                              // "All files access" may have changed meanwhile
        if (!checkingGame && SystemClock.elapsedRealtime() - lastGameCheck > RECHECK_GAME_MS) refreshGame(true);
        else if (setupStep == HOME) refreshParty();     // back from Mods: Play's line on any page
        applyWallpaper();
        resumePending();
        // woken after a Screen off build: the ready launcher, not the black cover
        if (darkScreen != null && job.status == PlayJob.Status.READY) darkScreen.dismiss();
        startReady(startReadyAsked);
        startReadyAsked = false;
        buildMode();                                // back during a build that has not been asked yet
        offerShiftedBuild();
        checkForUpdate();
        showAvailableUpdate();
    }

    @Override
    protected void onPause() {
        resumed = false;
        PlayJob.get().launcherVisible(false);
        super.onPause();
    }

    // ---- Play -----------------------------------------------------------------------------------

    @Override
    public void changed(PlayJob.State s) {
        PlayJob.State before = job;
        job = s;
        if (s.status == PlayJob.Status.IDLE) {
            String note = PlayJob.get().takeNote();
            if (note != null) report(note, false);
        }
        if (s.status == PlayJob.Status.READY && setupStep != HOME && setupDone()) {
            setupStep = HOME;                       // Play ended the setup
            highlightedPreset = null;
            render();
        } else {
            updateState();
        }
        if (s.status != before.status) {
            if (s.status == PlayJob.Status.READY) {
                art = null;                         // a new profile: the portraits may change
                latestRead = false;
                startReady(false);
            }
            if (s.status != PlayJob.Status.IDLE || before.running()) focusHome();
            if (s.status == PlayJob.Status.IDLE && setupStep == HOME) refreshParty();
        }
        buildMode();
        showAvailableUpdate();
    }

    /**
     * A build that compiles asks once whether to keep the screen on or let it sleep.
     * A Screen off build ends without lighting the screen or starting the game: the black cover
     * stays until a tap, and the game waits for Start (startReady).
     */
    private void buildMode() {
        boolean building = job.running() && job.stage == PlayJob.BUILD;
        Boolean fast = PlayJob.get().fastBuild();
        if (building && Boolean.TRUE.equals(fast)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (!building) {
            if (darkScreen != null && !job.running() && job.status != PlayJob.Status.READY) darkScreen.dismiss();
            if (buildDialog != null && buildDialog.isShowing()) buildDialog.dismiss();
            return;
        }
        if (job.compiling && fast == null && resumed && !isFinishing() && (buildDialog == null || !buildDialog.isShowing())) {
            buildDialog = Ff6Menu.show(Ff6Menu.dialog(this).setTitle(Lang.t("How should the game build?"))
                    .setMessage(Lang.t("Fast adjusts the build to this device's CPU and memory and keeps the screen on."
                            + "\n\nScreen off limits the background workload and lets the display sleep. "
                            + "Press Start when you return."))
                    .setPositiveButton(Lang.t("Fast"), (d, w) -> PlayJob.get().chooseBuild(this, true))
                    .setNegativeButton(Lang.t("Screen off"), (d, w) -> {
                        PlayJob.get().chooseBuild(this, false);
                        darkScreen();
                    })
                    .setCancelable(false));
        }
    }

    /** Screen off: black (an OLED's pixels off) at the lowest brightness, until the system's
     *  timeout turns the screen off. A tap or Back shows the progress again. */
    private void darkScreen() {
        if (darkScreen != null || isFinishing()) return;
        android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        View black = new View(this);
        black.setBackgroundColor(0xFF000000);
        black.setContentDescription(Lang.t("Screen off while the game builds. Tap to see the progress."));
        black.setOnClickListener(v -> d.dismiss());
        d.setContentView(black);
        d.setOnDismissListener(x -> {
            if (darkScreen == d) darkScreen = null;
        });
        if (d.getWindow() != null) {
            WindowManager.LayoutParams lp = d.getWindow().getAttributes();
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF;
            d.getWindow().setAttributes(lp);
        }
        darkScreen = d;
        d.show();
    }

    /** "/storage/emulated/0/..." for a folder picked in internal storage, or null (SD cards: not yet). */
    static String treeToPath(String tree) {
        if (tree == null) return null;
        String doc = DocumentsContract.getTreeDocumentId(Uri.parse(tree));
        if (!doc.startsWith("primary:")) return null;
        return Environment.getExternalStorageDirectory().getAbsolutePath() + "/" + doc.substring(8);
    }

    /** Play: get the selected mods ready, build the game when needed, then start it. autoload:
     *  pick that save at the title (SaveStates.autoload). */
    private void play(String autoload) {
        if (busy() || afterGameCheck(() -> play(autoload))) return;
        if (gamePath == null) {
            report(gameMessage, true);
            return;
        }
        if (!canAccessGame()) {
            askAccess("play", autoload);
            return;
        }
        Set<String> selected = ModsPrep.loadSelection(this);
        if (setupStep == HOME && missingMods(selected) > 0) {
            autoloadNext = autoload;
            openMods(true, false);
            return;
        }
        report("", false);
        if (!PlayJob.get().start(this, new PlayJob.Request(gamePath, selected, autoload, setupStep != HOME))) {
            report(Lang.t("Could not start preparing the game. Try again with the launcher open."), true);
            return;
        }
        askNotifications();
    }

    /** The game came straight back because Android uses its addresses (issue #13): says so, once for
     *  each time, and offers the build that avoids them. Without it, the next Play makes it. */
    private void offerShiftedBuild() {
        long when = DeviceBuild.rangeMarker(this).lastModified();
        if (busy() || !setupDone() || !DeviceBuild.needsShiftedBuild(this) || prefs.getLong(RANGE_TAKEN_SEEN, 0) == when) return;
        PlayJob.Request last = PlayJob.get().lastRequest();
        AlertDialog d = showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("The game needs another build"))
                .setMessage(Lang.t("On this device, Android is using the part of memory the game runs in. AtmaRecomp can "
                        + "build the game for another part instead.\n\nThis happens once and takes about as long as the "
                        + "first build. Your saves and mods stay as they are."))
                .setPositiveButton(Lang.t("Build now"), (x, w) -> play(last == null ? null : last.autoload()))
                .setNegativeButton(Lang.t("Later"), null));
        if (d != null) prefs.edit().putLong(RANGE_TAKEN_SEEN, when).apply();
    }

    /** Starts the ready game: when asked (the Start button or the notification), or by itself
     *  when the launcher is on screen soon after the game got ready, unless it built with the
     *  screen off (nobody may be there to play). */
    private void startReady(boolean asked) {
        if (job.status != PlayJob.Status.READY || !resumed || steam.busy()) return;
        if (!getSystemService(PowerManager.class).isInteractive()) return;
        if (!asked && (SystemClock.elapsedRealtime() - job.finished > READY_AUTOSTART_MS
                || Boolean.FALSE.equals(PlayJob.get().fastBuild()))) return;
        Intent game = PlayJob.get().takeLaunch();
        if (game == null) return;
        File achievements = steam.achievementFolder();
        if (achievements != null) game.putExtra(GameActivity.EXTRA_STEAM_ACHIEVEMENTS, achievements.getAbsolutePath());
        String profile = game.getStringExtra(GameActivity.EXTRA_MODS_PROFILE);
        report(profile == null || profile.isEmpty() ? Lang.t("Starting the original game…") : Lang.t("Starting with your mods…"), false);
        Runnable go = () -> {
            try {
                startActivity(game);
            } catch (RuntimeException error) {
                report(Lang.t("Could not start the game.") + " " + PlayJob.describe(error), true);
            }
        };
        if (endStaleGame()) ui.postDelayed(go, 700);
        else go.run();
    }

    /** The game's process still alive with the launcher in front (its window already closed):
     *  ended, so the new game does not start inside it. */
    private boolean endStaleGame() {
        List<ActivityManager.RunningAppProcessInfo> processes = getSystemService(ActivityManager.class).getRunningAppProcesses();
        if (processes == null) return false;
        boolean ended = false;
        for (ActivityManager.RunningAppProcessInfo p : processes) {
            if ((getPackageName() + ":game").equals(p.processName)) {
                android.os.Process.killProcess(p.pid);
                ended = true;
            }
        }
        return ended;
    }

    private static boolean canUseSharedFolder(File folder) {
        // Android 10 has no All files access switch. The engine uses direct file I/O.
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return folder.isDirectory() && folder.canRead() && folder.canWrite();
    }

    private boolean canAccessGame() {
        if (gamePath == null) return false;
        File own = getExternalFilesDir(null), root = Storage.place(this) == Storage.CUSTOM ? null : Storage.root(this);
        return (own != null && gamePath.startsWith(own.getAbsolutePath() + File.separator))
                || (root != null && gamePath.startsWith(root.getAbsolutePath() + File.separator))
                || canUseSharedFolder(new File(gamePath));
    }

    /** "All files access", explained first; what was asked carries on when the player comes back. */
    private void askAccess(String what, String autoload) {
        if (Build.VERSION.SDK_INT < 30) {
            report(Lang.t("Allow file access or choose a folder AtmaRecomp can write to."), true);
            return;
        }
        showDialog(Ff6Menu.dialog(this).setTitle(Lang.t("Allow access to the game folder"))
                .setMessage(Lang.f("The game reads its files straight from %s. On the next screen, turn on "
                        + "\"All files access\" for AtmaRecomp, then come back.", gamePath) + " "
                        + Lang.t("play".equals(what) ? Lang.t("Play carries on.") : "setup".equals(what) ? Lang.t("Setup carries on.")
                        : Lang.t("The save loads.")))
                .setPositiveButton(Lang.t("Open settings"), (d, w) -> openAccessSettings(what, autoload))
                .setNegativeButton(android.R.string.cancel, null));
    }

    /** The system's "All files access" page for this app; what was asked carries on on return. */
    private void openAccessSettings(String what, String autoload) {
        if (Build.VERSION.SDK_INT < 30) {
            report(Lang.t("Allow file access or choose a folder AtmaRecomp can write to."), true);
            return;
        }
        pendingAccess = what;
        pendingAutoload = autoload;
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException error) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (ActivityNotFoundException none) {
                pendingAccess = null;
                report(Lang.t("This device has no \"All files access\" setting."), true);
            }
        }
    }

    /** Back from the access settings: carry on with what was asked (once the folder is checked). */
    private void resumePending() {
        if (pendingAccess == null || checkingGame) return;
        String what = pendingAccess, autoload = pendingAutoload;
        pendingAccess = pendingAutoload = null;
        if (STORAGE_ACCESS.equals(what)) {
            if (Storage.allFilesAccess(this)) chooseFolder();
            else report(Lang.t("AtmaRecomp needs \"All files access\" to keep its files in a folder you choose."), true);
            return;
        }
        if (!canAccessGame()) {
            report(Lang.f("AtmaRecomp still cannot read %s. Allow \"All files access\" to play from there.",
                    gamePath == null ? Lang.t("the game folder") : gamePath), true);
            return;
        }
        if ("play".equals(what)) {
            play(autoload);
            return;
        }
        if ("setup".equals(what)) {
            if (setupStep == GAME && !busy()) goTo(PRESET);
            return;
        }
        String game = gamePath;
        background(io, () -> {
            SaveStates.Save found = null;
            try {
                List<SaveStates.Save> all = new ArrayList<>(SaveStates.kept(this));
                all.addAll(SaveStates.gameSaves(game));
                SaveStates.Save auto = SaveStates.autosave(this);
                if (auto != null) all.add(auto);
                for (SaveStates.Save s : all) {
                    if (what.startsWith("file:") ? s.file != null && what.substring(5).equals(s.file.getAbsolutePath())
                            : s.file == null && what.equals("slot:" + s.slot)) found = s;
                }
            } catch (RuntimeException ignored) {
                // reported below
            }
            SaveStates.Save save = found;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (save == null || save.empty) report(Lang.t("That save is gone. Choose another in Save States."), true);
                else loadAndPlay(save);
            });
        });
    }

    private void openMods(boolean play, boolean downloaded) {
        Intent intent = new Intent(this, ModsActivity.class).putExtra(ModsActivity.EXTRA_PLAY, play)
                .putExtra(ModsActivity.EXTRA_DOWNLOADED, downloaded);
        if (canAccessGame()) intent.putExtra(ModsActivity.EXTRA_GAME, gamePath);
        if (play) startActivityForResult(intent, REQ_MODS_AND_PLAY);
        else startActivity(intent);
    }

    /** Checks the game folder off the UI thread. quiet: keep showing the last result meanwhile
     *  (the check on return to the launcher). */
    private void refreshGame(boolean quiet) {
        int check = ++gameChecks;
        checkingGame = true;
        if (!quiet) {
            gamePath = null;
            gameMessage = Lang.t("Checking the game folder…");
            invalidGame = false;
            showGameStatus();
            updateState();
        }
        background(io, () -> {
            File dev = Storage.gameDir(this);
            String tree = prefs.getString("game_tree", null);
            String path = null, message = Lang.t("No game folder selected.");
            boolean badFolder = false;
            if (tree == null && Storage.missing(this)) {
                message = storageMissingMessage(this);
                badFolder = true;
            }
            try {
                GameFiles.Result verified = null;
                if (tree != null) {
                    verified = GameFiles.checkTree(getContentResolver(), Uri.parse(tree));
                    path = treeToPath(tree);
                } else if (new File(dev, "FF6.exe").isFile()) {
                    verified = GameFiles.checkDir(dev);
                    path = dev.getAbsolutePath();
                }
                if (verified != null) {
                    if (!verified.ok()) {
                        message = verified.advice();
                        path = null;
                    } else if (path == null) {
                        message = Lang.t("Choose the game folder in internal storage.");
                    } else {
                        message = Lang.t("Game folder verified") + "\n" + verified.describe();
                    }
                    badFolder = path == null;
                }
            } catch (RuntimeException error) {
                message = Lang.t("Could not read that folder (it may have been moved, or access was removed). "
                        + "Choose the Steam game folder again.");
                path = null;
                badFolder = true;
            }
            String checkedPath = path, checkedMessage = message;
            boolean invalid = badFolder;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || check != gameChecks) return;
                applyGameCheck(checkedPath, checkedMessage, invalid, quiet);
            });
        });
    }

    private void applyGameCheck(String path, String message, boolean invalid, boolean quiet) {
        boolean changed = !Objects.equals(gamePath, path) || invalidGame != invalid;
        checkingGame = false;
        lastGameCheck = SystemClock.elapsedRealtime();
        if (changed) {
            names = null;
            if (art != null) art.close();
            art = null;
            latest = null;
            latestRead = false;
        }
        gamePath = path;
        gameMessage = message;
        invalidGame = invalid;
        hadAccess = canAccessGame();
        showGameStatus();
        updateState();
        applyWallpaper();
        boolean shown = setupStep == HOME && pageHost != null && (changed || !quiet)
                && (page == PAGE_PARTY || page == PAGE_STATES || page == PAGE_FILES);
        if (shown) showPage(page, false);
        // Play's line (the last save, the mods) whatever page shows: the Party page reads it itself
        if (setupStep == HOME && !(shown && page == PAGE_PARTY)) refreshParty();
        resumePending();
        Runnable pressed = afterCheck;
        afterCheck = null;
        if (pressed != null) {
            report("", false);                      // afterGameCheck's "Checking the game folder…"
            pressed.run();
        }
        // Developer shortcut (debuggable builds; dropOutsideRequests): `am start -n <package>/com.ff6recomp.MainActivity --ez autoplay true`
        if (getIntent().getBooleanExtra("autoplay", false)) {
            getIntent().removeExtra("autoplay");
            String autoload = getIntent().getStringExtra(GameActivity.EXTRA_AUTOLOAD);
            getIntent().removeExtra(GameActivity.EXTRA_AUTOLOAD);
            play(autoload);
        }
    }

    private void showGameStatus() {
        if (gameStatus != null) {
            boolean setup = setupStep != HOME, verified = setup && gamePath != null && !checkingGame;
            gameStatus.setText(verified ? "✓  " + gameMessage : gameMessage);
            gameStatus.setTextColor(invalidGame ? Ff6Menu.ERROR : verified ? Ff6Menu.HP : setup ? Ff6Menu.LABEL : Ff6Menu.TEXT);
        }
    }

    private void refreshMods() {
        if (modsStatus == null) return;
        Set<String> selected = ModsPrep.loadSelection(this);
        if (!selected.isEmpty()) {
            int missing = missingMods(selected);
            modsStatus.setText(Lang.f(selected.size() == 1 ? Lang.t("%d file chosen") : Lang.t("%d files chosen"), selected.size()) + "  ·  "
                    + (missing == 0 ? Lang.t("all downloaded") : Lang.f("%d to download first", missing)));
        } else {
            modsStatus.setText(Lang.t("None chosen: the original game, as it shipped."));
        }
    }

    private int missingMods(Set<String> selection) {
        int missing = 0;
        for (String file : selection) if (ModsPrep.local(this, file) == null) missing++;
        return missing;
    }

    // ---- small view helpers (PresetPicker uses these too) --------------------------------------

    TextView text(String s, int sp, int color) {
        TextView t = Ff6Menu.text(this, s, sp, color, false);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    Button button(String s) {
        return Ff6Menu.button(this, s, null);
    }

    int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(updateStatus);
        updateCanceled = true;
        steam.close();
        if (dialog != null) dialog.dismiss();
        if (buildDialog != null) buildDialog.dismiss();
        if (darkScreen != null) darkScreen.dismiss();
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
        updateIo.shutdownNow();
        work.shutdown();                 // a save being loaded or an import finishes its write
        if (art != null) art.close();
        super.onDestroy();
    }
}
