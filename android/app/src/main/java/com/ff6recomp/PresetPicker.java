package com.ff6recomp;

import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * The setup's preset choice: the presets, "Customize mods" and (with mods already chosen) "Keep
 * current choices" on the left; on the right, what the highlighted one changes, as a gallery of
 * original-versus-changed pictures (party sprites, portraits, title screen, font, ...), one
 * thing per page, and a line listing everything it changes.
 *
 * The download links ship with the app, so every preset works as it is. The pictures are Atma
 * Weapon's own preview pictures, which the APK carries (AtmaPreviews); a choice with none still
 * has its list of changes, and setup never sends the player off to get anything.
 */
final class PresetPicker {
    /** Start from the original game and choose the mods group by group (not "make your own mod"). */
    static final String OWN = Lang.mark("Customize mods"), KEEP = Lang.mark("Keep current choices");
    /** The pages first, most visible change first; other options follow in the preset's order. */
    private static final List<String> FIRST = Arrays.asList("spriteset", "sprsinterra", "portraitsdia", "portraitsbat",
            "titlescreen", "font", "uitext", "ultui", "battleback", "mobs", "wallp", "worldmaptex", "espersui",
            "skytexture", "snowtex", "grasstex");
    private static final int PICTURES_DP = 168;
    /** A caption's width beside a stacked picture. */
    private static final int CAPTION_DP = 120;

    /** One page of the gallery: an option the choice changes, the original's picture and its own. */
    private record Page(String title, String before, String after, String label) {}

