package com.ff6recomp;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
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
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The launcher. Game: import and verify the Steam folder. Mods: Atma Weapon's catalog. Play:
 * prepares the selected mods and starts GameActivity (the lifted game, its own process), with the
 * second-screen companion unless switched off here.
 */
public final class MainActivity extends Activity {
    private static final int REQ_GAME_TREE = 1, REQ_URLS_INI = 2;
    static final int BG = 0xFF101418, CARD = 0xFF1B2128, ACCENT = 0xFFE0B050, TEXT = 0xFFE8E8E8, DIM = 0xFF9AA4AE;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private TextView gameStatus, modsStatus, coreStatus, lastRun;
    private Button playButton, browseMods;
    /** The verified game folder as a file path the native game can open, or null. */
    private String gamePath;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("ff6recomp", MODE_PRIVATE);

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
        Button importGame = button("Import Steam folder…");
        importGame.setOnClickListener(v -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_GAME_TREE));
        game.addView(importGame);
        game.addView(text("Copy your Steam \"Final Fantasy 6\" folder to this device, then pick it here. "
                + "Developer shortcut: adb push it to Android/data/com.ff6recomp/files/game.", 12, DIM));

        // Mods
        LinearLayout mods = card(col, "Mods · Atma Weapon catalog");
        modsStatus = text("No catalog imported.", 15, TEXT);
        mods.addView(modsStatus);
        LinearLayout row = new LinearLayout(this);
        Button importIni = button("Import URLs.ini…");
        importIni.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_URLS_INI);
        });
        browseMods = button("Browse mods");
        browseMods.setOnClickListener(v -> startActivity(new Intent(this, ModsActivity.class)));
        row.addView(importIni);
        row.addView(browseMods);
        mods.addView(row);
        mods.addView(text("Pick the URLs.ini from your Atma Weapon download. Atma Weapon itself is never run: "
                + "installing and applying mods arrives with M4 (mods) and M5 (downloads).", 12, DIM));

        // Play
        LinearLayout play = card(col, "Play");
        playButton = button("Play");
        playButton.setEnabled(false);
        playButton.setOnClickListener(v -> play());
        play.addView(playButton);
        android.widget.CheckBox second = new android.widget.CheckBox(this);
        second.setText("Second screen: the party companion (AYN Thor and other dual-screen devices)");
        second.setTextColor(TEXT);
        second.setChecked(prefs.getBoolean("companion", true));
        second.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("companion", on).apply());
        play.addView(second);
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
        refreshGame();
        refreshMods();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_GAME_TREE) {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            prefs.edit().putString("game_tree", uri.toString()).apply();
            refreshGame();
        } else if (req == REQ_URLS_INI) {
            io.execute(() -> {
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(catalogFile())) {
                    byte[] buf = new byte[1 << 15];
                    for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                } catch (Exception e) {
                    runOnUiThread(() -> modsStatus.setText("Could not read that file: " + e.getMessage()));
                    return;
                }
                runOnUiThread(this::refreshMods);
            });
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshLastRun();
    }

    /** "primary:Games/FF6" (a folder picked in internal storage) -> /storage/emulated/0/Games/FF6. */
    static String treeToPath(String tree) {
        if (tree == null) return null;
        String doc = DocumentsContract.getTreeDocumentId(Uri.parse(tree));
        if (!doc.startsWith("primary:")) return null;          // SD cards: not yet
        return Environment.getExternalStorageDirectory().getAbsolutePath() + "/" + doc.substring(8);
    }

    private void play() {
        if (gamePath == null) return;
        boolean ownFolder = gamePath.startsWith(getExternalFilesDir(null).getAbsolutePath());
        if (!ownFolder && !Environment.isExternalStorageManager()) {
            lastRun.setText("The game reads its files straight from " + gamePath
                    + ". Allow \"All files access\" for FF6Recomp on the next screen, then press Play again.");
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        // Mods: extract the selected archives, patch the ROM, list the exe patches (ModsPrep), then
        // start the game with the resulting profile.
        String game = gamePath;
        lastRun.setText("Preparing mods…");
        io.execute(() -> {
            String profile = "", note;
            try {
                File pf = ModsPrep.prepare(this, new File(game), msg -> runOnUiThread(() -> lastRun.setText(msg)));
                if (pf != null) profile = pf.getAbsolutePath();
                note = pf == null ? "No mods selected." : "Mods ready.";
            } catch (Exception e) {
                note = "Mods could not be prepared (" + e.getMessage() + "): starting without them.";
            }
            String p = profile, n = note;
            runOnUiThread(() -> {
                lastRun.setText(n);
                startActivity(new Intent(this, GameActivity.class)
                        .putExtra(GameActivity.EXTRA_GAME_DIR, game)
                        .putExtra(GameActivity.EXTRA_MODS_PROFILE, p)
                        .putExtra(GameActivity.EXTRA_COMPANION, prefs.getBoolean("companion", true)));
            });
        });
    }

    private void refreshLastRun() {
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
        gameStatus.setText("Checking…");
        io.execute(() -> {
            GameFiles.Result r = null;
            String where = null;
            File dev = new File(getExternalFilesDir(null), "game");
            String tree = prefs.getString("game_tree", null);
            if (new File(dev, "FF6.exe").isFile()) {
                r = GameFiles.checkDir(dev);
                where = "Android/data/com.ff6recomp/files/game";
            } else if (tree != null) {
                r = GameFiles.checkTree(getContentResolver(), Uri.parse(tree));
                where = Uri.parse(tree).getLastPathSegment();
            }
            GameFiles.Result fr = r;
            String fw = where;
            String path = r == null || !r.ok() ? null
                    : new File(dev, "FF6.exe").isFile() ? dev.getAbsolutePath() : treeToPath(tree);
            runOnUiThread(() -> {
                gamePath = path;
                playButton.setEnabled(path != null);
                // Developer shortcut: `am start -n com.ff6recomp/.MainActivity --ez autoplay true`
                if (path != null && getIntent().getBooleanExtra("autoplay", false)) {
                    getIntent().removeExtra("autoplay");
                    play();
                }
                if (fr == null) {
                    gameStatus.setText("No game imported.");
                    return;
                }
                gameStatus.setText((fr.ok() ? "✔ Ready: " : "✘ Not usable: ") + fw + "\n" + fr.describe());
                gameStatus.setTextColor(fr.ok() ? TEXT : 0xFFFF8A80);
            });
        });
    }

    private void refreshMods() {
        File f = catalogFile();
        File dev = new File(getExternalFilesDir(null), "atma/URLs.ini");
        File use = f.isFile() ? f : dev.isFile() ? dev : null;
        browseMods.setEnabled(use != null);
        if (use == null) {
            modsStatus.setText("No catalog imported.");
            return;
        }
        try (FileReader r = new FileReader(use)) {
            AtmaCatalog cat = AtmaCatalog.parse(r);
            modsStatus.setText(String.format("URLs.ini: %d categories, %d files", cat.sections.size(), cat.fileCount()));
        } catch (Exception e) {
            modsStatus.setText("Catalog unreadable: " + e.getMessage());
        }
    }

    File catalogFile() {
        File dir = new File(getFilesDir(), "atma");
        dir.mkdirs();
        return new File(dir, "URLs.ini");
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

    private Button button(String s) {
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
        io.shutdown();
        super.onDestroy();
    }
}
