package com.ff6recomp;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Downloaded Mods > Delete mods: every mod file on this device, grouped as the Mods pages group
 * them. Each row says what the file is for (the option and its choice, with a picture of it), its
 * size and whether the game uses it now; the file name is there too, small. Tap rows to mark them
 * and Delete asks once for all of them. The list stays open after a delete.
 */
final class DeleteModsDialog {
    private static final int FILE = 0xFFA9B2D6, ROW_MARKED = 0x38FF6A5C, THUMB = 0xFF0C1028;

    /** One mod file on the device and what it is for. */
    private static final class Entry {
        String file, section, title, name, picture;
        boolean music, used, marked;
        long size;
        int rank;
        LinearLayout row;
        CheckBox box;
        PreviewPicture image;
        TextView glyph, badge;
    }

    private static final class Section {
        final String name;
        final List<Entry> entries = new ArrayList<>();
        View header;
        TextView stats;
        Button all;

        Section(String name) {
            this.name = name;
        }
    }

    private final ModsActivity activity;
    private final AtmaOrder order;
    private final AtmaPresets presets;
    private final AtmaPreviews previews;
    private final ExecutorService pictures = Executors.newSingleThreadExecutor();
    private final Map<String, Section> sections = new LinkedHashMap<>();
    private AlertDialog dialog;
    private LinearLayout list;
    private TextView summary, hint, empty;
    private Button delete, unmark;
    private boolean deleting;

    DeleteModsDialog(ModsActivity activity, AtmaOrder order, AtmaPresets presets, AtmaPreviews previews) {
        this.activity = activity;
        this.order = order;
        this.presets = presets;
        this.previews = previews;
    }

