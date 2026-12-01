package com.ff6recomp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The pre-game Atma Weapon launcher. Options can be selected before their files are installed. */
public final class ModsActivity extends Activity {
    static final String EXTRA_GAME = "mods_game_dir";
    static final String EXTRA_PLAY = "mods_continue_to_play";
    static final String EXTRA_SETUP = "mods_first_run";
    private static final String PRESETS = "Presets", MUSIC = "Music", OTHER = "Other mods";
    private static final int REQ_CATALOG = 1, REQ_MOD = 2;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Map<String, Button> tabs = new LinkedHashMap<>();
    private final Set<String> selection = new LinkedHashSet<>();
    private final Set<String> installed = new LinkedHashSet<>();
    private AtmaOrder order;
    private AtmaPresets presets;
    private AtmaPreviews previews;
    private AtmaCatalog catalog = new AtmaCatalog();
    private LinearLayout contents, navigation;
    private ScrollView scroll;
    private ProgressBar progress;
    private Button catalogButton, importButton, installButton, cancelButton, playButton;
    private TextView status, details;
    private String page;
    private boolean busy, setup;
    private volatile boolean canceled;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        order = AtmaOrder.get(this);
        presets = AtmaPresets.get(this);
        previews = new AtmaPreviews(this);
        selection.addAll(ModsPrep.loadSelection(this));
        setup = getIntent().getBooleanExtra(EXTRA_SETUP, false);
        String first = setup ? order.options.values().stream().findFirst()
                .map(option -> option.section).orElse(MUSIC) : PRESETS;
        page = state == null ? first : state.getString("section", first);

        LinearLayout root = column();
        root.setBackgroundColor(MainActivity.BG);
        root.setPadding(dp(16), dp(10), dp(16), dp(8));
        LinearLayout header = new LinearLayout(this);
        header.addView(button("Back", v -> onBackPressed()));
        TextView title = text(setup ? "Customize mods" : "Atma Weapon", 22, MainActivity.ACCENT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(12), dp(8), 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        catalogButton = button("Catalog", v -> catalogMenu());
        importButton = button("Add mod file", v -> pick(REQ_MOD));
        header.addView(catalogButton);
        header.addView(importButton);
        root.addView(header);

        LinearLayout body = new LinearLayout(this);
        navigation = column();
        navigation.setPadding(0, 0, dp(8), 0);
        body.addView(scroller(navigation), new LinearLayout.LayoutParams(dp(174), -1));
        contents = column();
        contents.setPadding(dp(16), dp(4), dp(12), dp(8));
        scroll = scroller(contents);
        scroll.setBackgroundColor(MainActivity.CARD);
        body.addView(scroll, new LinearLayout.LayoutParams(0, -1, 1));
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        status = text("", 13, MainActivity.TEXT);
        details = text("", 13, MainActivity.DIM);
        details.setMaxLines(3);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        root.addView(details);
        root.addView(progress, new LinearLayout.LayoutParams(-1, dp(4)));
        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(android.view.Gravity.CENTER_VERTICAL);
        footer.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        installButton = button("Install selection", v -> install(false));
        cancelButton = button("Cancel", v -> cancel());
        cancelButton.setVisibility(View.GONE);
        footer.addView(cancelButton);
        if (setup) {
            playButton = button("Play", v -> finishToPlay());
            footer.addView(playButton);
        } else {
            footer.addView(installButton);
        }
        if (!setup && getIntent().getBooleanExtra(EXTRA_PLAY, false)) {
            playButton = button("Install and play", v -> install(true));
            footer.addView(playButton);
        }
        root.addView(footer);
        setContentView(root);

        if (!setup) addTab(PRESETS);
        for (AtmaOrder.Option option : order.options.values()) {
            if (option.section.equals("Fonts and interface")) addTab(MUSIC);
            addTab(option.section);
        }
        addTab(MUSIC);
        addTab(OTHER);
        loadCatalog();
        show(page, true);
    }

    private void addTab(String label) {
        if (tabs.containsKey(label)) return;
        Button tab = button(label, v -> show(label, true));
        tabs.put(label, tab);
        navigation.addView(tab, new LinearLayout.LayoutParams(-1, -2));
    }

