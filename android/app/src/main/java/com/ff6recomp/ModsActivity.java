package com.ff6recomp;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Atma Weapon's catalog by category, with a switch for every file the player has in the app's
 * atma/Mods or atma/Patches folder. Choices follow the installer's options (AtmaOrder): files of
 * one option are alternatives (one title screen, one version of each song), files of the same
 * option value go together (Celes restoration's ROM and exe patches). The selection is applied
 * when the game starts (ModsPrep). Downloading from the catalog arrives with M5.
 */
public final class ModsActivity extends Activity {
    private final Map<String, CheckBox> boxes = new HashMap<>();
    private final Map<String, TextView> songRows = new HashMap<>();
    private Set<String> selection;
    private AtmaOrder order;
    private AtmaPresets presets;
    private TextView presetStatus;
    private boolean updating;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        selection = ModsPrep.loadSelection(this);
        order = AtmaOrder.get(this);
        presets = AtmaPresets.get(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(24), dp(20), dp(24), dp(24));

        TextView title = text("Atma Weapon mods", 22, MainActivity.ACCENT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        col.addView(text("Put mod archives (.7z) in " + ModsPrep.modsDir(this).getAbsolutePath()
                + " and patches (.dif, .ips) in " + ModsPrep.patchesDir(this).getAbsolutePath()
                + ". Files there can be switched on below; they are applied when the game starts, "
                + "without changing your game folder. Downloading from the catalog comes with M5.", 13, MainActivity.DIM));

        addPresets(col);
        addMusic(col);

        File f = new File(new File(getFilesDir(), "atma"), "URLs.ini");
        if (!f.isFile()) f = new File(getExternalFilesDir(null), "atma/URLs.ini");
        List<String> known = new ArrayList<>();
        try (FileReader r = new FileReader(f)) {
            AtmaCatalog cat = AtmaCatalog.parse(r);
            for (Map.Entry<String, List<AtmaCatalog.Entry>> s : cat.sections.entrySet()) {
                if (s.getKey().equalsIgnoreCase("Tools")) continue;   // Windows tools: not needed here
                int have = 0;
                for (AtmaCatalog.Entry e : s.getValue()) {
                    known.add(e.file.toLowerCase(Locale.ROOT));
                    if (ModsPrep.local(this, e.file) != null) have++;
                }
                List<String> files = new ArrayList<>();
                for (AtmaCatalog.Entry e : s.getValue()) files.add(e.file);
                addSection(col, s.getKey(), files, have);
            }
        } catch (Exception e) {
            col.addView(text("No catalog: import Atma Weapon's URLs.ini first (" + e.getMessage() + ")", 15, 0xFFFF8A80));
        }
        // files in the folders that the catalog does not list
        List<String> other = new ArrayList<>();
        for (File dir : new File[] {ModsPrep.modsDir(this), ModsPrep.patchesDir(this)}) {
            File[] list = dir.listFiles();
            if (list != null) for (File x : list)
                if (x.isFile() && !known.contains(x.getName().toLowerCase(Locale.ROOT))) other.add(x.getName());
        }
        if (!other.isEmpty()) addSection(col, "Other files in your folders", other, other.size());

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(MainActivity.BG);
        scroll.addView(col);
        setContentView(scroll);
    }

    private void addSection(LinearLayout col, String name, List<String> files, int have) {
        String label = name + "  (" + files.size() + (have > 0 ? ", " + have + " on this device)" : ")");
        TextView head = text("▸ " + label, 17, have > 0 ? MainActivity.TEXT : MainActivity.DIM);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setPadding(0, dp(10), 0, dp(6));
        LinearLayout items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        items.setVisibility(View.GONE);
        for (String file : files) {
            boolean local = ModsPrep.local(this, file) != null;
            CheckBox cb = new CheckBox(this);
            cb.setText(file + (local ? "" : "   · not on this device"));
            cb.setTextColor(local ? MainActivity.TEXT : MainActivity.DIM);
            cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            cb.setEnabled(local);
            cb.setChecked(local && selection.contains(file));
            cb.setOnCheckedChangeListener((b, on) -> toggle(file, on));
            boxes.put(file, cb);
            items.addView(cb);
        }
        head.setOnClickListener(v -> {
            boolean open = items.getVisibility() == View.VISIBLE;
            items.setVisibility(open ? View.GONE : View.VISIBLE);
            head.setText((open ? "▸ " : "▾ ") + label);
        });
        col.addView(head);
        col.addView(items);
    }

    /** Apply one switch with the installer's option rules, then save. */
    private void toggle(String file, boolean on) {
        if (updating) return;
        updating = true;
        AtmaOrder.Item it = order.item(file);
        if (on) {
            selection.add(file);
            if (it != null && it.var != null) {
                for (Map.Entry<String, CheckBox> e : boxes.entrySet()) {
                    AtmaOrder.Item o = order.item(e.getKey());
                    if (o == null || e.getKey().equals(file) || !it.var.equals(o.var)) continue;
                    boolean together = it.value.equals(o.value) && e.getValue().isEnabled();
                    e.getValue().setChecked(together);
                    if (together) selection.add(e.getKey()); else selection.remove(e.getKey());
                }
            }
        } else {
            selection.remove(file);
            if (it != null && it.var != null) {
                for (Map.Entry<String, CheckBox> e : boxes.entrySet()) {
                    AtmaOrder.Item o = order.item(e.getKey());
                    if (o != null && it.var.equals(o.var) && it.value.equals(o.value)) {
                        e.getValue().setChecked(false);
                        selection.remove(e.getKey());
                    }
                }
            }
        }
        updating = false;
        save();
        refreshMusic();
    }

    private void save() {
        if (!ModsPrep.saveSelection(this, selection))
            android.widget.Toast.makeText(this, "Could not save your selection in "
                    + ModsPrep.root(this).getAbsolutePath() + ": it lasts only while this screen is open.",
                    android.widget.Toast.LENGTH_LONG).show();
    }

    // ---- presets ----------------------------------------------------------------------------

    /** The installer's preset buttons: each replaces the selection with the preset's files. */
    private void addPresets(LinearLayout col) {
        TextView head = text("Presets", 17, MainActivity.TEXT);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setPadding(0, dp(14), 0, dp(4));
        col.addView(head);
        col.addView(text("Atma Weapon's curated bundles. A preset switches on its files that are on this "
                + "device (and switches everything else off); you can change single files below.", 13, MainActivity.DIM));
        LinearLayout row = new LinearLayout(this);
        for (String name : presets.presets.keySet()) row.addView(presetButton(name, name));
        row.addView(presetButton("Create your own", null));
        col.addView(row);
        presetStatus = text("", 13, MainActivity.TEXT);
        col.addView(presetStatus);
    }

    private android.widget.Button presetButton(String label, String preset) {
        android.widget.Button b = new android.widget.Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> applyPreset(preset));
        return b;
    }

    private void applyPreset(String name) {
        Map<String, String> opts = name == null ? null : presets.presets.get(name);
        Set<String> next = new java.util.HashSet<>();
        int want = 0;
        if (opts != null) {
            for (AtmaOrder.Item it : order.items()) {
                if (it.var == null) continue;
                String v = opts.get(it.var);
                if (v == null || !v.equalsIgnoreCase(it.value)) continue;
                want++;
                if (ModsPrep.local(this, it.file) != null) next.add(it.file);
            }
        }
        selection.clear();
        selection.addAll(next);
        save();
        refreshBoxes();
        refreshMusic();
        if (name == null) presetStatus.setText("Everything is switched off: pick files below.");
        else presetStatus.setText(name + ": " + next.size() + " of its " + want + " files are on this device and "
                + "switched on" + (want > next.size() ? "; the others arrive with downloads (M5)." : "."));
    }

    /** Checkboxes follow the selection (presets and the music picker change it from outside). */
    private void refreshBoxes() {
        updating = true;
        for (Map.Entry<String, CheckBox> e : boxes.entrySet())
            e.getValue().setChecked(e.getValue().isEnabled() && selection.contains(e.getKey()));
        updating = false;
    }

    // ---- music ------------------------------------------------------------------------------

    /** One row per song: the arrangement in use, picked from the catalog's archives for it. */
    private void addMusic(LinearLayout col) {
        if (presets.songs.isEmpty()) return;
        String label = "Music  (" + presets.songs.size() + " songs)";
        TextView head = text("▸ " + label, 17, MainActivity.TEXT);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setPadding(0, dp(14), 0, dp(6));
        LinearLayout items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        items.setVisibility(View.GONE);
        for (String song : presets.songs.keySet()) {
            TextView row = text("", 14, MainActivity.TEXT);
            row.setPadding(dp(8), dp(8), dp(8), dp(8));
            row.setOnClickListener(v -> pickSong(song));
            songRows.put(song, row);
            items.addView(row);
        }
        head.setOnClickListener(v -> {
            boolean open = items.getVisibility() == View.VISIBLE;
            items.setVisibility(open ? View.GONE : View.VISIBLE);
            head.setText((open ? "▸ " : "▾ ") + label);
        });
        col.addView(head);
        col.addView(items);
        refreshMusic();
    }

    private List<AtmaOrder.Item> arrangements(String song) {
        List<AtmaOrder.Item> out = new ArrayList<>();
        for (AtmaOrder.Item it : order.items()) if (("bgm_" + song).equals(it.var)) out.add(it);
        out.sort((a, b) -> a.file.compareToIgnoreCase(b.file));
        return out;
    }

    private String current(String song) {
        for (AtmaOrder.Item it : arrangements(song)) if (selection.contains(it.file)) return it.file;
        return null;
    }

    private void refreshMusic() {
        for (Map.Entry<String, TextView> e : songRows.entrySet()) {
            String cur = current(e.getKey());
            e.getValue().setText(e.getKey() + "  " + presets.title(e.getKey()) + "\n      "
                    + (cur == null ? "The game's own track" : presets.arrangement(cur)));
            e.getValue().setTextColor(cur == null ? MainActivity.DIM : MainActivity.TEXT);
        }
    }

    private void pickSong(String song) {
        List<AtmaOrder.Item> options = arrangements(song);
        String cur = current(song);
        String[] labels = new String[options.size() + 1];
        labels[0] = "The game's own track";
        int checked = 0;
        for (int i = 0; i < options.size(); i++) {
            AtmaOrder.Item it = options.get(i);
            labels[i + 1] = presets.arrangement(it.file)
                    + (ModsPrep.local(this, it.file) == null ? "  · not on this device" : "");
            if (it.file.equals(cur)) checked = i + 1;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(song + "  " + presets.title(song))
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    if (which > 0 && ModsPrep.local(this, options.get(which - 1).file) == null) {
                        android.widget.Toast.makeText(this, "Put " + options.get(which - 1).file + " in "
                                + ModsPrep.modsDir(this).getAbsolutePath() + " first (downloads: M5).",
                                android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                    for (AtmaOrder.Item it : options) selection.remove(it.file);
                    if (which > 0) selection.add(options.get(which - 1).file);
                    save();
                    refreshBoxes();
                    refreshMusic();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
