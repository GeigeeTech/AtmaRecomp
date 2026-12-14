package com.ff6recomp;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.util.AtomicFile;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;

/** Shared by the launcher and the paused game. Separate processes cannot share a cached
 * SharedPreferences instance. Publish one atomic snapshot and send the same data to JNI. */
final class Cheats {
    private static final String[] ACTORS = {"Terra", "Locke", "Cyan", "Shadow", "Edgar", "Sabin", "Celes",
            "Strago", "Relm", "Setzer", "Mog", "Gau", "Gogo", "Umaro"};
    private static final String[] STATS = {Lang.mark("Vigor"), Lang.mark("Speed"), Lang.mark("Stamina"),
            Lang.mark("Magic"), Lang.mark("Max HP"), Lang.mark("Max MP")};
    private static final int[] LIMIT = {128, 128, 128, 128, 9999, 999};
    // ff6_cheats.h, factors in half units, -1 selects the enemy's own loot table.
    private static final int ON = 0, GIL = 1, EXP = 2, GUARANTEE = 3, ITEM = 4, COUNT = 5, BASE = 6;
    private static final int[] MONEY = {1, 2, 4, 10, 20, 200}, XP = {1, 2, 4, 6, 8};

    private static AtomicFile file(Context c) {
        return new AtomicFile(new File(c.getFilesDir(), "cheats.json"));
    }

    static void reset(Context c) {
        file(c).delete();
    }

    static int[] load(Context c) {
        int[] v = new int[BASE + ACTORS.length * STATS.length];
        v[GIL] = v[EXP] = 2;
        v[ITEM] = -1;
        v[COUNT] = 1;
        AtomicFile f = file(c);
        if (!f.getBaseFile().exists()) return v;
        try {
            JSONArray a = new JSONArray(new String(f.readFully(), StandardCharsets.UTF_8));
            if (a.length() != v.length) return v;
            for (int i = 0; i < v.length; i++) v[i] = a.optInt(i, v[i]);
            if (Arrays.binarySearch(MONEY, v[GIL]) < 0) v[GIL] = 2;
            if (Arrays.binarySearch(XP, v[EXP]) < 0) v[EXP] = 2;
            if (v[ITEM] < 0 || v[ITEM] == 255 || v[ITEM] > 270) v[ITEM] = -1;
            if (v[COUNT] < 1 || v[COUNT] > 99) v[COUNT] = 1;
            for (int i = BASE; i < v.length; i++)
                if (v[i] < 0 || v[i] > LIMIT[(i - BASE) % LIMIT.length]) v[i] = 0;
        } catch (IOException | org.json.JSONException ignored) {
            v[ON] = 0;
        }
        return v;
    }

    private static String toggle(int n) {
        return Lang.t(n == 1 ? "On" : "Off");
    }

    static boolean enabled(int[] config) {
        return config[ON] == 1;
    }

    private final Context context;
    private final String game;
    private final int language;
    private final JSONArray party;
    private final Consumer<int[]> apply;
    private final int[] v;
    private final TextView[] values = new TextView[BASE];
    private final LinearLayout list;
    private CompanionData data;
    private AlertDialog parent, child;
    private View anchor;

    Cheats(Context context, String game, int language, JSONArray party, Consumer<int[]> apply) {
        this.context = context;
        this.game = game;
        this.language = language;
        this.party = party;
        this.apply = apply;
        v = load(context);
        list = column();
    }

    private void save() {
        AtomicFile f = file(context);
        FileOutputStream out = null;
        try {
            JSONArray a = new JSONArray();
            for (int n : v) a.put(n);
            out = f.startWrite();
            out.write(a.toString().getBytes(StandardCharsets.UTF_8));
            f.finishWrite(out);
            apply.accept(v.clone());
        } catch (IOException e) {
            if (out != null) f.failWrite(out);
            System.arraycopy(load(context), 0, v, 0, v.length);
            Toast.makeText(context, Lang.t("Could not save cheats."), Toast.LENGTH_LONG).show();
        }
        refresh();
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(12 * Ff6Menu.density(context));
        layout.setPadding(pad, pad, pad, pad);
        return layout;
    }

    private ScrollView scroll(LinearLayout content) {
        ScrollView scroll = new ScrollView(context);
        scroll.addView(content);
        return scroll;
    }