    private void show(String label, boolean resetScroll) {
        page = label;
        Set<String> local = ModsPrep.available(this);
        installed.clear();
        for (String file : local) installed.add(AtmaCatalog.key(file));
        for (Map.Entry<String, Button> entry : tabs.entrySet())
            entry.getValue().setTextColor(page.equals(entry.getKey()) ? MainActivity.ACCENT : MainActivity.TEXT);
        contents.removeAllViews();
        TextView name = text(page, 19, MainActivity.TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        contents.addView(name);
        if (page.equals(PRESETS)) {
            if (catalog.entries().isEmpty()) {
                contents.addView(text("Import the Atma Weapon release ZIP or URLs.ini to download mods here.", 14, MainActivity.DIM));
                contents.addView(button("Import catalog", v -> catalogMenu()));
            }
            for (Map.Entry<String, Map<String, String>> p : presets.presets.entrySet()) {
                Set<String> files = order.preset(p.getValue());
                contents.addView(choiceRow(p.getKey(), files.size() + " files", v -> usePreset(p.getKey(), files)));
            }
            contents.addView(choiceRow("Create your own", "Start with the original game", v -> usePreset("Create your own", new LinkedHashSet<>())));
        } else if (page.equals(MUSIC)) {
            for (String song : presets.songs.keySet()) {
                Map<String, String> choices = new LinkedHashMap<>();
                choices.put(AtmaPresets.DEFAULT, "Original track");
                for (String file : order.files("bgm_" + song, null)) choices.put(file, presets.arrangement(file));
                addOption(presets.title(song), "bgm_" + song, choices);
            }
        } else if (page.equals(OTHER)) {
            Map<String, String> other = new LinkedHashMap<>();
            for (AtmaCatalog.Entry entry : catalog.entries()) addOther(other, entry.file);
            for (String file : local) addOther(other, file);
            if (other.isEmpty()) contents.addView(text("Add a .7z, .zip, .ips or .dif file to use a local mod.", 14, MainActivity.DIM));
            for (String file : other.values()) {
                String key = AtmaCatalog.key(file);
                boolean selected = selection.stream().anyMatch(f -> AtmaCatalog.key(f).equals(key));
                String availability = availability(Collections.singletonList(file));
                contents.addView(choiceRow(file, selected ? "Selected · " + availability : availability, v -> {
                    Set<String> next = new LinkedHashSet<>(selection);
                    if (selected) next.removeIf(f -> AtmaCatalog.key(f).equals(key));
                    else next.add(file);
                    save(next);
                }));
            }
        } else {
            for (AtmaOrder.Option option : order.options.values())
                if (page.equals(option.section)) addOption(option.title, option.key, option.choices);
        }
        if (resetScroll) scroll.scrollTo(0, 0);
        refreshStatus();
    }

    private void addOther(Map<String, String> other, String file) {
        AtmaOrder.Item item = order.item(file);
        if (ModsPrep.supported(file) && (item == null || !(item.var.startsWith("bgm_") || order.options.containsKey(item.var))))
            other.putIfAbsent(AtmaCatalog.key(file), file);
    }

    private void addOption(String title, String key, Map<String, String> choices) {
        List<String> values = new ArrayList<>(choices.keySet());
        List<String> names = new ArrayList<>(choices.values());
        String[] labels = new String[values.size()];
        int checked = 0, best = -1, original = 0;
        String current = "";
        for (int i = 0; i < values.size(); i++) {
            List<String> files = order.files(key, values.get(i));
            String label = choices.get(values.get(i));
            labels[i] = files.isEmpty() ? label : label + " · " + availability(files);
            if (files.isEmpty()) original = i;
            // An installer choice can share a base archive with another choice.
            if (selection.containsAll(files) && files.size() > best) {
                best = files.size();
                current = labels[i];
                checked = i;
            }
        }
        final int selected = checked, baseline = original;
        contents.addView(choiceRow(title, current, v -> new ModChoiceDialog(this, previews, io, key,
                values, names, labels, baseline, selected, position -> {
                    Set<String> next = new LinkedHashSet<>(selection);
                    order.select(next, key, values.get(position));
                    save(next);
                }, () -> pick(REQ_CATALOG)).show(title)));
    }

    private String availability(List<String> files) {
        int missing = 0;
        for (String file : files) {
            if (installed.contains(AtmaCatalog.key(file))) continue;
            if (catalog.entry(file) == null) return "File required";
            missing++;
        }
        return missing == 0 ? "On device" : "Download";
    }

    private void usePreset(String name, Set<String> files) {
        if (!selection.isEmpty() && !selection.equals(files)) {
            new AlertDialog.Builder(this).setTitle(name)
                    .setMessage("Replace your current mod choices?")
                    .setPositiveButton("Use preset", (d, which) -> save(files))
                    .setNegativeButton(android.R.string.cancel, null).show();
        } else {
            save(files);
        }
    }

    private void save(Set<String> next) {
        if (!ModsPrep.saveSelection(this, next)) {
            details.setText("Could not save your mod choices. Check available storage.");
            return;
        }
        selection.clear();
        selection.addAll(next);
        details.setText("");
        show(page, false);
    }

    private void refreshStatus() {
        int missing = 0;
        for (String file : selection) if (!installed.contains(AtmaCatalog.key(file))) missing++;
        status.setText(selection.isEmpty() ? "Original game" : selection.size() + " selected"
                + (busy ? "" : " · " + missing + " missing"));
        installButton.setEnabled(!busy && !selection.isEmpty());
        if (playButton != null) playButton.setEnabled(!busy);
    }

    private void catalogMenu() {
        int total = catalog.entries().size();
        new AlertDialog.Builder(this).setTitle("Atma Weapon catalog")
                .setMessage((total == 0 ? "Import the Atma Weapon 2026 release ZIP for download links and visual previews."
                        : total + " playable mod links.")
                        + (previews.ready() ? "\nVisual previews are ready." : "\nTo add previews, import the release ZIP or its installer EXE."))
                .setPositiveButton("Import file", (d, which) -> pick(REQ_CATALOG))
                .setNeutralButton("Open release page", (d, which) -> {
                    Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.nexusmods.com/finalfantasy6/mods/2?tab=files"));
                    try { startActivity(open); }
                    catch (android.content.ActivityNotFoundException e) { details.setText("Open Atma Weapon Multimod on Nexus Mods in a browser."); }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void pick(int request) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        startActivityForResult(i, request);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null || busy) return;
        Uri uri = data.getData();
        if (request == REQ_CATALOG) {
            run("Importing Atma Weapon files…", p -> {
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    return AtmaCatalog.install(this, input, previews, p);
                }
            }, () -> {
                loadCatalog();
                show(page, false);
            });
        } else if (request == REQ_MOD) {
            run("Importing mod…", p -> {
                String name = documentName(uri);
                AtmaOrder.Item item = order.item(name);
                String filename = item == null ? name : item.file;
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    AtmaDownloads.save(this, filename, input, -1, "Importing " + filename, p);
                }
                return filename + " is on this device.";
            }, () -> show(page, false));
        }
    }

