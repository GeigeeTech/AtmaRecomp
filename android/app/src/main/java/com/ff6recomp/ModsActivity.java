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
    private Set<String> selection;
    private AtmaOrder order;
    private boolean updating;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        selection = ModsPrep.loadSelection(this);
        order = AtmaOrder.get(this);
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
        ModsPrep.saveSelection(this, selection);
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