    private void row(int key, String label, Runnable action) {
        Ff6Menu.Row row = new Ff6Menu.Row(context, label, 16, Ff6Menu.TEXT);
        TextView value = Ff6Menu.text(context, "", 15, Ff6Menu.GOLD, true);
        value.setMaxWidth(Math.round(176 * Ff6Menu.density(context)));
        value.setGravity(Gravity.END);
        row.addView(value);
        if (key >= 0) values[key] = value;
        else value.setText("›");
        row.setOnClickListener(view -> action.run());
        list.addView(row);
    }

    void show(Function<AlertDialog.Builder, AlertDialog> open) {
        show(open, null);
    }

    void showOnCompanion(View source, CompanionData names, Runnable closed) {
        anchor = source;
        if (names.language == language) data = names;
        list.setPadding(list.getPaddingLeft(), 0, list.getPaddingRight(), 0);
        show(this::dialog, closed);
    }

    /** A controller can deliver Back to the game even with a picker on the other display. */
    void back() {
        if (child != null && child.isShowing()) child.cancel();
        else dismiss();
    }

    void dismiss() {
        if (parent != null) parent.dismiss();
    }

    private AlertDialog dialog(AlertDialog.Builder builder) {
        return Ff6Menu.show(builder, false, anchor);
    }

    private void show(Function<AlertDialog.Builder, AlertDialog> open, Runnable closed) {
        row(ON, Lang.t("Cheats"), () -> change(ON, v[ON] == 1 ? 0 : 1));
        row(-1, Lang.t("Character editor"), this::characters);
        String money = Lang.t("Gil multiplier"), xp = Lang.t("EXP multiplier");
        row(GIL, money, () -> multiplier(GIL, money, MONEY));
        row(EXP, xp, () -> multiplier(EXP, xp, XP));
        row(GUARANTEE, Lang.t("Drop rate 100%"), () -> change(GUARANTEE, v[GUARANTEE] == 1 ? 0 : 1));
        row(ITEM, Lang.t("Drop item"), this::items);
        row(COUNT, Lang.t("Count per enemy"), this::count);
        list.addView(Ff6Menu.text(context, Lang.t("A custom item replaces normal drops, even for enemies with no item."), 13,
                Ff6Menu.LABEL, false));
        refresh();
        parent = open.apply(Ff6Menu.dialog(context).setTitle(Lang.t("Cheats")).setView(scroll(list))
                .setNegativeButton(Lang.t("Done"), null));
        if (parent != null) parent.setOnDismissListener(dialog -> {
            if (child != null) child.dismiss();
            if (closed != null) closed.run();
        });
    }

    private void change(int key, int value) {
        v[key] = value;
        save();
    }

    private void refresh() {
        values[ON].setText(toggle(v[ON]));
        values[GIL].setText(factor(v[GIL]));
        values[EXP].setText(factor(v[EXP]));
        values[GUARANTEE].setText(toggle(v[GUARANTEE]));
        values[ITEM].setText(item(v[ITEM]));
        values[COUNT].setText(String.valueOf(v[COUNT]));
        for (int i = 1; i < list.getChildCount() - 1; i++) {
            View row = list.getChildAt(i);
            boolean enabled = v[ON] == 1 && !(row == values[GUARANTEE].getParent() && v[ITEM] >= 0)
                    && !(row == values[COUNT].getParent() && v[ITEM] < 0);
            row.setEnabled(enabled);
            row.setAlpha(enabled ? 1f : 0.45f);
        }
    }

    private void pick(String title, String[] labels, int selected, IntConsumer choose) {
        pick(title, labels, selected, choose, false);
    }

    private void pick(String title, String[] labels, int selected, IntConsumer choose, boolean reset) {
        AlertDialog.Builder builder = Ff6Menu.dialog(context).setTitle(title)
                .setSingleChoiceItems(labels, selected, (dialog, i) -> {
                    dialog.dismiss();
                    choose.accept(i);
                }).setNegativeButton(Lang.t("Cancel"), null);
        if (reset) builder.setNeutralButton(Lang.t("Default"), (dialog, which) -> choose.accept(0));
        child = dialog(builder);
        if (selected > 0) child.getListView().setSelection(selected);
    }

    private static String factor(int n) {
        return n == 1 ? "0.5×" : (n / 2) + ".0×";
    }

    private void multiplier(int key, String title, int[] choices) {
        String[] labels = new String[choices.length];
        for (int i = 0; i < labels.length; i++) labels[i] = factor(choices[i]);
        pick(title, labels, Arrays.binarySearch(choices, v[key]), i -> change(key, choices[i]));
    }

    private String item(int id) {
        if (id < 0) return Lang.t("Default");
        if (data == null) data = CompanionData.loadItems(game, language);
        return "#" + id + "  " + data.item(id);
    }