    void show() {
        collect();
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(22), 0, dp(22), dp(2));
        LinearLayout top = new LinearLayout(activity);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(24), dp(16), dp(24), dp(2));
        top.addView(Ff6Menu.title(activity, Lang.t("Delete mods"), 24));
        summary = Ff6Menu.text(activity, "", 17, Ff6Menu.TEXT, true);
        summary.setGravity(Gravity.END);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, -2, 1);
        sl.leftMargin = dp(24);
        top.addView(summary, sl);
        hint = Ff6Menu.text(activity, Lang.t("Tap the mods you want to delete, then press Delete. Tap a picture to see it full screen."),
                14, Ff6Menu.LABEL, false);
        hint.setPadding(dp(2), 0, 0, dp(6));
        body.addView(hint);
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, 0, dp(6), dp(8));
        empty = Ff6Menu.text(activity, Lang.t("No mods are downloaded."), 16, Ff6Menu.TEXT, false);
        empty.setPadding(dp(8), dp(12), 0, dp(12));
        list.addView(empty);
        boolean first = true;
        for (Section s : sections.values()) {
            s.header = header(s, first);
            first = false;
            list.addView(s.header);
            for (Entry e : s.entries) list.addView(row(e));
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.addView(list);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        int width = activity.getResources().getDisplayMetrics().widthPixels;
        int height = activity.getResources().getDisplayMetrics().heightPixels;
        body.setMinimumHeight((int) (height * 0.90f));
        dialog = Ff6Menu.dialog(activity).setCustomTitle(top).setView(body)
                .setNegativeButton(Lang.t("Close"), null)
                .setPositiveButton(Lang.t("Delete"), null)
                .setNeutralButton(Lang.t("Unmark all"), null)
                .create();
        dialog.setOnDismissListener(d -> pictures.shutdownNow());
        dialog.show();
        dialog.getWindow().setBackgroundDrawable(Ff6Menu.window(activity, false, true));
        dialog.getWindow().setLayout(width - dp(30), (int) (height * 0.90f));
        Ff6Menu.style(dialog.getButton(AlertDialog.BUTTON_NEGATIVE), Ff6Menu.PLAIN);
        delete = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Ff6Menu.style(delete, Ff6Menu.DANGER);
        delete.setOnClickListener(v -> confirm());          // their own listeners: the list stays open
        unmark = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        Ff6Menu.style(unmark, Ff6Menu.PLAIN);
        unmark.setOnClickListener(v -> {
            for (Entry e : entries()) mark(e, false);
            update();
        });
        update();
        List<Entry> all = entries();
        if (!all.isEmpty()) all.get(0).row.requestFocus();  // a controller starts on the first mod
        loadPictures();
    }

    /** The files on the device, described and sorted: sections in the Mods pages' order, then
     *  options (songs) in the game's order. */
    private void collect() {
        List<String> sectionOrder = activity.sectionOrder();
        List<String> options = new ArrayList<>(order.options.keySet());
        List<String> songs = new ArrayList<>(presets.songs.keySet());
        List<Entry> all = new ArrayList<>();
        for (String file : ModsPrep.available(activity)) {
            Entry e = new Entry();
            e.file = file;
            File local = ModsPrep.local(activity, file);
            e.size = local == null ? 0 : local.length();
            e.used = activity.selected(file);
            AtmaOrder.Item item = order.item(file);
            AtmaOrder.Option option = item == null ? null : order.options.get(item.var);
            if (item != null && item.var.startsWith("bgm_")) {
                String song = item.var.substring(4);
                e.music = true;
                e.section = ModsActivity.MUSIC;
                e.title = presets.title(song);
                e.name = presets.arrangement(file);
                e.rank = songs.indexOf(song);
            } else if (option != null) {
                e.section = option.section;
                e.title = Lang.catalog(option.title);
                e.rank = options.indexOf(option.key);
                describe(e, option, item);
            } else {
                e.section = ModsActivity.OTHER;
                e.title = file;
                e.name = Lang.t(item == null ? "Added from a mod file" : "Atma Weapon extra, not an option here");
                e.rank = Integer.MAX_VALUE;
            }
            all.add(e);
        }
        all.sort(Comparator.<Entry>comparingInt(e -> {
                    int at = sectionOrder.indexOf(e.section);
                    return at < 0 ? Integer.MAX_VALUE : at;
                })
                .thenComparingInt(e -> e.rank)
                .thenComparing(e -> e.title, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(e -> e.name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(e -> e.file, String.CASE_INSENSITIVE_ORDER));
        for (Entry e : all) sections.computeIfAbsent(e.section, Section::new).entries.add(e);
    }

    /** The choice(s) a file belongs to, by name. A file several choices share (a base archive,
     *  a patch tool) says which; an On/Off option says what it does instead of "On". */
    private void describe(Entry e, AtmaOrder.Option option, AtmaOrder.Item item) {
        List<String> names = new ArrayList<>();
        String first = null;
        for (String value : item.values) {
            for (Map.Entry<String, String> c : option.choices.entrySet()) {
                if (!c.getKey().equalsIgnoreCase(value)) continue;
                if (first == null) first = c.getKey();
                names.add(c.getValue());
            }
        }
        String effect = first == null ? null : ModChoiceDialog.effect(option.key, first);
        if (names.size() > 1) {
            List<String> shown = new ArrayList<>();
            for (String name : names) shown.add(ModsActivity.choiceName(name));
            e.name = Lang.f("Needed by %s", String.join(", ", shown));
        }
        else if (names.isEmpty()) e.name = Lang.t("Part of this option");
        else if (effect != null && (names.get(0).equalsIgnoreCase("On") || names.get(0).equalsIgnoreCase("Yes"))) e.name = effect;
        else e.name = ModsActivity.choiceName(names.get(0));
        if (first != null) {
            List<String> shots = previews.pictures(option.key, first);
            if (!shots.isEmpty()) e.picture = shots.get(0);
        }
    }

    private View header(Section s, boolean first) {
        LinearLayout h = new LinearLayout(activity);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(6), first ? dp(2) : dp(14), 0, dp(4));
        h.addView(Ff6Menu.title(activity, ModsActivity.label(s.name), 20));
        s.stats = Ff6Menu.text(activity, "", 14, Ff6Menu.LABEL, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.leftMargin = dp(14);
        h.addView(s.stats, lp);
        s.all = Ff6Menu.button(activity, Lang.t("Mark all"), v -> {
            boolean every = true;
            for (Entry e : s.entries) every &= e.marked;
            for (Entry e : s.entries) mark(e, !every);
            update();
        });
        s.all.setTextSize(14);
        s.all.setMinHeight(dp(36));
        s.all.setMinimumHeight(dp(36));
        s.all.setPadding(dp(16), dp(2), dp(16), dp(2));
        h.addView(s.all);
        return h;
    }

    /** [check] [picture] Option / choice / file   size, In use */
    private View row(Entry e) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(3), dp(14), dp(3));
        row.setMinimumHeight(dp(56));
        row.setFocusable(true);
        row.setClickable(true);
        row.setDefaultFocusHighlightEnabled(false);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2);
        gap.topMargin = dp(2);
        row.setLayoutParams(gap);

        CheckBox box = new CheckBox(activity);
        box.setClickable(false);
        box.setFocusable(false);
        box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.setButtonTintList(new ColorStateList(new int[][] {{android.R.attr.state_checked}, {}},
                new int[] {Ff6Menu.RED, Ff6Menu.LABEL}));
        row.addView(box);

        FrameLayout thumb = new FrameLayout(activity);
        GradientDrawable frame = new GradientDrawable();
        frame.setColor(THUMB);
        frame.setCornerRadius(dp(8));
        frame.setStroke(Math.max(1, dp(1)), 0x40FFFFFF);
        thumb.setBackground(frame);
        thumb.setPadding(dp(3), dp(3), dp(3), dp(3));
        String extension = e.file.contains(".") ? e.file.substring(e.file.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT) : "MOD";
        e.glyph = Ff6Menu.text(activity, e.music ? "♪" : extension, e.music ? 30 : 13, e.music ? Ff6Menu.GOLD : Ff6Menu.LABEL, true);
        e.glyph.setGravity(Gravity.CENTER);
        thumb.addView(e.glyph, new FrameLayout.LayoutParams(-1, -1));
        if (e.picture != null) {
            e.glyph.setVisibility(View.INVISIBLE);           // until the picture is there (or fails)
            e.image = new PreviewPicture(activity);
            thumb.addView(e.image, new FrameLayout.LayoutParams(-1, -1));
            thumb.setOnClickListener(v -> enlarge(e));
            thumb.setContentDescription(Lang.f("See %s full screen", e.title + ", " + e.name));
        }
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(dp(80), dp(52));
        tp.leftMargin = dp(2);
        tp.rightMargin = dp(16);
        row.addView(thumb, tp);

        LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView title = Ff6Menu.text(activity, e.title, 16, Ff6Menu.TEXT, true);
        title.setTypeface(Ff6Menu.SERIF);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(title);
        TextView name = Ff6Menu.text(activity, e.name, 14, Ff6Menu.LABEL, false);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(name);
        TextView file = Ff6Menu.text(activity, e.file, 12, FILE, false);
        file.setSingleLine(true);
        file.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        words.addView(file);
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));

        LinearLayout side = new LinearLayout(activity);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        TextView size = Ff6Menu.text(activity, Formatter.formatShortFileSize(activity, e.size), 15, Ff6Menu.TEXT, false);
        size.setGravity(Gravity.END);
        side.addView(size);
        e.badge = Ff6Menu.text(activity, Lang.t("In use"), 12, 0xFF141A3C, true);
        e.badge.setShadowLayer(0, 0, 0, 0);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(Ff6Menu.GOLD);
        pill.setCornerRadius(dp(10));
        e.badge.setBackground(pill);
        e.badge.setPadding(dp(9), dp(2), dp(9), dp(2));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
        bp.topMargin = dp(4);
        side.addView(e.badge, bp);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2);
        sp.leftMargin = dp(14);
        row.addView(side, sp);

        row.setOnClickListener(v -> {
            if (deleting) return;
            mark(e, !e.marked);
            update();
        });
        row.setOnFocusChangeListener((v, focus) -> paint(e));
        e.row = row;
        e.box = box;
        paint(e);
        return row;
    }

    private void mark(Entry e, boolean marked) {
        e.marked = marked;
        paint(e);
    }

    /** Marked: a red row; a controller's focus: a gold edge (on either). */
    private void paint(Entry e) {
        boolean focus = e.row.isFocused() && !e.row.isInTouchMode();
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(e.marked ? ROW_MARKED : focus ? Ff6Menu.HIGHLIGHT : 0);
        if (focus) bg.setStroke(dp(2), Ff6Menu.GOLD);
        else if (e.marked) bg.setStroke(Math.max(1, Math.round(1.5f * Ff6Menu.density(activity))), 0xCCFF6A5C);
        e.row.setBackground(bg);
        e.box.setChecked(e.marked);
        e.badge.setVisibility(e.used ? View.VISIBLE : View.GONE);
        e.row.setContentDescription((e.marked ? Lang.t("Marked to delete:") + " " : "") + e.title + ", " + e.name
                + (e.used ? ", " + Lang.t("in use") : "") + ", " + Formatter.formatShortFileSize(activity, e.size));
    }

    /** The counts, the sections' Mark all, and the buttons, after any change. */
    private void update() {
        int count = 0, marked = 0;
        long total = 0, chosen = 0;
        for (Section s : sections.values()) {
            long bytes = 0;
            boolean every = true;
            for (Entry e : s.entries) {
                bytes += e.size;
                every &= e.marked;
                if (e.marked) {
                    marked++;
                    chosen += e.size;
                }
            }
            count += s.entries.size();
            total += bytes;
            s.stats.setText(mods(s.entries.size()) + " · " + Formatter.formatShortFileSize(activity, bytes));
            s.all.setText(Lang.t(every ? "Unmark all" : "Mark all"));
            s.all.setEnabled(!deleting);
        }
        SpannableStringBuilder line = new SpannableStringBuilder();
        if (deleting) {
            line.append(Lang.t("Deleting…"));
        } else if (marked > 0) {
            line.append(Lang.f("%d to delete", marked) + " · " + Formatter.formatShortFileSize(activity, chosen));
            line.setSpan(new ForegroundColorSpan(Ff6Menu.RED), 0, line.length(), 0);
            int start = line.length();
            line.append("   " + Lang.f("of %s on this device", mods(count)) + " · " + Formatter.formatShortFileSize(activity, total));
            line.setSpan(new ForegroundColorSpan(Ff6Menu.LABEL), start, line.length(), 0);
            line.setSpan(new StyleSpan(android.graphics.Typeface.NORMAL), start, line.length(), 0);
        } else {
            line.append(Lang.f("%s on this device", mods(count)) + " · " + Formatter.formatShortFileSize(activity, total));
        }
        summary.setText(line);
        hint.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
        empty.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
        delete.setText(marked == 0 ? Lang.t("Delete") : Lang.f("Delete %s", mods(marked)));
        delete.setEnabled(marked > 0 && !deleting);
        unmark.setVisibility(marked > 0 ? View.VISIBLE : View.GONE);
        unmark.setEnabled(!deleting);
    }

    /** One question for everything marked: what each is, the space it frees, and which options
     *  go back to the original game because their mod is in use. */
    private void confirm() {
        List<Entry> marked = new ArrayList<>();
        for (Entry e : entries()) if (e.marked) marked.add(e);
        if (marked.isEmpty() || deleting) return;
        boolean one = marked.size() == 1;
        long bytes = 0;
        Set<String> used = new LinkedHashSet<>();
        for (Entry e : marked) {
            bytes += e.size;
            if (e.used) used.add(e.title);
        }
        SpannableStringBuilder m = new SpannableStringBuilder();
        int shown = marked.size() <= 8 ? marked.size() : 6;
        for (int i = 0; i < shown; i++) {
            Entry e = marked.get(i);
            if (i > 0) m.append('\n');
            int start = m.length();
            m.append(e.title);
            m.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), start, m.length(), 0);
            m.append(": ").append(e.name);
            if (!one) dim(m, "  " + Formatter.formatShortFileSize(activity, e.size));
        }
        if (marked.size() > shown) dim(m, "\n" + Lang.f("…and %d more", marked.size() - shown));
        if (one) {
            int start = m.length() + 1;
            m.append('\n').append(marked.get(0).file).append(" · ").append(Formatter.formatShortFileSize(activity, bytes));
            m.setSpan(new ForegroundColorSpan(Ff6Menu.LABEL), start, m.length(), 0);
        } else {
            m.append("\n\n").append(Lang.f("%s in all.", Formatter.formatShortFileSize(activity, bytes)));
        }
        if (one) m.append('\n');
        if (!used.isEmpty()) {
            String first = used.iterator().next();
            m.append('\n').append(one ? Lang.f("It is in use now, so %s goes back to the original game.", first)
                    : used.size() == 1 ? Lang.f("%s is in use now and goes back to the original game.", first)
                    : Lang.f("%1$d are in use now and go back to the original game: %2$s.", used.size(), String.join(", ", used)));
        }
        m.append("\n").append(Lang.t(one ? "To use it again, download it in Mods Options."
                : "To use them again, download them in Mods Options."));

        List<String> files = new ArrayList<>();
        for (Entry e : marked) files.add(e.file);
        Ff6Menu.showDelete(Ff6Menu.dialog(activity).setTitle(one ? Lang.t("Delete this mod?") : Lang.f("Delete %s?", mods(marked.size())))
                .setMessage(m)
                .setPositiveButton(Lang.t("Delete"), (d, w) -> {
                    deleting = activity.deleteFiles(files, () -> {
                        deleting = false;
                        removeGone();
                        update();
                    });
                    update();
                })
                .setNegativeButton(Lang.t("Keep"), null));
    }

    /** After a delete: rows whose file is gone leave, then sections with no rows; In use follows
     *  the selection (an option sent back to the original drops it from files it shared). */
    private void removeGone() {
        if (dialog == null || !dialog.isShowing()) return;
        Set<String> left = new HashSet<>();
        for (String file : ModsPrep.available(activity)) left.add(AtmaCatalog.key(file));
        for (Section s : new ArrayList<>(sections.values())) {
            for (Entry e : new ArrayList<>(s.entries)) {
                if (left.contains(AtmaCatalog.key(e.file))) {
                    e.used = activity.selected(e.file);
                    paint(e);
                    continue;
                }
                list.removeView(e.row);
                s.entries.remove(e);
            }
            if (s.entries.isEmpty()) {
                list.removeView(s.header);
                sections.remove(s.name);
            }
        }
    }

    private void enlarge(Entry e) {
        if (pictures.isShutdown()) return;
        pictures.execute(() -> {
            Bitmap full = decode(e.picture, 1600);
            activity.runOnUiThread(() -> {
                if (full != null && dialog.isShowing()) Ff6Menu.fullscreen(activity, full, e.title + " · " + e.name);
            });
        });
    }

    /** Thumbnails, one at a time off the main thread, each as small as its box needs. */
    private void loadPictures() {
        for (Entry e : entries()) {
            if (e.picture == null) continue;
            pictures.execute(() -> {
                Bitmap thumb = decode(e.picture, 400);
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing()) return;
                    e.image.set(thumb);
                    e.image.setVisibility(thumb == null ? View.GONE : View.VISIBLE);
                    e.glyph.setVisibility(thumb == null ? View.VISIBLE : View.GONE);
                });
            });
        }
    }

    private Bitmap decode(String picture, int limit) {
        try {
            return previews.ready() ? previews.bitmap(picture, limit) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private List<Entry> entries() {
        List<Entry> all = new ArrayList<>();
        for (Section s : sections.values()) all.addAll(s.entries);
        return all;
    }

    private void dim(SpannableStringBuilder m, String text) {
        int start = m.length();
        m.append(text);
        m.setSpan(new ForegroundColorSpan(Ff6Menu.LABEL), start, m.length(), 0);
    }

    private static String mods(int n) {
        return n == 1 ? Lang.t("1 mod") : Lang.f("%d mods", n);
    }

    private int dp(int n) {
        return Math.round(n * Ff6Menu.density(activity));
    }
}
