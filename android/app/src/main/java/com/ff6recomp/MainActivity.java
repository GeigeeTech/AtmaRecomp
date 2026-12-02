package com.ff6recomp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The launcher, in FF6's menu look: the commands on the left (Play, Mods Options, Downloaded Mods,
 * Save States, Settings, Game Files) and on the right the party of the newest save, or the page a
 * command opened. Play stays grey until the short setup (game folder, preset, customize) is done.
 * Play prepares the selected mods, builds the game on this device when needed, and starts the
 * game process with the second-screen companion unless switched off.
 */
public final class MainActivity extends Activity {
    private static final int REQ_GAME_TREE = 1, REQ_MODS_AND_PLAY = 2, REQ_CATALOG = 3, REQ_SETUP_MODS = 4;
    private static final int HOME = -1, GAME = 0, PRESET = 1, READY = 2;
    private static final int PAGE_PARTY = 0, PAGE_STATES = 1, PAGE_SETTINGS = 2, PAGE_FILES = 3;
    private static final String SETUP_COMPLETE = "setup_complete", SETUP_STEP = "setup_step";
    static final String TOUCH_CONTROLS = "touch_controls";
    static final int BG = 0xFF101418, CARD = 0xFF1B2128, ACCENT = 0xFFE0B050, TEXT = 0xFFE8E8E8, DIM = 0xFF9AA4AE;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private TextView gameStatus, modsStatus, setupStatus, status;
    private Button playButton, nextButton, pickGame, backButton, skipButton, cancelButton;
    private Ff6Menu.Row playRow;
    private final List<Ff6Menu.Row> rows = new ArrayList<>();
    private FrameLayout pageHost;
    private InstallProgressView installProgress;
    /** The bar's latest state while mods are being prepared, kept for a re-render. */
    private ModInstall.Update progressState;
    private String buildProgress;
    private boolean preparing, checkingGame, importingCatalog;
    private boolean resumed;
    private Intent readyToLaunch;
    /** The save to pick at the title once the game starts (SaveStates.autoload), or null. */
    private String autoloadNext;
    private volatile boolean cancelPreparation;
    private int setupStep, page = PAGE_PARTY;
    private String gameMessage = "Checking the game folder…", setupMessage = "", statusMessage = "";
    private String highlightedPreset;
    private boolean invalidGame;
    /** The verified game folder as a file path the native game can open, or null. */
    private String gamePath;
    private CompanionArt art;
    private CompanionData names;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("ff6recomp", MODE_PRIVATE);
        setupStep = Math.min(prefs.getInt(SETUP_STEP, HOME), READY);
        highlightedPreset = state == null ? null : state.getString("highlighted_preset");
        render();
        refreshGame();
    }

    private boolean setupDone() {
        return prefs.getBoolean(SETUP_COMPLETE, GameActivity.logFile(this).isFile());
    }

    private void render() {
        gameStatus = modsStatus = setupStatus = status = null;
        playButton = nextButton = pickGame = backButton = skipButton = cancelButton = null;
        playRow = null;
        rows.clear();
        installProgress = null;
        pageHost = null;
        if (setupStep == HOME) renderHome();
        else renderSetup();
        updateButtons();
    }

    // ---- the main menu ------------------------------------------------------------------------

    private void renderHome() {
        LinearLayout root = new LinearLayout(this);
        root.setBackgroundColor(Ff6Menu.BACKDROP);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setBackground(Ff6Menu.window(this));
        menu.setPadding(dp(8), dp(16), dp(10), dp(12));
        root.addView(menu, new LinearLayout.LayoutParams(0, -1, 0.34f));

        playRow = row(menu, "Play", 30, () -> {
            if (playEnabled()) play(null);
        });
        row(menu, "Mods Options", 21, () -> openMods(false, false));
        row(menu, "Downloaded Mods", 21, () -> openMods(false, true));
        row(menu, "Save States", 21, () -> showPage(PAGE_STATES));
        row(menu, "Settings", 21, () -> showPage(PAGE_SETTINGS));
        row(menu, "Game Files", 21, () -> showPage(PAGE_FILES));
        View spring = new View(this);
        menu.addView(spring, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView build = Ff6Menu.text(this, "FF6 Recomp · " + BuildInfo.versionName(this), 12, Ff6Menu.LABEL, false);
        build.setPadding(dp(14), 0, 0, 0);
        menu.addView(build);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setBackground(Ff6Menu.window(this));
        right.setPadding(dp(16), dp(14), dp(16), dp(10));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, -1, 0.66f);
        rp.leftMargin = dp(12);
        root.addView(right, rp);
        pageHost = new FrameLayout(this);
        right.addView(pageHost, new LinearLayout.LayoutParams(-1, 0, 1));
        addInstallProgress(right);
        status = Ff6Menu.text(this, statusMessage, 13, Ff6Menu.LABEL, false);
        status.setMaxLines(3);
        status.setVisibility(statusMessage.isEmpty() ? View.GONE : View.VISIBLE);
        right.addView(status);

        setContentView(root);
        showPage(page);
        (playEnabled() ? playRow : rows.get(Math.max(1, Math.min(page + 2, rows.size() - 1)))).requestFocus();
    }

    private Ff6Menu.Row row(LinearLayout parent, String title, float sp, Runnable action) {
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, sp, title.equals("Play") ? Ff6Menu.GOLD : Ff6Menu.TEXT);
        r.setOnClickListener(v -> {
            if (preparing) return;
            choose(r);
            action.run();
        });
        r.onFocused = () -> choose(r);
        parent.addView(r, new LinearLayout.LayoutParams(-1, -2));
        rows.add(r);
        return r;
    }

    /** The glove points at one command: the one last chosen or reached with the controller. */
    private void choose(Ff6Menu.Row chosen) {
        for (Ff6Menu.Row r : rows) r.setChosen(r == chosen);
    }

    private boolean playEnabled() {
        return setupDone() && gamePath != null && !checkingGame && !preparing && !importingCatalog;
    }

    private void showPage(int which) {
        page = which;
        if (pageHost == null) return;
        pageHost.removeAllViews();
        if (rows.size() == 6) choose(rows.get(which == PAGE_PARTY ? 0 : which + 2));
        switch (which) {
            case PAGE_STATES: pageStates(); break;
            case PAGE_SETTINGS: pageSettings(); break;
            case PAGE_FILES: pageFiles(); break;
            default: pageParty(); break;
        }
    }

    private void pageParty() {
        if (!setupDone()) {
            LinearLayout col = column();
            col.addView(Ff6Menu.text(this, "Welcome", 26, Ff6Menu.GOLD, true));
            col.addView(Ff6Menu.text(this, "Set up the game once: choose your Steam FINAL FANTASY VI folder, "
                    + "then a mod preset. Play opens when that is done.", 17, Ff6Menu.TEXT, false));
            Ff6Menu.Row start = new Ff6Menu.Row(this, "Start setup", 22, Ff6Menu.GOLD);
            start.setOnClickListener(v -> goTo(GAME));
            col.addView(start);
            pageHost.addView(col);
            start.requestFocus();
            return;
        }
        Ff6Menu.PartyPanel panel = new Ff6Menu.PartyPanel(this);
        pageHost.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        panel.show(null, null, null, gamePath == null ? "Choose your game folder in Game Files" : "Reading your saves…");
        String game = gamePath;
        if (game == null) return;
        io.execute(() -> {
            if (names == null) names = CompanionData.load(game);
            if (art == null) art = new CompanionArt(game, profilePath());
            SaveStates.Save latest = SaveStates.latest(this, game);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                panel.show(latest, art, names, "No saved game yet: press Play to begin");
            });
        });
    }

    private String profilePath() {
        File profile = new File(ModsPrep.root(this), "profile.txt");
        return profile.isFile() && !ModsPrep.loadSelection(this).isEmpty() ? profile.getAbsolutePath() : null;
    }

    private void pageStates() {
        LinearLayout col = column();
        col.addView(Ff6Menu.text(this, "Save States", 24, Ff6Menu.GOLD, true));
        col.addView(Ff6Menu.text(this, "Load any of these. The second screen's Save button keeps new states here.",
                14, Ff6Menu.LABEL, false));
        LinearLayout list = column();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageHost.addView(col);
        if (gamePath == null) {
            list.addView(Ff6Menu.text(this, "Choose your game folder in Game Files first.", 16, Ff6Menu.TEXT, false));
            return;
        }
        String game = gamePath;
        io.execute(() -> {
            if (names == null) names = CompanionData.load(game);
            List<SaveStates.Save> all = new ArrayList<>(SaveStates.kept(this));
            all.addAll(SaveStates.gameSaves(game));
            runOnUiThread(() -> {
                if (isDestroyed() || page != PAGE_STATES) return;
                if (all.isEmpty()) list.addView(Ff6Menu.text(this, "No saves yet.", 16, Ff6Menu.TEXT, false));
                for (SaveStates.Save s : all) list.addView(stateRow(s));
            });
        });
    }

    private View stateRow(SaveStates.Save s) {
        String when = s.savedAt > 0 ? DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(s.savedAt * 1000)) : "";
        String title = s.empty ? s.title + "  ·  Empty"
                : s.title + "  ·  " + names.place(s.map);
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, 18, s.empty ? Ff6Menu.DISABLED : Ff6Menu.TEXT);
        if (!s.empty) {
            String lead = s.party.isEmpty() ? "" : s.party.get(0).name + " Lv " + s.party.get(0).level + "  ·  ";
            TextView sub = Ff6Menu.text(this, lead + s.time() + "  ·  " + String.format(Locale.US, "%,d gil", s.gil)
                    + (when.isEmpty() ? "" : "  ·  " + when), 13, Ff6Menu.LABEL, false);
            sub.setPadding(dp(40), 0, 0, dp(6));
            LinearLayout box = column();
            box.addView(r);
            box.addView(sub);
            r.setOnClickListener(v -> confirmLoad(s));
            if (s.file != null) r.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this).setTitle("Delete this save state?")
                        .setMessage(names.place(s.map) + " · " + s.time())
                        .setPositiveButton("Delete", (d, w) -> {
                            s.file.delete();
                            showPage(PAGE_STATES);
                        })
                        .setNegativeButton(android.R.string.cancel, null).show();
                return true;
            });
            return box;
        }
        r.setFocusable(false);
        return r;
    }

    private void confirmLoad(SaveStates.Save s) {
        if (!playEnabled()) {
            report(setupDone() ? "The game folder is not ready yet." : "Finish the setup first.");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Load " + s.title + "?")
                .setMessage(names.place(s.map) + "  ·  " + s.time()
                        + (s.slot >= 0 ? "\n\nThe game starts and loads it."
                        : "\n\nIt becomes the game's Continue save, and the game starts there."))
                .setPositiveButton("Load", (d, w) -> loadAndPlay(s))
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void loadAndPlay(SaveStates.Save s) {
        if (!canAccessGame()) {
            play(null);                                     // asks for the file access first
            return;
        }
        String game = gamePath;
        report("Loading " + s.title + "…");
        io.execute(() -> {
            try {
                SaveStates.loadIntoContinue(this, game, s);
                runOnUiThread(() -> play(SaveStates.autoload(s)));
            } catch (IOException e) {
                runOnUiThread(() -> report("Could not load that save. " + e.getMessage()));
            }
        });
    }

    private void pageSettings() {
        LinearLayout col = column();
        col.addView(Ff6Menu.text(this, "Settings", 24, Ff6Menu.GOLD, true));
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = column();
        scroll.addView(list);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageHost.addView(col);

        boolean companion = prefs.getBoolean("companion", true);
        setting(list, "Second-screen companion", companion ? "On" : "Off", () -> {
            prefs.edit().putBoolean("companion", !prefs.getBoolean("companion", true)).apply();
            showPage(PAGE_SETTINGS);
        });
        setting(list, "Aspect ratio", aspectRatio().label, this::chooseAspectRatio);
        String touch = prefs.getString(TOUCH_CONTROLS, "auto");
        setting(list, "Touch controls", "1".equals(touch) ? "Always" : "0".equals(touch) ? "Never" : "Without a controller", () -> {
            String next = "auto".equals(touch) ? "1" : "1".equals(touch) ? "0" : "auto";
            prefs.edit().putString(TOUCH_CONTROLS, next).apply();
            showPage(PAGE_SETTINGS);
        });
        setting(list, "Mod previews", new AtmaPreviews(this).ready() ? "Ready" : "Import the Atma Weapon release", this::pickCatalog);
        setting(list, "Restore default settings", "", () -> {
            prefs.edit().remove("companion").remove(GameActivity.ASPECT_RATIO).remove(TOUCH_CONTROLS).apply();
            report("Settings are back to their defaults.");
            showPage(PAGE_SETTINGS);
        });
        String core;
        try {
            core = NativeCore.buildInfo();
        } catch (Throwable t) {
            core = "native core failed to load: " + t;
        }
        TextView about = Ff6Menu.text(this, "Build " + BuildInfo.versionName(this) + "\n" + core, 12, Ff6Menu.LABEL, false);
        about.setPadding(dp(8), dp(16), 0, 0);
        list.addView(about);
    }

    private void setting(LinearLayout list, String title, String value, Runnable action) {
        Ff6Menu.Row r = new Ff6Menu.Row(this, title, 19, Ff6Menu.TEXT);
        TextView v = Ff6Menu.text(this, value, 16, Ff6Menu.LABEL, true);
        v.setGravity(Gravity.END);
        r.addView(v, new LinearLayout.LayoutParams(-2, -2));
        r.setOnClickListener(x -> action.run());
        list.addView(r, new LinearLayout.LayoutParams(-1, -2));
    }

    private void chooseAspectRatio() {
        GameActivity.AspectRatio[] ratios = GameActivity.AspectRatio.values();
        String[] labels = new String[ratios.length];
        for (int i = 0; i < ratios.length; i++) labels[i] = ratios[i].label;
        new AlertDialog.Builder(this)
                .setTitle("Aspect ratio")
                .setSingleChoiceItems(labels, aspectRatio().ordinal(), (dialog, which) -> {
                    prefs.edit().putString(GameActivity.ASPECT_RATIO, ratios[which].name()).apply();
                    dialog.dismiss();
                    showPage(PAGE_SETTINGS);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pageFiles() {
        LinearLayout col = column();
        col.addView(Ff6Menu.text(this, "Game Files", 24, Ff6Menu.GOLD, true));
        gameStatus = Ff6Menu.text(this, gameMessage, 16, invalidGame ? 0xFFFF8A80 : Ff6Menu.TEXT, false);
        col.addView(gameStatus);
        setting(col, "Choose game folder", "", this::pickGameFolder);
        setting(col, "Run setup again", "", () -> goTo(GAME));
        TextView mods = Ff6Menu.text(this, "", 14, Ff6Menu.LABEL, false);
        setting(col, "Repair game files", "", this::confirmRepair);
        col.addView(mods);
        TextView lastRun = Ff6Menu.text(this, "", 11, Ff6Menu.LABEL, false);
        lastRun.setTypeface(Typeface.MONOSPACE);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(lastRun);
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageHost.addView(col);
        io.execute(() -> {
            long bytes = treeSize(ModsPrep.root(this));
            String log = lastRunText();
            runOnUiThread(() -> {
                mods.setText(String.format(Locale.US, "Repair deletes the downloaded mods and their extracted files "
                        + "(%.1f MB) and plays the original game again. Your saves are kept.", bytes / 1048576.0));
                lastRun.setText(log);
            });
        });
    }

    private void confirmRepair() {
        new AlertDialog.Builder(this).setTitle("Repair game files?")
                .setMessage("Every downloaded mod and its extracted files are deleted, and the game runs without mods "
                        + "until you choose some again. Your saves are not touched.")
                .setPositiveButton("Repair", (d, w) -> repair())
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    /** Mods never change the game folder (they are overlays in app storage): removing them, the
     *  selection and the profile is the repair. The game folder is checked again. */
    private void repair() {
        report("Repairing…");
        io.execute(() -> {
            File root = ModsPrep.root(this);
            for (String name : new String[] {"Mods", "Patches", "cache"}) ModsPrep.deleteTree(new File(root, name));
            new File(root, "profile.txt").delete();
            boolean ok = ModsPrep.saveSelection(this, java.util.Collections.emptySet());
            runOnUiThread(() -> {
                art = null;
                report(ok ? "Mods removed. The original game is selected; your saves are kept."
                        : "Mods removed, but the selection could not be reset.");
                refreshGame();
                if (page == PAGE_FILES) showPage(PAGE_FILES);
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

    private String lastRunText() {
        File log = GameActivity.logFile(this);
        File build = DeviceBuild.logFile(this);
        String buildText = build.isFile() ? "Last build\n" + GameActivity.tail(build, 4096).trim() : "";
        String runText = log.isFile() ? "Last run\n" + GameActivity.tail(log, 4096).trim() : "";
        return (buildText + "\n\n" + runText).trim();
    }

    private LinearLayout column() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        return c;
    }

    // ---- first-run setup ----------------------------------------------------------------------

    private void renderSetup() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(Ff6Menu.window(this));
        root.setPadding(dp(24), dp(14), dp(24), dp(10));
        String[] headings = {"Choose your game folder", "Choose a preset", "Ready to play"};
        TextView heading = Ff6Menu.text(this, headings[setupStep], 25, Ff6Menu.GOLD, true);
        root.addView(heading);

        LinearLayout contents = new LinearLayout(this);
        contents.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(contents);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setupStatus = text(setupMessage, 13, TEXT);
        setupStatus.setMaxLines(4);
        setupStatus.setVisibility(setupMessage.isEmpty() ? View.GONE : View.VISIBLE);
        root.addView(setupStatus);

        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        if (setupStep > GAME) {
            backButton = button("Back");
            backButton.setOnClickListener(v -> goTo(setupStep - 1));
            footer.addView(backButton);
        }
        TextView step = text("Step " + (setupStep + 1) + " of 3", 13, Ff6Menu.LABEL);
        step.setGravity(Gravity.CENTER);
        footer.addView(step, new LinearLayout.LayoutParams(0, -2, 1));
        if (setupStep < READY) {
            nextButton = button("Next");
            nextButton.setOnClickListener(v -> nextStep());
            footer.addView(nextButton);
        } else {
            playButton = button("Play");
            playButton.setOnClickListener(v -> play(null));
            footer.addView(playButton);
            cancelButton = button("Cancel");
            cancelButton.setOnClickListener(v -> cancelPreparation());
            footer.addView(cancelButton);
        }
        addInstallProgress(root);
        root.addView(footer);

        switch (setupStep) {
            case GAME:
                contents.addView(text("Copy the 2015 Steam Final Fantasy 6 folder to the device, then select it here.", 16, TEXT));
                gameStatus = text(gameMessage, 15, invalidGame ? 0xFFFF8A80 : Ff6Menu.LABEL);
                contents.addView(gameStatus);
                pickGame = button("Choose game folder");
                pickGame.setOnClickListener(v -> pickGameFolder());
                contents.addView(pickGame);
                break;
            case PRESET:
                if (highlightedPreset == null) highlightedPreset = currentPreset();
                new PresetPicker(this, io, contents, highlightedPreset, !ModsPrep.loadSelection(this).isEmpty(),
                        name -> highlightedPreset = name, this::pickCatalog);
                skipButton = button("Skip customization");
                skipButton.setOnClickListener(v -> {
                    if (applyPreset()) goTo(READY);
                });
                footer.addView(skipButton, footer.getChildCount() - 1);
                break;
            case READY:
                modsStatus = text("", 16, TEXT);
                contents.addView(modsStatus);
                refreshMods();
                Button customize = button("Customize mods");
                customize.setOnClickListener(v -> openSetupMods());
                contents.addView(customize);
                break;
        }
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Ff6Menu.BACKDROP);
        frame.setPadding(dp(14), dp(12), dp(14), dp(12));
        frame.addView(root);
        setContentView(frame);
    }

    private void addInstallProgress(LinearLayout parent) {
        installProgress = new InstallProgressView(this);
        parent.addView(installProgress, new LinearLayout.LayoutParams(-1, -2));
        if (!preparing) return;
        if (buildProgress != null) installProgress.busy(buildProgress);
        else if (progressState != null) installProgress.show(progressState);
        else installProgress.busy("Checking selected mods…");
    }

    private GameActivity.AspectRatio aspectRatio() {
        return GameActivity.AspectRatio.read(prefs.getString(GameActivity.ASPECT_RATIO, null));
    }

    private void goTo(int step) {
        if (preparing || importingCatalog) return;
        setupStep = step;
        setupMessage = "";
        if (step == HOME) prefs.edit().remove(SETUP_STEP).apply();
        else prefs.edit().putInt(SETUP_STEP, step).apply();
        render();
    }

    private void nextStep() {
        if (setupStep == GAME && gamePath != null) goTo(PRESET);
        else if (setupStep == PRESET && applyPreset()) openSetupMods();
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

    private boolean applyPreset() {
        if (PresetPicker.KEEP.equals(highlightedPreset)) return true;
        var values = AtmaPresets.get(this).presets.get(highlightedPreset);
        Set<String> selection = values == null ? java.util.Collections.emptySet() : AtmaOrder.get(this).preset(values);
        if (!selection.equals(ModsPrep.loadSelection(this)) && !ModsPrep.saveSelection(this, selection)) {
            report("Could not save your mod choices. Check available storage.");
            return false;
        }
        return true;
    }

    private void pickGameFolder() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_GAME_TREE);
    }

    /** The Atma Weapon release ZIP or installer, for the mod previews (the catalog ships with the app). */
    private void pickCatalog() {
        if (importingCatalog) return;
        Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        startActivityForResult(open, REQ_CATALOG);
    }

    private void openSetupMods() {
        if (preparing) return;
        Intent open = new Intent(this, ModsActivity.class).putExtra(ModsActivity.EXTRA_SETUP, true);
        startActivityForResult(open, REQ_SETUP_MODS);
    }

    private void updateButtons() {
        boolean idle = !preparing && !importingCatalog;
        if (nextButton != null) nextButton.setEnabled(idle && (setupStep != GAME || gamePath != null && !checkingGame));
        if (playButton != null) playButton.setEnabled(idle && gamePath != null && !checkingGame);
        if (pickGame != null) pickGame.setEnabled(idle && !checkingGame);
        if (backButton != null) backButton.setEnabled(idle);
        if (skipButton != null) skipButton.setEnabled(idle);
        if (cancelButton != null) {
            playButton.setVisibility(preparing ? View.GONE : View.VISIBLE);
            cancelButton.setVisibility(preparing ? View.VISIBLE : View.GONE);
            cancelButton.setEnabled(!cancelPreparation);
        }
        if (playRow != null) {
            boolean on = playEnabled();
            playRow.label.setTextColor(on ? Ff6Menu.GOLD : Ff6Menu.DISABLED);
            playRow.setEnabled(on);
            playRow.setFocusable(on);
        }
    }

    private void report(String message) {
        if (setupStep == HOME) {
            statusMessage = message;
            if (status != null) {
                status.setText(message);
                status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
            }
        } else {
            setupMessage = message;
            if (setupStatus != null) {
                setupStatus.setText(message);
                setupStatus.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
            }
        }
    }

    /** A controller works the menus: A chooses, B goes back. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int key = e.getKeyCode();
        if (key == KeyEvent.KEYCODE_BUTTON_A || key == KeyEvent.KEYCODE_BUTTON_B) {
            if (e.getAction() == KeyEvent.ACTION_UP) {
                if (key == KeyEvent.KEYCODE_BUTTON_B) onBackPressed();
                else {
                    View focus = getCurrentFocus();
                    if (focus != null && focus.isEnabled()) focus.performClick();
                }
            }
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onBackPressed() {
        if (preparing && setupStep != HOME) cancelPreparation();
        if (preparing) {
            cancelPreparation();
            return;
        }
        if (importingCatalog) return;
        if (setupStep > GAME) goTo(setupStep - 1);
        else if (setupStep == GAME) goTo(HOME);
        else if (page != PAGE_PARTY) {
            showPage(PAGE_PARTY);
            rows.get(page == PAGE_PARTY ? 0 : 0).requestFocus();
        } else super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("highlighted_preset", highlightedPreset);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SETUP_MODS) {
            highlightedPreset = currentPreset();
            if (res == RESULT_OK) {
                goTo(READY);
                if (gamePath != null) play(null);
                else getIntent().putExtra("autoplay", true);
            } else {
                render();
            }
            return;
        }
        if (res != RESULT_OK) return;
        if (req == REQ_MODS_AND_PLAY) {
            if (gamePath != null) play(autoloadNext);
            else getIntent().putExtra("autoplay", true);
        } else if (req == REQ_GAME_TREE && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                prefs.edit().putString("game_tree", uri.toString()).apply();
                report("");
                names = null;
                art = null;
                refreshGame();
            } catch (SecurityException error) {
                report("Could not keep access to that folder. Choose a folder in internal storage.");
            }
        } else if (req == REQ_CATALOG && data != null && data.getData() != null) {
            importCatalog(data.getData());
        }
    }

    private void importCatalog(Uri uri) {
        importingCatalog = true;
        updateButtons();
        report("Importing the Atma Weapon file…");
        io.execute(() -> {
            String message;
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                message = AtmaCatalog.install(this, input, new AtmaPreviews(this),
                        line -> runOnUiThread(() -> {
                            if (!isDestroyed() && importingCatalog) report(line);
                        }));
            } catch (Exception error) {
                message = "Could not import the file. " + error.getMessage();
            }
            String result = message;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                importingCatalog = false;
                report(result);
                render();
            });
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        refreshMods();
        if (setupStep == HOME && !preparing && page == PAGE_PARTY && pageHost != null) showPage(PAGE_PARTY);
        if (readyToLaunch != null) launchGame(readyToLaunch);
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    /** "primary:Games/FF6" (a folder picked in internal storage) -> /storage/emulated/0/Games/FF6. */
    static String treeToPath(String tree) {
        if (tree == null) return null;
        String doc = DocumentsContract.getTreeDocumentId(Uri.parse(tree));
        if (!doc.startsWith("primary:")) return null;          // SD cards: not yet
        return Environment.getExternalStorageDirectory().getAbsolutePath() + "/" + doc.substring(8);
    }

    /** Play: prepare the selected mods, then start the game. autoload: pick Continue at the title
     *  (a save state was just put there). */
    private void play(String autoload) {
        if (gamePath == null || preparing) return;
        if (!canAccessGame()) {
            report("The game reads its files straight from " + gamePath
                    + ". Allow \"All files access\" for FF6Recomp on the next screen, then press Play again.");
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        Set<String> selected = ModsPrep.loadSelection(this);
        boolean needsDownload = missingMods(selected) > 0;
        if (setupStep == HOME && needsDownload) {
            autoloadNext = autoload;
            openMods(true, false);
            return;
        }
        String game = gamePath;
        // Play comes from the visible launcher. The service can hold the CPU after the screen locks.
        try {
            startService(new Intent(this, BuildService.class));
        } catch (IllegalStateException error) {
            report("Open the launcher to start preparing the game.");
            return;
        }
        preparing = true;
        cancelPreparation = false;
        progressState = null;
        buildProgress = null;
        updateButtons();
        report("");
        if (installProgress != null) installProgress.busy("Checking selected mods…");
        ModsPrep.Progress cancellation = new ModsPrep.Progress() {
            @Override public void step(String message) {
                // ModInstall reports through the progress bar.
            }

            @Override public void check() throws IOException {
                ModsPrep.Progress.super.check();
                if (cancelPreparation) throw new InterruptedIOException("Canceled.");
            }
        };
        io.execute(() -> {
            File profile;
            File library;
            boolean building = false;
            try {
                profile = ModInstall.run(this, new File(game), selected, cancellation, update -> runOnUiThread(() -> {
                    if (isDestroyed() || !preparing || cancelPreparation) return;
                    progressState = update;
                    if (installProgress != null) installProgress.show(update);
                }));
                building = true;
                library = DeviceBuild.prepare(this, new File(game), profile, cancellation, message -> runOnUiThread(() -> {
                    if (isDestroyed() || !preparing || cancelPreparation) return;
                    buildProgress = message;
                    if (installProgress != null) installProgress.busy(message);
                }));
                cancellation.check();
            } catch (Exception e) {
                String failure = building ? "Could not build the game. " : "Could not prepare the selected mods.\n";
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    finishPreparing();
                    report(cancelPreparation ? "Canceled. Completed work will be reused." : failure + e.getMessage());
                });
                return;
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                finishPreparing();
                if (cancelPreparation) {
                    report("Canceled. Completed downloads are still on this device.");
                    return;
                }
                if (setupStep != HOME) {
                    prefs.edit().putBoolean(SETUP_COMPLETE, true).remove(SETUP_STEP).apply();
                    setupStep = HOME;
                    highlightedPreset = null;
                    render();
                }
                art = null;                       // a new profile: the portraits may change
                report(profile == null ? "Starting original game…" : "Starting with your mod setup…");
                String touch = prefs.getString(TOUCH_CONTROLS, "auto");
                launchGame(new Intent(this, GameActivity.class)
                        .putExtra(GameActivity.EXTRA_GAME_DIR, game)
                        .putExtra(GameActivity.EXTRA_GAME_LIBRARY, library.getAbsolutePath())
                        .putExtra(GameActivity.EXTRA_MODS_PROFILE, profile == null ? "" : profile.getAbsolutePath())
                        .putExtra(GameActivity.ASPECT_RATIO, aspectRatio().name())
                        .putExtra(GameActivity.EXTRA_TOUCH_CONTROLS, "auto".equals(touch) ? null : touch)
                        .putExtra(GameActivity.EXTRA_AUTOLOAD, autoload)
                        .putExtra(GameActivity.EXTRA_COMPANION, prefs.getBoolean("companion", true)));
            });
        });
    }

    private void launchGame(Intent game) {
        if (resumed && getSystemService(PowerManager.class).isInteractive()) {
            readyToLaunch = null;
            startActivity(game);
        } else {
            readyToLaunch = game;
            report("Game ready");
        }
    }

    private void finishPreparing() {
        preparing = false;
        progressState = null;
        buildProgress = null;
        stopService(new Intent(this, BuildService.class));
        if (installProgress != null) installProgress.hide();
        updateButtons();
    }

    private void cancelPreparation() {
        cancelPreparation = true;
        updateButtons();
        report("Canceling…");
    }

    private boolean canAccessGame() {
        return gamePath != null && (Environment.isExternalStorageManager()
                || gamePath.startsWith(getExternalFilesDir(null).getAbsolutePath() + File.separator));
    }

    private void openMods(boolean play, boolean downloaded) {
        Intent intent = new Intent(this, ModsActivity.class).putExtra(ModsActivity.EXTRA_PLAY, play)
                .putExtra(ModsActivity.EXTRA_DOWNLOADED, downloaded);
        if (canAccessGame()) intent.putExtra(ModsActivity.EXTRA_GAME, gamePath);
        if (play) startActivityForResult(intent, REQ_MODS_AND_PLAY);
        else startActivity(intent);
    }

    private void refreshGame() {
        checkingGame = true;
        gamePath = null;
        gameMessage = "Checking the game folder…";
        invalidGame = false;
        showGameStatus();
        updateButtons();
        io.execute(() -> {
            File dev = new File(getExternalFilesDir(null), "game");
            String tree = prefs.getString("game_tree", null);
            String path = null, message = "No game folder selected.";
            boolean badFolder = false;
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
                        message = verified.describe();
                        path = null;
                    } else if (path == null) {
                        message = "Choose the game folder in internal storage.";
                    } else {
                        message = "Game folder verified\n" + verified.describe();
                    }
                    badFolder = path == null;
                }
            } catch (RuntimeException error) {
                message = "Could not read that folder. Choose the Steam game folder again.";
                path = null;
                badFolder = true;
            }
            String checkedPath = path, checkedMessage = message;
            boolean invalid = badFolder;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                checkingGame = false;
                gamePath = checkedPath;
                gameMessage = checkedMessage;
                invalidGame = invalid;
                showGameStatus();
                updateButtons();
                if (setupStep == HOME && pageHost != null && (page == PAGE_PARTY || page == PAGE_STATES)) showPage(page);
                // Developer shortcut: `am start -n com.ff6recomp/.MainActivity --ez autoplay true`
                if (gamePath != null && getIntent().getBooleanExtra("autoplay", false)) {
                    getIntent().removeExtra("autoplay");
                    play(null);
                }
            });
        });
    }

    private void showGameStatus() {
        if (gameStatus != null) {
            gameStatus.setText(gameMessage);
            gameStatus.setTextColor(invalidGame ? 0xFFFF8A80 : Ff6Menu.TEXT);
        }
    }

    private void refreshMods() {
        if (modsStatus == null) return;
        Set<String> selected = ModsPrep.loadSelection(this);
        if (!selected.isEmpty()) {
            int missing = missingMods(selected);
            modsStatus.setText(selected.size() + " files selected · " + (missing == 0 ? "ready to apply" : missing + " to install"));
        } else {
            modsStatus.setText("Original game selected");
        }
    }

    private int missingMods(Set<String> selection) {
        int missing = 0;
        for (String file : selection) if (ModsPrep.local(this, file) == null) missing++;
        return missing;
    }

    // ---- small view helpers ------------------------------------------------------------------
    TextView text(String s, int sp, int color) {
        TextView t = Ff6Menu.text(this, s, sp, color, false);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        return b;
    }

    int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        if (preparing) stopService(new Intent(this, BuildService.class));
        if (art != null) art.close();
        super.onDestroy();
    }
}