    private final MainActivity activity;
    private final Executor io;
    private final AtmaPreviews previews;
    private final AtmaPresets presets;
    private final AtmaOrder order;
    private final Consumer<String> highlight;
    private final LinearLayout root, pictures, nav;
    private final TextView pageTitle, counter, changes;
    private final Cell left, right;
    private final Button previous, next;
    /** Decoded pictures, kept while the step shows so paging back and forth is instant. */
    private final Map<String, Bitmap> decoded = new LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
            return size() > 24;
        }
    };
    private List<Page> pages = Collections.emptyList();
    private int shown, revision;

    PresetPicker(MainActivity activity, Executor io, LinearLayout parent, String current,
                 boolean showKeep, Consumer<String> highlight) {
        this.activity = activity;
        this.io = io;
        this.highlight = highlight;
        previews = new AtmaPreviews(activity);
        presets = AtmaPresets.get(activity);
        order = AtmaOrder.get(activity);

        root = new LinearLayout(activity);
        root.setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10));
        GradientDrawable card = new GradientDrawable();
        card.setColor(0x6608103A);
        card.setStroke(Math.max(1, activity.dp(1)), 0x40D8BC74);
        card.setCornerRadius(activity.dp(10));
        root.setBackground(card);
        parent.addView(root, new LinearLayout.LayoutParams(-1, -2));
        RadioGroup choices = new RadioGroup(activity);
        choices.setPadding(0, 0, activity.dp(12), 0);
        root.addView(choices, new LinearLayout.LayoutParams(0, -2, 0.32f));

        LinearLayout preview = column();
        root.addView(preview, new LinearLayout.LayoutParams(0, -2, 0.68f));
        // the page's title, and paging when there is more than one
        LinearLayout head = new LinearLayout(activity);
        head.setGravity(Gravity.CENTER_VERTICAL);
        pageTitle = Ff6Menu.title(activity, "", 17);
        pageTitle.setSingleLine(true);
        pageTitle.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(pageTitle, new LinearLayout.LayoutParams(0, -2, 1));
        nav = new LinearLayout(activity);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        previous = small("‹", v -> turn(-1));
        nav.addView(previous);
        counter = Ff6Menu.text(activity, "", 13, Ff6Menu.LABEL, false);
        counter.setPadding(activity.dp(8), 0, activity.dp(8), 0);
        nav.addView(counter);
        next = small("›", v -> turn(1));
        nav.addView(next);
        head.addView(nav);
        preview.addView(head, new LinearLayout.LayoutParams(-1, activity.dp(38)));

        pictures = new LinearLayout(activity);
        left = new Cell(Lang.t("Original (Steam)"));
        right = new Cell("");
        pictures.addView(left.root, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, -1, 1);
        rp.leftMargin = activity.dp(8);
        pictures.addView(right.root, rp);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-1, activity.dp(PICTURES_DP));
        pp.topMargin = activity.dp(4);
        preview.addView(pictures, pp);

        changes = Ff6Menu.text(activity, "", 13, Ff6Menu.LABEL, false);
        changes.setMaxLines(3);
        changes.setEllipsize(TextUtils.TruncateAt.END);
        changes.setPadding(0, activity.dp(6), 0, 0);
        preview.addView(changes);

        for (String name : presets.presets.keySet()) addChoice(choices, name, current);
        addChoice(choices, OWN, current);
        if (showKeep) addChoice(choices, KEEP, current);
        refresh(current);
    }

    private void addChoice(RadioGroup choices, String name, String current) {
        RadioButton choice = new RadioButton(activity);
        choice.setId(View.generateViewId());
        choice.setText(OWN.equals(name) || KEEP.equals(name) ? Lang.t(name) : Lang.catalog(name));
        choice.setTextColor(Ff6Menu.TEXT);
        choice.setButtonTintList(android.content.res.ColorStateList.valueOf(Ff6Menu.GOLD));
        choice.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
        choice.setMinHeight(activity.dp(47));
        choices.addView(choice, new RadioGroup.LayoutParams(-1, -2));
        if (name.equals(current)) choices.check(choice.getId());
        choice.setOnClickListener(v -> {
            highlight.accept(name);
            refresh(name);
        });
    }

    /** What a choice sets, option by option, as the pictures and the options list name them. */
    private Map<String, String> choicesOf(String name) {
        if (KEEP.equals(name)) return order.current(ModsPrep.loadSelection(activity));
        Map<String, String> preset = presets.presets.get(name);
        return preset == null ? Collections.emptyMap() : order.current(order.preset(preset));
    }

    private void refresh(String name) {
        Map<String, String> set = choicesOf(name);
        boolean ready = previews.ready(), own = OWN.equals(name);
        pages = own ? Collections.emptyList() : pagesOf(set);
        shown = 0;
        changes.setText(own ? Lang.t("Starts from the original game. Next, you go through the mods one group at a time "
                + "(party sprites, portraits, music, ...) and choose what to change.") : describe(set));
        changes.setTextColor(own ? Ff6Menu.TEXT : Ff6Menu.LABEL);
        boolean gallery = ready && !pages.isEmpty();
        changes.setMaxLines(own || !gallery ? 6 : 3);
        pictures.setVisibility(gallery ? View.VISIBLE : View.GONE);
        nav.setVisibility(gallery && pages.size() > 1 ? View.VISIBLE : View.GONE);
        if (own) pageTitle.setText(Lang.t(OWN));
        else if (!gallery) pageTitle.setText(KEEP.equals(name) ? Lang.t("Your current mods") : name);
        show();
    }

    private void turn(int step) {
        if (pages.isEmpty()) return;
        shown = Math.floorMod(shown + step, pages.size());
        show();
    }

    /** The page now shown: its two pictures, decoded off the UI thread (the cells say so meanwhile). */
    private void show() {
        int request = ++revision;
        if (pages.isEmpty() || !previews.ready()) return;
        Page page = pages.get(shown);
        pageTitle.setText(page.title());
        counter.setText((shown + 1) + " / " + pages.size());
        right.caption.setText(page.label());
        Bitmap a = cached(page.before()), b = cached(page.after());
        if ((page.before() == null || a != null) && b != null) {
            place(page, a, b);
            return;
        }
        left.waiting();
        right.waiting();
        io.execute(() -> {
            Bitmap before = decode(page.before()), after = decode(page.after());
            activity.runOnUiThread(() -> {
                // not "attached to the window": on a cold start the step is built before the window's
                // first layout, and a quick decode used to be dropped, leaving "Loading…" for good
                if (request != revision || activity.isDestroyed()) return;
                place(page, before, after);
            });
        });
    }

    private void place(Page page, Bitmap before, Bitmap after) {
        // side by side (caption above each), or one above the other with the captions beside them
        // when that shows the pair bigger (fonts, dialogue boxes, portrait rows, menu bars)
        int w = pictures.getWidth(), h = activity.dp(PICTURES_DP), gap = activity.dp(8), in = activity.dp(8);
        if (w == 0) {
            // before the first layout: place them by shape now, and by the room they have once laid out
            int request = revision;
            pictures.post(() -> {
                if (request == revision && pictures.getWidth() > 0) place(page, before, after);
            });
        }
        int line = left.caption.getLineHeight() + activity.dp(2);
        boolean stacked = w > 0
                ? PreviewPicture.stack(before, after, (w - gap) / 2 - in, h - line - in,
                        w - activity.dp(CAPTION_DP) - in, (h - activity.dp(4)) / 2 - in)
                : PreviewPicture.aspect(before, after) > 1.9f;
        pictures.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        for (Cell c : new Cell[] {left, right}) {
            LinearLayout.LayoutParams lp = stacked ? new LinearLayout.LayoutParams(-1, 0, 1) : new LinearLayout.LayoutParams(0, -1, 1);
            if (c == right) {
                if (stacked) lp.topMargin = activity.dp(4);
                else lp.leftMargin = gap;
            }
            c.root.setLayoutParams(lp);
            c.arrange(stacked);
        }
        left.picture(before, page.before() == null ? Lang.t("The original has no picture") : Lang.t("Picture unavailable"));
        right.picture(after, Lang.t("Picture unavailable"));
    }

    /** The gallery's pages for a choice: each option it changes that has pictures on both sides. */
    private List<Page> pagesOf(Map<String, String> set) {
        List<String> keys = new ArrayList<>();
        for (String key : FIRST) if (set.containsKey(key)) keys.add(key);
        for (String key : set.keySet()) if (!keys.contains(key)) keys.add(key);
        List<Page> result = new ArrayList<>();
        for (String key : keys) {
            String value = set.get(key), original = order.original(key);
            if (value == null || value.equalsIgnoreCase(original) || value.equalsIgnoreCase("NO")) continue;
            String after = first(previews.pictures(key, value));
            if (after == null) continue;
            String before = original == null ? null : first(previews.pictures(key, original));
            AtmaOrder.Option option = order.options.get(key);
            String label = option == null ? value : ModsActivity.choiceName(option.choices.getOrDefault(value, value));
            if (label.equalsIgnoreCase("YES") || label.equalsIgnoreCase("Enabled")) label = Lang.t("With the mod");
            result.add(new Page(title(key, option), before, after, label));
        }
        return result;
    }

    /** "Changes 36 things: party sprites, dialogue portraits, ... and 31 more." */
    private String describe(Map<String, String> set) {
        List<String> names = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (String key : FIRST) if (set.containsKey(key)) keys.add(key);
        for (String key : set.keySet()) if (!keys.contains(key)) keys.add(key);
        int songs = 0;
        for (String key : keys) {
            String value = set.get(key);
            if (key.startsWith("bgm_")) {
                if (!AtmaPresets.DEFAULT.equalsIgnoreCase(value)) songs++;
                continue;
            }
            String original = order.original(key);
            if (value == null || value.equalsIgnoreCase(original) || value.equalsIgnoreCase("NO")) continue;
            names.add(title(key, order.options.get(key)));
        }
        if (songs > 0) names.add(Lang.f(songs == 1 ? "new recordings for %d song" : "new recordings for %d songs", songs));
        if (names.isEmpty()) return Lang.t("Changes nothing: the original game.");
        int listed = Math.min(5, names.size());
        String list = String.join(", ", names.subList(0, listed));
        if (names.size() > listed)
            return Lang.f("Changes %1$d things: %2$s and %3$d more.", names.size(), list, names.size() - listed);
        return Lang.f(names.size() == 1 ? "Changes %1$d thing: %2$s." : "Changes %1$d things: %2$s.", names.size(), list);
    }

    private static String title(String key, AtmaOrder.Option option) {
        if (option == null) return key;
        if (key.equals("spriteset")) return Lang.t("Party sprites");
        if (option.section.equals("Party sprites") || option.section.startsWith("NPC"))
            return Lang.f("%s sprite", Lang.catalog(option.title));
        return Lang.catalog(option.title);
    }

    private Button small(String label, View.OnClickListener action) {
        Button b = Ff6Menu.button(activity, label, action);
        b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18);
        b.setMinHeight(activity.dp(34));
        b.setMinimumHeight(activity.dp(34));
        b.setMinWidth(activity.dp(44));
        b.setMinimumWidth(activity.dp(44));
        b.setPadding(activity.dp(10), 0, activity.dp(10), 0);
        return b;
    }

    private static String first(List<String> pictures) {
        return pictures.isEmpty() ? null : pictures.get(0);
    }

    private Bitmap cached(String picture) {
        if (picture == null) return null;
        synchronized (decoded) {
            return decoded.get(picture);
        }
    }

    private Bitmap decode(String picture) {
        if (picture == null) return null;
        Bitmap known = cached(picture);
        if (known != null) return known;
        try {
            Bitmap b = previews.bitmap(picture);
            if (b != null) synchronized (decoded) {
                decoded.put(picture, b);
            }
            return b;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private LinearLayout column() {
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        return col;
    }

    /** One side of the comparison: a caption, then the picture, or a line saying why there is none. */
    private final class Cell {
        final LinearLayout root;
        final TextView caption, message;
        final FrameLayout frame;
        final PreviewPicture image;

        Cell(String title) {
            root = column();
            caption = Ff6Menu.text(activity, title, 12, Ff6Menu.LABEL, false);
            caption.setEllipsize(TextUtils.TruncateAt.END);
            root.addView(caption);
            frame = new FrameLayout(activity);
            GradientDrawable back = new GradientDrawable();
            back.setColor(0xFF0C1028);
            back.setCornerRadius(activity.dp(6));
            back.setStroke(Math.max(1, activity.dp(1)), 0x30D8BC74);
            frame.setBackground(back);
            int in = activity.dp(3);
            frame.setPadding(in, in, in, in);
            image = new PreviewPicture(activity);
            image.setOnClickListener(v -> Ff6Menu.fullscreen(activity, image.bitmap(), caption.getText().toString()));
            frame.addView(image, new FrameLayout.LayoutParams(-1, -1));
            message = Ff6Menu.text(activity, "", 13, Ff6Menu.DISABLED, false);
            message.setGravity(Gravity.CENTER);
            frame.addView(message, new FrameLayout.LayoutParams(-1, -1));
            root.addView(frame);
            arrange(false);
        }

        /** Side by side: the caption on one line above the picture. Stacked: the caption beside it,
         *  so the picture has the cell's whole height. */
        void arrange(boolean stacked) {
            root.setOrientation(stacked ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            caption.setSingleLine(!stacked);
            if (stacked) caption.setMaxLines(3);
            caption.setGravity(stacked ? Gravity.CENTER_VERTICAL : Gravity.START);
            caption.setPadding(0, 0, stacked ? activity.dp(8) : 0, 0);
            caption.setLayoutParams(stacked ? new LinearLayout.LayoutParams(activity.dp(CAPTION_DP), -1)
                    : new LinearLayout.LayoutParams(-1, -2));
            frame.setLayoutParams(stacked ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1));
        }

        void waiting() {
            image.set(null);
            image.setClickable(false);
            message.setText(Lang.t("Loading…"));
            message.setVisibility(View.VISIBLE);
        }

        void picture(Bitmap b, String missing) {
            image.set(b);
            image.setClickable(b != null);
            message.setText(b == null ? missing : "");
            message.setVisibility(b == null ? View.VISIBLE : View.GONE);
        }
    }
}
