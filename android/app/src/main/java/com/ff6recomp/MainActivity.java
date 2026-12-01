package com.ff6recomp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The launcher. Game: import and verify the Steam folder. Mods: Atma Weapon's catalog. Play:
 * prepares the selected mods and starts GameActivity (the lifted game, its own process), with the
 * second-screen companion unless switched off here.
 */
public final class MainActivity extends Activity {
    private static final int REQ_GAME_TREE = 1, REQ_MODS_AND_PLAY = 2, REQ_CATALOG = 3, REQ_SETUP_MODS = 4;
    private static final int HOME = -1, GAME = 0, CATALOG = 1, PRESET = 2, READY = 3;
    private static final String SETUP_COMPLETE = "setup_complete", SETUP_STEP = "setup_step";
    static final int BG = 0xFF101418, CARD = 0xFF1B2128, ACCENT = 0xFFE0B050, TEXT = 0xFFE8E8E8, DIM = 0xFF9AA4AE;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private TextView gameStatus, modsStatus, coreStatus, lastRun, setupStatus;
    private Button playButton, nextButton, pickGame, pickCatalog, backButton, skipButton, cancelButton;
    private InstallProgressView installProgress;
    /** The bar's latest state while mods are being prepared, kept for a re-render. */
    private ModInstall.Update progressState;
    private boolean preparing, checkingGame, importingCatalog;
    private volatile boolean cancelPreparation;
    private int setupStep;
    private int catalogSize;
    private String gameMessage = "Checking the game folder…", setupMessage = "";
    private String highlightedPreset;
    private boolean invalidGame;
    /** The verified game folder as a file path the native game can open, or null. */
    private String gamePath;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("ff6recomp", MODE_PRIVATE);
        boolean returning = prefs.getBoolean(SETUP_COMPLETE, GameActivity.logFile(this).isFile());
        setupStep = prefs.getInt(SETUP_STEP, returning ? HOME : GAME);
        highlightedPreset = state == null ? null : state.getString("highlighted_preset");
        refreshCatalogSize();
        render();
        refreshGame();
    }

    private void render() {
        gameStatus = modsStatus = coreStatus = lastRun = setupStatus = null;
        playButton = nextButton = pickGame = pickCatalog = backButton = skipButton = cancelButton = null;
        installProgress = null;
        if (setupStep == HOME) renderHome();
        else renderSetup();
        updateButtons();
    }

    private void renderHome() {

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(24), dp(20), dp(24), dp(24));

        TextView title = text("FINAL FANTASY VI  ·  Recomp", 26, ACCENT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        col.addView(text("Native ARM64 port of the 2015 Steam release · build " + BuildInfo.versionName(this), 13, DIM));

        // Game
        LinearLayout game = card(col, "Game");
        gameStatus = text("No game imported.", 15, TEXT);
        game.addView(gameStatus);
        pickGame = button("Import Steam folder…");
        pickGame.setOnClickListener(v -> pickGameFolder());
        game.addView(pickGame);
        game.addView(text("Copy your Steam \"Final Fantasy 6\" folder to this device, then pick it here. "
                + "Developer shortcut: adb push it to Android/data/com.ff6recomp/files/game.", 12, DIM));

        // Mods
        LinearLayout mods = card(col, "Mods · Atma Weapon");
        modsStatus = text("", 15, TEXT);
        mods.addView(modsStatus);
        Button browseMods = button("Manage mods");
        browseMods.setOnClickListener(v -> {
            if (!preparing) openMods(false);
        });
        mods.addView(browseMods);
        Button setup = button("Run setup again");
        setup.setOnClickListener(v -> {
            if (!preparing) goTo(GAME);
        });
        mods.addView(setup);

        // Play
        LinearLayout play = card(col, "Play");
        playButton = button("Play");
        playButton.setEnabled(false);
        playButton.setOnClickListener(v -> play());
        play.addView(playButton);
        addInstallProgress(play);
        addAspectRatioSetting(play);
        addCompanionSetting(play);
        lastRun = text("", 12, TEXT);
        lastRun.setTypeface(Typeface.MONOSPACE);
        play.addView(lastRun);
        coreStatus = text("", 12, DIM);
        coreStatus.setTypeface(Typeface.MONOSPACE);
        play.addView(coreStatus);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.addView(col);
        setContentView(scroll);

        refreshCore();
        showGameStatus();
        refreshMods();
        refreshLastRun();
    }

    private void renderSetup() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(24), dp(12), dp(24), dp(8));
        String[] headings = {"Choose your game folder", "Import the Atma Weapon catalog", "Choose a preset", "Ready to play"};
        TextView heading = text(headings[setupStep], 25, ACCENT);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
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
        TextView step = text("Step " + (setupStep + 1) + " of 4", 13, DIM);
        step.setGravity(Gravity.CENTER);
        footer.addView(step, new LinearLayout.LayoutParams(0, -2, 1));
        if (setupStep < READY) {
            nextButton = button("Next");
            nextButton.setOnClickListener(v -> nextStep());
            footer.addView(nextButton);
        } else {
            playButton = button("Play");
            playButton.setOnClickListener(v -> play());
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
                gameStatus = text(gameMessage, 15, invalidGame ? 0xFFFF8A80 : DIM);
                contents.addView(gameStatus);
                pickGame = button("Choose game folder");
                pickGame.setOnClickListener(v -> pickGameFolder());
                contents.addView(pickGame);
                break;
            case CATALOG:
                contents.addView(text("Select URL.ini or URLs.ini from Atma Weapon to enable mod downloads. "
                        + "The Atma Weapon 2026.2.2 release ZIP can also import the preview pictures.", 16, TEXT));
                if (catalogSize > 0) contents.addView(text(catalogSize + " playable mod links imported.", 15, DIM));
                pickCatalog = button("Import Atma Weapon file");
                pickCatalog.setOnClickListener(v -> pickCatalog());
                contents.addView(pickCatalog);
                Button release = button("Open Atma Weapon release page");
                release.setOnClickListener(v -> openReleasePage());
                contents.addView(release);
                if (catalogSize == 0) {
                    skipButton = button("Continue without a catalog");
                    skipButton.setOnClickListener(v -> goTo(PRESET));
                    footer.addView(skipButton, footer.getChildCount() - 1);
                }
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
                addAspectRatioSetting(contents);
                addCompanionSetting(contents);
                break;
        }
        setContentView(root);
    }

    private void addInstallProgress(LinearLayout parent) {
        installProgress = new InstallProgressView(this);
        parent.addView(installProgress, new LinearLayout.LayoutParams(-1, -2));
        if (!preparing) return;
        if (progressState != null) installProgress.show(progressState);
        else installProgress.busy("Checking selected mods…");
    }

    private GameActivity.AspectRatio aspectRatio() {
        return GameActivity.AspectRatio.read(prefs.getString(GameActivity.ASPECT_RATIO, null));
    }

    private void addAspectRatioSetting(LinearLayout parent) {
        Button setting = button("Aspect ratio · " + aspectRatio().label);
        setting.setOnClickListener(v -> {
            GameActivity.AspectRatio[] ratios = GameActivity.AspectRatio.values();
            String[] labels = new String[ratios.length];
            for (int i = 0; i < ratios.length; i++) labels[i] = ratios[i].label;
            new AlertDialog.Builder(this)
                    .setTitle("Aspect ratio")
                    .setSingleChoiceItems(labels, aspectRatio().ordinal(), (dialog, which) -> {
                        GameActivity.AspectRatio ratio = ratios[which];
                        prefs.edit().putString(GameActivity.ASPECT_RATIO, ratio.name()).apply();
                        setting.setText("Aspect ratio · " + ratio.label);
                        dialog.dismiss();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });
        parent.addView(setting);
    }

    private void addCompanionSetting(LinearLayout parent) {
        android.widget.CheckBox second = new android.widget.CheckBox(this);
        second.setText("Second-screen companion");
        second.setTextColor(TEXT);
        second.setChecked(prefs.getBoolean("companion", true));
        second.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("companion", on).apply());
        parent.addView(second);
    }

    private void goTo(int step) {
        if (preparing || importingCatalog) return;
        setupStep = step;
        setupMessage = "";
        prefs.edit().putInt(SETUP_STEP, step).apply();
        render();
    }

    private void nextStep() {
        if (setupStep == GAME && gamePath != null) goTo(CATALOG);
        else if (setupStep == CATALOG && catalogSize > 0) goTo(PRESET);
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

    private void pickCatalog() {
        if (importingCatalog) return;
        Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        startActivityForResult(open, REQ_CATALOG);
    }

    private void openReleasePage() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.nexusmods.com/finalfantasy6/mods/2?tab=files")));
        } catch (ActivityNotFoundException e) {
            report("Open Atma Weapon Multimod on Nexus Mods in a browser.");
        }
    }

    private void openSetupMods() {
        if (preparing) return;
        Intent open = new Intent(this, ModsActivity.class).putExtra(ModsActivity.EXTRA_SETUP, true);
        startActivityForResult(open, REQ_SETUP_MODS);
    }

    private void updateButtons() {
        boolean idle = !preparing && !importingCatalog;
        if (nextButton != null) nextButton.setEnabled(idle && (setupStep != GAME || gamePath != null && !checkingGame)
                && (setupStep != CATALOG || catalogSize > 0));
        if (playButton != null) playButton.setEnabled(idle && gamePath != null && !checkingGame);
        if (pickGame != null) pickGame.setEnabled(idle && !checkingGame);
        if (pickCatalog != null) pickCatalog.setEnabled(idle);
        if (backButton != null) backButton.setEnabled(idle);
        if (skipButton != null) skipButton.setEnabled(idle);
        if (cancelButton != null) {
            playButton.setVisibility(preparing ? View.GONE : View.VISIBLE);
            cancelButton.setVisibility(preparing ? View.VISIBLE : View.GONE);
            cancelButton.setEnabled(!cancelPreparation);
        }
    }

    private void report(String message) {
        if (setupStep == HOME) {
            if (lastRun != null) lastRun.setText(message);
        } else {
            setupMessage = message;
            if (setupStatus != null) {
                setupStatus.setText(message);
                setupStatus.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
            }
        }
    }

    @Override public void onBackPressed() {
        if (preparing && setupStep == READY) cancelPreparation();
        if (preparing || importingCatalog) return;
        if (setupStep > GAME) goTo(setupStep - 1);
        else super.onBackPressed();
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
            refreshCatalogSize();
            if (res == RESULT_OK) {
                goTo(READY);
                if (gamePath != null) play();
                else getIntent().putExtra("autoplay", true);
            } else {
                render();
            }
            return;
        }
        if (res != RESULT_OK) return;
        if (req == REQ_MODS_AND_PLAY) {
            if (gamePath != null) play();
            else getIntent().putExtra("autoplay", true);
        } else if (req == REQ_GAME_TREE && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                prefs.edit().putString("game_tree", uri.toString()).apply();
                report("");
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
                refreshCatalogSize();
                setupMessage = result;
                render();
            });
        });
    }

    private void refreshCatalogSize() {
        try {
            catalogSize = AtmaCatalog.load(this).entries().size();
        } catch (IOException error) {
            catalogSize = 0;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!preparing) refreshLastRun();
        refreshMods();
    }

    /** "primary:Games/FF6" (a folder picked in internal storage) -> /storage/emulated/0/Games/FF6. */
    static String treeToPath(String tree) {
        if (tree == null) return null;
        String doc = DocumentsContract.getTreeDocumentId(Uri.parse(tree));
        if (!doc.startsWith("primary:")) return null;          // SD cards: not yet
        return Environment.getExternalStorageDirectory().getAbsolutePath() + "/" + doc.substring(8);
    }

    private void play() {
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
            openMods(true);
            return;
        }
        String game = gamePath;
        preparing = true;
        cancelPreparation = false;
        progressState = null;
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
            try {
                profile = ModInstall.run(this, new File(game), selected, cancellation, update -> runOnUiThread(() -> {
                    if (isDestroyed() || !preparing || cancelPreparation) return;
                    progressState = update;
                    if (installProgress != null) installProgress.show(update);
                }));
                cancellation.check();
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    finishPreparing();
                    report(cancelPreparation ? "Canceled. Completed downloads are still on this device."
                            : "Could not prepare the selected mods.\n" + e.getMessage());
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
                report(profile == null ? "Starting original game…" : "Starting with your mod setup…");
                startActivity(new Intent(this, GameActivity.class)
                        .putExtra(GameActivity.EXTRA_GAME_DIR, game)
                        .putExtra(GameActivity.EXTRA_MODS_PROFILE, profile == null ? "" : profile.getAbsolutePath())
                        .putExtra(GameActivity.ASPECT_RATIO, aspectRatio().name())
                        .putExtra(GameActivity.EXTRA_COMPANION, prefs.getBoolean("companion", true)));
            });
        });
    }

    private void finishPreparing() {
        preparing = false;
        progressState = null;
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

    private void openMods(boolean play) {
        Intent intent = new Intent(this, ModsActivity.class).putExtra(ModsActivity.EXTRA_PLAY, play);
        if (canAccessGame()) intent.putExtra(ModsActivity.EXTRA_GAME, gamePath);
        if (play) startActivityForResult(intent, REQ_MODS_AND_PLAY);
        else startActivity(intent);
    }

    private void refreshLastRun() {
        if (lastRun == null) return;
        File log = GameActivity.logFile(this);
        if (!log.isFile()) {
            lastRun.setText("");
            return;
        }
        String t = GameActivity.tail(log, 4096).trim();
        String[] lines = t.split("\n");
        StringBuilder s = new StringBuilder("Last run:\n");
        for (int i = Math.max(0, lines.length - 14); i < lines.length; i++) s.append(lines[i]).append('\n');
        lastRun.setText(s.toString().trim());
    }

    private void refreshCore() {
        String info;
        try {
            info = NativeCore.buildInfo() + "\n" + NativeCore.probeGuestMemory().trim();
        } catch (Throwable t) {
            info = "native core failed to load: " + t;
        }
        coreStatus.setText(info);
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
                // Developer shortcut: `am start -n com.ff6recomp/.MainActivity --ez autoplay true`
                if (gamePath != null && getIntent().getBooleanExtra("autoplay", false)) {
                    getIntent().removeExtra("autoplay");
                    play();
                }
            });
        });
    }

    private void showGameStatus() {
        if (gameStatus != null) {
            gameStatus.setText(gameMessage);
            gameStatus.setTextColor(invalidGame ? 0xFFFF8A80 : TEXT);
        }
    }

    private void refreshMods() {
        if (modsStatus == null) return;
        Set<String> selected = ModsPrep.loadSelection(this);
        if (!selected.isEmpty()) {
            int missing = missingMods(selected);
            modsStatus.setText(selected.size() + " files selected · " + (missing == 0 ? "ready to apply" : missing + " to install"));
        } else {
            try {
                int count = AtmaCatalog.load(this).entries().size();
                modsStatus.setText(count == 0 ? "Import an Atma catalog or add local mods." : count + " catalog mods · original game selected");
            } catch (IOException e) {
                modsStatus.setText("Could not read the catalog. Import it again in Manage mods.");
            }
        }
    }

    private int missingMods(Set<String> selection) {
        int missing = 0;
        for (String file : selection) if (ModsPrep.local(this, file) == null) missing++;
        return missing;
    }

    // ---- small view helpers ------------------------------------------------------------------
    private LinearLayout card(LinearLayout parent, String heading) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundColor(CARD);
        c.setPadding(dp(16), dp(12), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(16);
        parent.addView(c, lp);
        TextView h = text(heading, 17, ACCENT);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        c.addView(h);
        return c;
    }

    TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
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
        super.onDestroy();
    }
}
