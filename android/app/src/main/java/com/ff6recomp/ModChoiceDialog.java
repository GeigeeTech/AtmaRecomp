package com.ff6recomp;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckedTextView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.Predicate;

/** Highlight a choice and preview it before applying it (Downloaded Mods: or deleting it). */
final class ModChoiceDialog {
    /** Downloaded Mods: asks, then deletes a choice's files; done runs once that is over. */
    interface Deleter {
        void delete(String value, String name, List<String> values, List<String> names, Runnable done);
    }

    private final ModsActivity activity;
    private final AtmaPreviews previews;
    private final ExecutorService io;
    private final String option;
    private final boolean music;
    /** The choices; after a delete, only what is still on the device. */
    private final List<String> values, names, labels;
    private final Predicate<String> apply;
    private final Deleter deleter;
    /** The original game's choice, and the one the selection uses now (-1: none). */
    private int original, inUse;
    private int highlighted, frame;
    private String confirmedArchive;
    private AlertDialog dialog;
    private ListView choices;
    private ArrayAdapter<String> adapter;
    private LinearLayout panels;
    private PreviewColumn before, after;
    private TextView page, track, playback;
    private Button previous, next, listen, use, delete;
    private Future<?> render;
    private int imageRequest;

    ModChoiceDialog(ModsActivity activity, AtmaPreviews previews, ExecutorService io, String option,
                    List<String> values, List<String> names, String[] labels, int original, int selected,
                    Predicate<String> apply, Deleter deleter) {
        this.activity = activity;
        this.previews = previews;
        this.io = io;
        this.option = option;
        music = option.startsWith("bgm_");
        this.values = new ArrayList<>(values);
        this.names = new ArrayList<>(names);
        this.labels = new ArrayList<>(Arrays.asList(labels));
        this.original = original;
        inUse = selected;
        highlighted = selected;
        this.apply = apply;
        this.deleter = deleter;
    }