    private void items() {
        // Entry zero resets the override. Skip the game's empty-slot marker (ID 255).
        String[] labels = new String[271];
        for (int i = 0; i < labels.length; i++) labels[i] = item(i < 256 ? i - 1 : i);
        pick(Lang.t("Drop item"), labels, v[ITEM] < 255 ? v[ITEM] + 1 : v[ITEM],
                i -> change(ITEM, i < 256 ? i - 1 : i), true);
    }

    private EditText number(LinearLayout layout, String label, int current, int hint, int max) {
        LinearLayout line = new LinearLayout(context);
        line.addView(Ff6Menu.text(context, label, 16, Ff6Menu.TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
        EditText input = new EditText(new android.view.ContextThemeWrapper(context, R.style.Ff6Dialog));
        input.setTextColor(Ff6Menu.TEXT);
        input.setHintTextColor(Ff6Menu.LABEL);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine();
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setSelectAllOnFocus(true);
        input.setContentDescription(label);
        input.setHint(hint > 0 ? String.valueOf(hint) : "1–" + max);
        if (current > 0) input.setText(String.valueOf(current));
        input.setEms(6);
        line.addView(input);
        layout.addView(line);
        return input;
    }

    private int read(EditText input, int max, boolean optional) {
        String s = input.getText().toString().trim();
        if (optional && s.isEmpty()) return 0;
        try {
            int n = Integer.parseInt(s);
            if (n > 0 && n <= max) return n;
        } catch (NumberFormatException ignored) {
            // Keep the editor open and mark the invalid field.
        }
        input.setError("1–" + max);
        input.requestFocus();
        return -1;
    }

    private void count() {
        LinearLayout layout = column();
        EditText field = number(layout, Lang.t("Count per enemy"), v[COUNT], 0, 99);
        AlertDialog d = dialog(Ff6Menu.dialog(context).setTitle(item(v[ITEM])).setView(layout)
                .setPositiveButton(Lang.t("OK"), null).setNegativeButton(Lang.t("Cancel"), null));
        child = d;
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int n = read(field, 99, false);
            if (n < 1) return;
            change(COUNT, n);
            d.dismiss();
        });
    }

    private void characters() {
        JSONObject[] live = new JSONObject[ACTORS.length];
        for (int i = 0; party != null && i < party.length(); i++) {
            JSONObject member = party.optJSONObject(i);
            if (member == null) continue;
            int id = member.optInt("actor", -1);
            if (id >= 0 && id < live.length && member.optInt("i", -1) == id) live[id] = member;
        }
        String[] labels = ACTORS.clone();
        for (int id = 0; id < labels.length; id++) {
            if (live[id] != null) {
                String name = live[id].optString("name");
                if (!name.isEmpty()) labels[id] = name;
                labels[id] += "   •";
            }
            for (int s = 0; s < STATS.length; s++)
                if (v[BASE + id * STATS.length + s] > 0) { labels[id] += "   ✦"; break; }
        }
        pick(Lang.t("Character editor"), labels, -1, i -> edit(i, live[i]));
    }

    private void edit(int actor, JSONObject member) {
        LinearLayout layout = column();
        layout.addView(Ff6Menu.text(context, Lang.t("Applies to this party member in all saves outside battle. Blank fields stay unchanged. Turning cheats off will not undo saved edits."), 14,
                Ff6Menu.LABEL, false));
        EditText[] fields = new EditText[STATS.length];
        int start = BASE + actor * fields.length;
        JSONArray stats = member == null ? null : member.optJSONArray("stats");
        for (int s = 0; s < fields.length; s++) {
            int hint = stats == null ? 0 : s < 4 ? stats.optInt(s) : member.optInt(s == 4 ? "mhp" : "mmp");
            fields[s] = number(layout, Lang.t(STATS[s]), v[start + s], hint, LIMIT[s]);
        }
        AlertDialog d = dialog(Ff6Menu.dialog(context).setTitle(ACTORS[actor]).setView(scroll(layout))
                .setPositiveButton(Lang.t("Save"), null).setNegativeButton(Lang.t("Cancel"), null)
                .setNeutralButton(Lang.t("Default"), (dialog, which) -> {
                    Arrays.fill(v, start, start + fields.length, 0);
                    save();
                }));
        child = d;
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int[] edits = new int[fields.length];
            for (int s = 0; s < edits.length; s++) {
                edits[s] = read(fields[s], LIMIT[s], true);
                if (edits[s] < 0) return;
            }
            System.arraycopy(edits, 0, v, start, edits.length);
            save();
            d.dismiss();
        });
    }
}