    private String documentName(Uri uri) throws IOException {
        try (android.database.Cursor cursor = getContentResolver().query(uri,
                new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) return cursor.getString(0);
        }
        throw new IOException("Could not read the mod filename.");
    }

    private void loadCatalog() {
        try {
            catalog = AtmaCatalog.load(this);
        } catch (IOException e) {
            details.setText("Catalog · " + e.getMessage());
        }
    }

    private void install(boolean play) {
        Set<String> files = new LinkedHashSet<>(selection);
        run("Checking selected mods…", p -> {
            AtmaDownloads.install(this, catalog, files, p);
            String game = getIntent().getStringExtra(EXTRA_GAME);
            if (game != null) ModsPrep.prepare(this, new File(game), p);
            return files.isEmpty() ? "Original game ready." : game == null
                    ? "Files ready. Import your Steam folder to apply them." : "Mod setup ready.";
        }, () -> {
            show(page, false);
            if (play) finishToPlay();
        });
    }

    private void finishToPlay() {
        setResult(RESULT_OK);
        finish();
    }

    private interface Work {
        String execute(ModsPrep.Progress progress) throws IOException;
    }

    private void run(String initial, Work work, Runnable completed) {
        if (busy) return;
        canceled = false;
        setBusy(true);
        details.setText(initial);
        ModsPrep.Progress updates = new ModsPrep.Progress() {
            @Override public void step(String message) {
                runOnUiThread(() -> {
                    if (busy && !canceled) details.setText(message);
                });
            }

            @Override public void check() throws IOException {
                ModsPrep.Progress.super.check();
                if (canceled) throw new InterruptedIOException("Canceled.");
            }
        };
        io.execute(() -> {
            String message;
            boolean success;
            try {
                message = work.execute(updates);
                success = !canceled;
            } catch (Exception e) {
                success = false;
                message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            String result = message;
            boolean ok = success;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                setBusy(false);
                details.setText(canceled ? "Canceled. Completed files are still on this device." : result);
                if (ok && !canceled) completed.run();
                else show(page, false);
            });
        });
    }

    private void setBusy(boolean working) {
        busy = working;
        contents.setKeepScreenOn(working);
        progress.setVisibility(working ? View.VISIBLE : View.GONE);
        cancelButton.setVisibility(working ? View.VISIBLE : View.GONE);
        cancelButton.setEnabled(working);
        catalogButton.setEnabled(!working);
        importButton.setEnabled(!working);
        refreshStatus();
    }

    private void cancel() {
        canceled = true;
        cancelButton.setEnabled(false);
        details.setText("Canceling…");
    }

    @Override
    public void onBackPressed() {
        if (busy) cancel();
        else super.onBackPressed();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putString("section", page);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onDestroy() {
        canceled = true;
        io.shutdownNow();
        super.onDestroy();
    }

    private View choiceRow(String name, String subtitle, View.OnClickListener action) {
        TextView row = text(name + "\n" + subtitle, 15, MainActivity.TEXT);
        row.setMinHeight(dp(48));
        row.setPadding(dp(8), dp(6), dp(8), dp(6));
        android.util.TypedValue background = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, background, true);
        row.setBackgroundResource(background.resourceId);
        row.setOnClickListener(v -> {
            if (!busy) action.onClick(v);
        });
        row.setFocusable(true);
        return row;
    }

    private LinearLayout column() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        return col;
    }

    private ScrollView scroller(LinearLayout contents) {
        ScrollView view = new ScrollView(this);
        view.setFillViewport(true);
        view.addView(contents);
        return view;
    }

    private Button button(String label, View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(action);
        return b;
    }

    private TextView text(String label, int sp, int color) {
        TextView v = new TextView(this);
        v.setText(label);
        v.setTextColor(color);
        v.setTextSize(sp);
        return v;
    }

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }
}