    void show(String title) {
        LinearLayout body = new LinearLayout(activity);
        body.setPadding(dp(16), dp(4), dp(16), dp(4));
        // the dialog's theme, so the radio buttons are gold like the rest of the launcher's dialogs
        Context themed = new android.view.ContextThemeWrapper(activity, R.style.Ff6Dialog);
        choices = new ListView(themed);
        choices.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        adapter = new ArrayAdapter<String>(themed, android.R.layout.simple_list_item_single_choice, labels) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                CheckedTextView row = (CheckedTextView) super.getView(position, recycled, parent);
                row.setLayoutParams(new AbsListView.LayoutParams(-1, -2));
                row.setPadding(dp(12), dp(8), dp(30), dp(8));
                row.setMinimumHeight(dp(48));
                row.setTextSize(14);
                if (position == inUse) {
                    // what the game uses now, so moving the highlight never hides it
                    android.text.SpannableStringBuilder s = new android.text.SpannableStringBuilder(labels.get(position));
                    int start = s.length();
                    s.append("  ·  ").append(Lang.t("In use"));
                    s.setSpan(new android.text.style.ForegroundColorSpan(Ff6Menu.GOLD), start, s.length(), 0);
                    s.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), start, s.length(), 0);
                    row.setText(s);
                }
                return row;
            }
        };
        choices.setAdapter(adapter);
        choices.setContentDescription(Lang.t("Mod variants"));
        choices.setOnItemClickListener((p, view, index, id) -> highlight(index));
        choices.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> list, View row, int index, long id) {
                highlight(index);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> list) {}
        });
        body.addView(choices, new LinearLayout.LayoutParams(0, -1, music ? 0.60f : 0.26f));
        body.addView(music ? musicPanel() : picturePanel(),
                new LinearLayout.LayoutParams(0, -1, music ? 0.40f : 0.74f));

        // The dialog's content panel only wraps its content, so without a height of its own the
        // comparison shrinks to the pictures' pixel size (a 48x49 sprite stayed 48x49). Asking for
        // the whole window makes the panel give it everything between the title and the buttons.
        int width = activity.getResources().getDisplayMetrics().widthPixels;
        int height = activity.getResources().getDisplayMetrics().heightPixels;
        body.setMinimumHeight((int) (height * 0.90f));
        AlertDialog.Builder builder = Ff6Menu.dialog(activity).setTitle(title).setView(body)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(Lang.t("Use selection"), (d, which) -> {
                    if (apply.test(values.get(highlighted)) && music && highlighted != original) {
                        confirmedArchive = values.get(highlighted);
                    }
                });
        // left of the bar, away from Use selection; it asks before deleting anything
        if (deleter != null) builder.setNeutralButton(Lang.t("Delete"), null);
        dialog = builder.create();
        dialog.setOnDismissListener(d -> {
            if (music) activity.closeMusicPreview(confirmedArchive);
            imageRequest++;
            if (render != null) render.cancel(false);
        });
        dialog.show();
        dialog.getWindow().setBackgroundDrawable(Ff6Menu.window(activity, false, true));
        dialog.getWindow().setLayout(width - dp(30), (int) (height * 0.90f));
        // Use selection is the confirm: filled gold, so it never reads like Cancel
        use = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Ff6Menu.style(use, Ff6Menu.CONFIRM);
        Ff6Menu.style(dialog.getButton(AlertDialog.BUTTON_NEGATIVE), Ff6Menu.PLAIN);
        if (deleter != null) {
            delete = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            Ff6Menu.style(delete, Ff6Menu.DANGER);
            delete.setOnClickListener(v -> delete());      // its own listener: the dialog stays open
        }
        choices.setItemChecked(highlighted, true);
        choices.setSelection(highlighted);
        refresh();
    }

    /** Asks to delete the highlighted choice. Once it is gone, the list keeps only what is still
     *  on the device, highlights what is in use, and closes when nothing is left to delete. */
    private void delete() {
        String value = values.get(highlighted);
        if (!activity.deletable(option, value)) return;
        deleter.delete(value, names.get(highlighted), values, names, () -> {
            if (!dialog.isShowing()) return;
            String originalValue = values.get(original);
            for (int i = values.size() - 1; i >= 0; i--) {
                if (activity.onDevice(option, values.get(i))) continue;
                values.remove(i);
                names.remove(i);
                labels.remove(i);
            }
            boolean any = false;
            for (String v : values) any |= activity.deletable(option, v);
            if (!any) {
                dialog.dismiss();
                return;
            }
            original = Math.max(0, values.indexOf(originalValue));
            inUse = activity.chosen(option, values);
            highlighted = Math.max(0, inUse);
            frame = 0;
            adapter.notifyDataSetChanged();
            choices.clearChoices();
            choices.setItemChecked(highlighted, true);
            choices.setSelection(highlighted);
            refresh();
        });
    }

    /** What the buttons do for the highlighted choice: Delete only when it has files here. */
    private void buttons() {
        String name = names.get(highlighted);
        if (use != null) use.setContentDescription(Lang.f("Use %s", name));
        if (delete != null) {
            delete.setEnabled(activity.deletable(option, values.get(highlighted)));
            delete.setContentDescription(Lang.f("Delete %s", name));
        }
    }

    private View musicPanel() {
        LinearLayout panel = vertical();
        panel.setGravity(Gravity.CENTER);
        panel.setPadding(dp(12), 0, dp(4), 0);
        track = Ff6Menu.text(activity, "", 19, Ff6Menu.TEXT, true);
        track.setGravity(Gravity.CENTER);
        panel.addView(track, new LinearLayout.LayoutParams(-1, -2));
        playback = text("", 14, Ff6Menu.LABEL);
        playback.setGravity(Gravity.CENTER);
        playback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        listen = Ff6Menu.button(activity, Lang.t("Preview"), v ->
                activity.previewMusic(option.substring(4), values.get(highlighted), (active, message) -> {
                    listen.setText(active ? Lang.t("Stop preview") : Lang.t("Preview"));
                    playback.setText(message);
                }));
        LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-2, -2);
        space.topMargin = dp(10);
        panel.addView(listen, space);
        panel.addView(playback, new LinearLayout.LayoutParams(-1, -2));
        return panel;
    }

    private View picturePanel() {
        before = new PreviewColumn(activity);
        after = new PreviewColumn(activity);
        page = text(" ", 13, MainActivity.DIM);
        page.setGravity(Gravity.CENTER);
        previous = button(Lang.t("Previous"), () -> { frame--; refresh(); });
        next = button(Lang.t("Next"), () -> { frame++; refresh(); });
        LinearLayout comparison = vertical();
        comparison.setPadding(dp(12), 0, 0, 0);
        panels = new LinearLayout(activity);
        panels.addView(before.root, new LinearLayout.LayoutParams(0, -1, 1));
        panels.addView(after.root, new LinearLayout.LayoutParams(0, -1, 1));
        comparison.addView(panels, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView hint = text(Lang.t("Tap a picture to see it full screen"), 12, MainActivity.DIM);
        hint.setGravity(Gravity.CENTER);
        comparison.addView(hint);
        LinearLayout nav = new LinearLayout(activity);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.addView(previous);
        nav.addView(page, new LinearLayout.LayoutParams(0, -2, 1));
        nav.addView(next);
        comparison.addView(nav);
        return comparison;
    }

    private void highlight(int index) {
        if (highlighted == index) return;
        highlighted = index;
        choices.setItemChecked(index, true);
        frame = 0;
        refresh();
    }

    private void refresh() {
        buttons();
        if (music) {
            activity.stopMusicPreview();
            track.setText(names.get(highlighted));
            playback.setText("");
            return;
        }
        List<String> originals = previews.pictures(option, values.get(original));
        List<String> mods = previews.pictures(option, values.get(highlighted));
        boolean ready = previews.ready();
        String originalName = names.get(original);
        String modName = names.get(highlighted);
        before.title(Lang.t("Original (Steam)"), originalName);
        after.title(Lang.t("Highlighted"), modName);
        int total = ready ? Math.max(originals.size(), mods.size()) : 0;
        frame = Math.max(0, Math.min(frame, total - 1));
        previous.setVisibility(total > 1 ? View.VISIBLE : View.GONE);
        next.setVisibility(total > 1 ? View.VISIBLE : View.GONE);
        previous.setEnabled(frame > 0);
        next.setEnabled(frame + 1 < total);
        page.setText(total > 1 ? (frame + 1) + " / " + total : "");

        int request = ++imageRequest;
        if (render != null) render.cancel(false);
        String originalPicture = frame < originals.size() ? originals.get(frame) : null;
        String modPicture = frame < mods.size() ? mods.get(frame) : null;
        if (!ready || originalPicture == null && modPicture == null) {
            before.picture(null, summary(option, values.get(original), true));
            after.picture(null, summary(option, values.get(highlighted), highlighted == original));
            return;
        }
        before.picture(null, originalPicture == null ? Lang.t("No matching image") : "");
        after.picture(null, modPicture == null ? Lang.t("No matching image") : "");
        render = io.submit(() -> {
            Bitmap left = decode(originalPicture);
            Bitmap right = originalPicture != null && originalPicture.equals(modPicture) ? left : decode(modPicture);
            activity.runOnUiThread(() -> {
                if (request != imageRequest || !dialog.isShowing()) return;
                arrange(left, right);
                before.picture(left, originalPicture == null ? Lang.t("No matching image") : Lang.t("Image unavailable"));
                after.picture(right, modPicture == null ? Lang.t("No matching image") : Lang.t("Image unavailable"));
            });
        });
    }

    /** Side by side, or one above the other when that shows them bigger (fonts, text boxes, battle
     *  portrait rows). Side by side, each column has a two-line label; stacked, one line each. */
    private void arrange(Bitmap left, Bitmap right) {
        int w = panels.getWidth(), h = panels.getHeight() - 2 * before.label.getLineHeight();
        int edge = dp(18), tall = dp(14);
        boolean stacked = w > 0 && h > 0
                ? PreviewPicture.stack(left, right, w / 2 - edge, h - tall, w - edge, h / 2 - tall)
                : PreviewPicture.aspect(left, right) > 1.9f;
        if (stacked == (panels.getOrientation() == LinearLayout.VERTICAL)) return;
        panels.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        for (PreviewColumn c : new PreviewColumn[] {before, after}) {
            c.root.setLayoutParams(stacked ? new LinearLayout.LayoutParams(-1, 0, 1) : new LinearLayout.LayoutParams(0, -1, 1));
            c.stacked = stacked;
            c.label.setLines(stacked ? 1 : 2);
            c.title(c.head, c.name);
        }
    }

    private Bitmap decode(String picture) {
        if (picture == null) return null;
        try {
            return previews.bitmap(picture);
        } catch (IOException e) {
            return null;
        }
    }

    private static String summary(String key, String value, boolean original) {
        if (original) return Lang.t("Standard game assets and behavior.");
        String effect = effect(key, value);
        return effect == null ? Lang.t("Replaces assets for this option.") : effect;
    }

    /** What a choice does, in a sentence, for the options whose names do not say it (null: none). */
    static String effect(String key, String value) {
        switch (key) {
            case "autorunsprintshoes": return Lang.t("Makes running available without equipping Sprint Shoes.");
            case "dissidiaweapons": return Lang.t("Replaces weapon effects with Dissidia-style visuals.");
            case "difficulty": return value.equals("NIGHTMARE")
                    ? Lang.t("Applies the Nightmare Edition balance overhaul.") : Lang.t("Applies Atma Weapon's alternate difficulty balance.");
            case "enemyoffset": return Lang.t("Applies Atma Weapon's Enemy Offset Fix to the battle data.");
            case "fps60chocoboairship": return Lang.t("Raises chocobo and airship animation to 60 FPS.");
            case "operafix": return Lang.t("Resynchronizes the opera sequence with its music.");
            case "celesresto": return Lang.t("Restores the original Celes scene.");
            case "defilter": return value.equalsIgnoreCase("SANEUI")
                    ? Lang.t("Removes texture smoothing from the field and battle sprites while retaining interface filtering.")
                    : Lang.t("Removes texture smoothing from sprites and interface textures.");
            default: return null;
        }
    }

    private final class PreviewColumn {
        final LinearLayout root;
        final TextView label, message;
        final PreviewPicture image;
        String head = "", name = "";
        boolean stacked;

        /** "Original (Steam)" and the choice's name: two lines side by side, one line stacked. */
        void title(String head, String name) {
            this.head = head;
            this.name = name;
            label.setText(stacked ? head + "  ·  " + name : head + "\n" + name);
        }

        PreviewColumn(Context context) {
            root = vertical();
            root.setPadding(dp(5), dp(2), dp(5), dp(4));
            label = text("", 14, MainActivity.TEXT);
            label.setTypeface(Typeface.DEFAULT_BOLD);
            label.setLines(2);
            label.setEllipsize(TextUtils.TruncateAt.END);
            root.addView(label);
            image = new PreviewPicture(context);
            image.setBackgroundColor(Color.rgb(12, 16, 40));
            image.setPadding(dp(4), dp(4), dp(4), dp(4));
            image.setOnClickListener(v -> Ff6Menu.fullscreen(activity, image.bitmap(), label.getText().toString().replace('\n', ' ')));
            root.addView(image, new LinearLayout.LayoutParams(-1, 0, 1));
            message = text("", 14, MainActivity.DIM);
            message.setGravity(Gravity.CENTER);
            message.setPadding(dp(10), dp(8), dp(10), dp(8));
            root.addView(message, new LinearLayout.LayoutParams(-1, 0, 1));
        }

        void picture(Bitmap bitmap, String fallback) {
            image.set(bitmap);
            image.setVisibility(bitmap == null ? View.GONE : View.VISIBLE);
            image.setContentDescription(label.getText());
            message.setText(fallback);
            message.setVisibility(bitmap == null ? View.VISIBLE : View.GONE);
        }
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView text(String value, int size, int color) {
        TextView t = new TextView(activity);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private Button button(String title, Runnable click) {
        Button b = new Button(activity);
        b.setAllCaps(false);
        b.setText(title);
        b.setOnClickListener(view -> click.run());
        return b;
    }

    private int dp(int n) {
        return Math.round(n * activity.getResources().getDisplayMetrics().density);
    }
}
