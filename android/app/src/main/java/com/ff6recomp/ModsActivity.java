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
    /** Downloaded Mods: the same screen, showing only what is on the device. */
    static final String EXTRA_DOWNLOADED = "mods_downloaded_only";
    private static final String PRESETS = "Presets", MUSIC = "Music", OTHER = "Other mods";
    private static final int REQ_CATALOG = 1, REQ_MOD = 2;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Map<String, Ff6Menu.Row> tabs = new LinkedHashMap<>();
    private final Set<String> selection = new LinkedHashSet<>();
    private final Set<String> installed = new LinkedHashSet<>();
    private AtmaOrder order;
    private AtmaPresets presets;
    private AtmaPreviews previews;
    private AtmaCatalog catalog = new AtmaCatalog();
    private LinearLayout contents, navigation;
    private ScrollView scroll;
    private InstallProgressView progress;
    private Button catalogButton, importButton, installButton, cancelButton, playButton;
    private TextView status, details;
    private String page;
    private boolean busy, setup, downloadedOnly;
    private volatile boolean canceled;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        order = AtmaOrder.get(this);
        presets = AtmaPresets.get(this);
        previews = new AtmaPreviews(this);
        selection.addAll(ModsPrep.loadSelection(this));
        setup = getIntent().getBooleanExtra(EXTRA_SETUP, false);
        downloadedOnly = getIntent().getBooleanExtra(EXTRA_DOWNLOADED, false);
        for (String file : ModsPrep.available(this)) installed.add(AtmaCatalog.key(file));
        String first = setup || downloadedOnly ? order.options.values().stream()
                .filter(option -> !downloadedOnly || hasInstalled(option.key, option.choices.keySet()))
                .findFirst().map(option -> option.section).orElse(downloadedOnly ? OTHER : MUSIC) : PRESETS;
        page = state == null ? first : state.getString("section", first);

        LinearLayout root = column();
        root.setBackgroundColor(Ff6Menu.BACKDROP);
        root.setPadding(dp(14), dp(10), dp(14), dp(8));
        LinearLayout header = new LinearLayout(this);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.setPadding(0, dp(4), 0, dp(6));
        header.addView(button("Back", v -> onBackPressed()));
        TextView title = Ff6Menu.text(this, setup ? "Customize mods" : downloadedOnly ? "Downloaded Mods" : "Mods Options",
                24, Ff6Menu.GOLD, true);
        title.setPadding(dp(14), dp(8), 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        catalogButton = button("Catalog", v -> catalogMenu());
        importButton = button("Add mod file", v -> pick(REQ_MOD));
        header.addView(catalogButton);
        header.addView(importButton);
        root.addView(header);

        LinearLayout body = new LinearLayout(this);
        body.setPadding(0, dp(8), 0, dp(4));
        navigation = column();
        navigation.setPadding(dp(4), dp(10), dp(8), dp(10));
        ScrollView side = scroller(navigation);
        side.setBackground(Ff6Menu.window(this));
        body.addView(side, new LinearLayout.LayoutParams(dp(250), -1));
        contents = column();
        contents.setPadding(dp(18), dp(12), dp(16), dp(12));
        scroll = scroller(contents);
        scroll.setBackground(Ff6Menu.window(this));
        LinearLayout.LayoutParams panel = new LinearLayout.LayoutParams(0, -1, 1);
        panel.leftMargin = dp(12);
        body.addView(scroll, panel);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        status = text("", 15, Ff6Menu.TEXT);
        details = text("", 14, Ff6Menu.LABEL);
        details.setMaxLines(3);
        progress = new InstallProgressView(this);
        root.addView(details);
        root.addView(progress, new LinearLayout.LayoutParams(-1, -2));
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

        if (!setup && !downloadedOnly) addTab(PRESETS);
        boolean music = !downloadedOnly || hasInstalledMusic();
        for (AtmaOrder.Option option : order.options.values()) {
            if (option.section.equals("Fonts and interface") && music) addTab(MUSIC);
            if (!downloadedOnly || hasInstalled(option.key, option.choices.keySet())) addTab(option.section);
        }
        if (music) addTab(MUSIC);
        addTab(OTHER);
        loadCatalog();
        show(page, true);
    }

    private void addTab(String label) {
        if (tabs.containsKey(label)) return;
        Ff6Menu.Row tab = new Ff6Menu.Row(this, label, 17, Ff6Menu.TEXT);
        tab.setOnClickListener(v -> show(label, true));
        tabs.put(label, tab);
        navigation.addView(tab, new LinearLayout.LayoutParams(-1, -2));
    }

    private void show(String label, boolean resetScroll) {
        page = label;
        Set<String> local = ModsPrep.available(this);
        installed.clear();
        for (String file : local) installed.add(AtmaCatalog.key(file));
        for (Map.Entry<String, Ff6Menu.Row> entry : tabs.entrySet()) {
            boolean here = page.equals(entry.getKey());
            entry.getValue().setChosen(here);
            entry.getValue().label.setTextColor(here ? Ff6Menu.GOLD : Ff6Menu.TEXT);
        }
        contents.removeAllViews();
        TextView name = Ff6Menu.text(this, page, 22, Ff6Menu.GOLD, true);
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
            if (!downloadedOnly) for (AtmaCatalog.Entry entry : catalog.entries()) addOther(other, entry.file);
            for (String file : local) addOther(other, file);
            if (other.isEmpty()) contents.addView(text(downloadedOnly ? "No other mods downloaded."
                    : "Add a .7z, .zip, .ips or .dif file to use a local mod.", 14, MainActivity.DIM));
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

    /** Some choice of this option, other than the original, is entirely on the device. */
    private boolean hasInstalled(String key, java.util.Collection<String> values) {
        for (String value : values) {
            List<String> files = order.files(key, value);
            if (files.isEmpty()) continue;
            boolean all = true;
            for (String file : files) all &= installed.contains(AtmaCatalog.key(file));
            if (all) return true;
        }
        return false;
    }

    private boolean hasInstalledMusic() {
        for (String song : presets.songs.keySet())
            for (String file : order.files("bgm_" + song, null))
                if (installed.contains(AtmaCatalog.key(file))) return true;
        return false;
    }

    private void addOption(String title, String key, Map<String, String> choices) {
        if (downloadedOnly) {                      // the original, and what is on the device
            Map<String, String> kept = new LinkedHashMap<>();
            boolean any = false;
            for (Map.Entry<String, String> c : choices.entrySet()) {
                List<String> files = order.files(key, c.getKey());
                boolean all = true;
                for (String file : files) all &= installed.contains(AtmaCatalog.key(file));
                if (all) kept.put(c.getKey(), c.getValue());
                any |= all && !files.isEmpty();
            }
            if (!any) return;
            choices = kept;
        }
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
        String game = getIntent().getStringExtra(EXTRA_GAME);
        run("Checking selected mods…", p -> {
            ModInstall.run(this, game == null ? null : new File(game), files, p, update -> runOnUiThread(() -> {
                if (busy && !canceled) progress.show(update);
            }));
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
        details.setText("");
        progress.busy(initial);
        ModsPrep.Progress updates = new ModsPrep.Progress() {
            @Override public void step(String message) {
                runOnUiThread(() -> {
                    if (busy && !canceled) progress.detail(message);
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
        if (!working) progress.hide();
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

    /** A choice in the menu's look: the name in white, what is chosen or needed in cyan below. */
    private View choiceRow(String name, String subtitle, View.OnClickListener action) {
        Ff6Menu.Row row = new Ff6Menu.Row(this, "", 18, Ff6Menu.TEXT);
        android.text.SpannableStringBuilder s = new android.text.SpannableStringBuilder(name);
        if (subtitle != null && !subtitle.isEmpty()) {
            int start = s.length() + 1;
            s.append('\n').append(subtitle);
            s.setSpan(new android.text.style.ForegroundColorSpan(Ff6Menu.LABEL), start, s.length(), 0);
            s.setSpan(new android.text.style.RelativeSizeSpan(0.8f), start, s.length(), 0);
            s.setSpan(new android.text.style.StyleSpan(Typeface.NORMAL), start, s.length(), 0);
        }
        row.label.setText(s);
        row.setMinimumHeight(dp(56));
        row.setOnClickListener(v -> {
            if (!busy) action.onClick(v);
        });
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
        Button b = Ff6Menu.button(this, label, action);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(8);
        b.setLayoutParams(lp);
        return b;
    }

    private TextView text(String label, int sp, int color) {
        int c = color == MainActivity.DIM ? Ff6Menu.LABEL : color == MainActivity.ACCENT ? Ff6Menu.GOLD
                : color == MainActivity.TEXT ? Ff6Menu.TEXT : color;
        return Ff6Menu.text(this, label, sp, c, false);
    }

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }
}
