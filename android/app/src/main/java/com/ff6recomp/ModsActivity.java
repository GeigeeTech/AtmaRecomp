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
    /** The app's own groups (looked up when shown: label()); the mods' own groups keep their names. */
    static final String PRESETS = Lang.mark("Presets"), MUSIC = Lang.mark("Music"), OTHER = Lang.mark("Other mods");
    private static final int REQ_MOD = 2;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Map<String, Ff6Menu.Row> tabs = new LinkedHashMap<>();
    private final Set<String> selection = new LinkedHashSet<>();
    private final Set<String> installed = new LinkedHashSet<>();
    private AtmaOrder order;
    private AtmaPresets presets;
    private AtmaPreviews previews;
    private MusicPreview musicPreview;
    private AtmaCatalog catalog = new AtmaCatalog();
    private LinearLayout contents, navigation;
    private ScrollView scroll;
    private InstallProgressView progress;
    private Button importButton, listButton, installButton, cancelButton, playButton;
    private TextView status, details, stepLabel;
    /** A first setup's groups, shown one at a time; empty otherwise. */
    private final List<String> steps = new ArrayList<>();
    private int step;
    private String page;
    private boolean busy, setup, downloadedOnly;
    private volatile boolean canceled;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        order = AtmaOrder.get(this);
        presets = AtmaPresets.get(this);
        previews = new AtmaPreviews(this);
        musicPreview = new MusicPreview(this, io);
        selection.addAll(ModsPrep.loadSelection(this));
        setup = getIntent().getBooleanExtra(EXTRA_SETUP, false);
        downloadedOnly = getIntent().getBooleanExtra(EXTRA_DOWNLOADED, false);
        refreshInstalled();
        List<String> sections = sections();
        // a first setup goes through the groups one at a time
        if (setup) steps.addAll(sections);
        if (state != null) step = Math.max(0, Math.min(state.getInt("step", 0), steps.size() - 1));
        String first = setup ? steps.get(step) : sections.get(0);
        page = state == null || setup ? first : state.getString("section", first);

        LinearLayout root = column();
        root.setBackgroundColor(Ff6Menu.BACKDROP);
        root.setPadding(dp(14), dp(10), dp(14), dp(8));
        LinearLayout header = new LinearLayout(this);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.setPadding(0, dp(4), 0, dp(6));
        if (!setup) header.addView(button(Lang.t("Back"), v -> onBackPressed()));
        TextView title = Ff6Menu.text(this, setup ? Lang.t("Customize mods") : downloadedOnly ? Lang.t("Downloaded Mods") : Lang.t("Mods Options"),
                24, Ff6Menu.GOLD, true);
        title.setPadding(dp(14), dp(8), 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (setup) {
            stepLabel = Ff6Menu.text(this, "", 16, Ff6Menu.LABEL, false);
            stepLabel.setPadding(0, dp(8), dp(8), 0);
            header.addView(stepLabel);
        } else {
            // Mods Options: what is chosen but not here yet; Downloaded Mods: removing what is here
            if (downloadedOnly) listButton = Ff6Menu.danger(button(Lang.t("Delete mods"), v -> deleteList()));
            else listButton = button(Lang.t("To download"), v -> downloadList());
            header.addView(listButton);
            importButton = button(Lang.t("Add mod file"), v -> pick(REQ_MOD));
            header.addView(importButton);
        }
        root.addView(header);

        LinearLayout body = new LinearLayout(this);
        body.setPadding(0, dp(8), 0, dp(4));
        navigation = column();
        if (!setup) {
            navigation.setPadding(dp(4), dp(10), dp(8), dp(10));
            ScrollView side = scroller(navigation);
            side.setBackground(Ff6Menu.window(this));
            body.addView(side, new LinearLayout.LayoutParams(dp(250), -1));
        }
        contents = column();
        contents.setPadding(dp(18), dp(12), dp(16), dp(12));
        scroll = scroller(contents);
        scroll.setBackground(Ff6Menu.window(this));
        LinearLayout.LayoutParams panel = new LinearLayout.LayoutParams(0, -1, 1);
        if (!setup) panel.leftMargin = dp(12);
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
        installButton = button(Lang.t("Install selection"), v -> install(false));
        cancelButton = button(Lang.t("Cancel"), v -> cancel());
        cancelButton.setVisibility(View.GONE);
        if (setup) {
            // Back | what is chosen so far | Next (Done on the last group)
            Button back = button(Lang.t("Back"), v -> onBackPressed());
            ((LinearLayout.LayoutParams) back.getLayoutParams()).leftMargin = 0;
            footer.addView(back);
            status.setPadding(dp(16), 0, dp(8), 0);
            footer.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
            playButton = button(Lang.t("Next"), v -> nextStep());
            Ff6Menu.accent(playButton);
            footer.addView(playButton);
        } else {
            footer.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
            footer.addView(cancelButton);
            footer.addView(installButton);
        }
        if (!setup && getIntent().getBooleanExtra(EXTRA_PLAY, false)) {
            playButton = button(Lang.t("Install and play"), v -> install(true));
            footer.addView(playButton);
        }
        root.addView(footer);
        setContentView(root);

        if (!setup) for (String section : sections) addTab(section);
        loadCatalog();
        show(page, true);
    }

    /** The next group of a first setup, or back to the setup after the last one. */
    private void nextStep() {
        if (busy) return;
        if (step + 1 < steps.size()) {
            step++;
            show(steps.get(step), true);
        } else {
            finishToPlay();
        }
    }

    /** The groups, in the game's order: Presets first, Music before the interface, Other last
     *  (Downloaded Mods: only groups with something on the device; a first setup: no Other). */
    private List<String> sections() {
        List<String> sections = new ArrayList<>();
        if (!setup && !downloadedOnly) sections.add(PRESETS);
        boolean music = !downloadedOnly || hasInstalledMusic();
        for (AtmaOrder.Option option : order.options.values()) {
            if (option.section.equals("Fonts and interface") && music && !sections.contains(MUSIC)) sections.add(MUSIC);
            if ((!downloadedOnly || hasInstalled(option.key, option.choices.keySet())) && !sections.contains(option.section))
                sections.add(option.section);
        }
        if (music && !sections.contains(MUSIC)) sections.add(MUSIC);
        if (!setup) sections.add(OTHER);
        return sections;
    }

    private void refreshInstalled() {
        installed.clear();
        for (String file : ModsPrep.available(this)) installed.add(AtmaCatalog.key(file));
    }

    /** After a delete: a group with nothing left on the device leaves Downloaded Mods. */
    private void refreshTabs() {
        refreshInstalled();
        List<String> sections = sections();
        tabs.clear();
        navigation.removeAllViews();
        for (String section : sections) addTab(section);
        show(tabs.containsKey(page) ? page : sections.get(0), false);
    }

    /** Chosen files that are not on this device yet, by the option they belong to (a file on its
     *  own when it belongs to none). */
    private Map<String, List<String>> pendingGroups() {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        for (String file : selection) {
            if (installed.contains(AtmaCatalog.key(file))) continue;
            groups.computeIfAbsent(group(file), g -> new ArrayList<>()).add(file);
        }
        return groups;
    }

    private String group(String file) {
        AtmaOrder.Item item = order.item(file);
        return item != null && (item.var.startsWith("bgm_") || order.options.containsKey(item.var)) ? item.var : file;
    }

    /** A group's name and the choice, as the Mods pages show them. */
    private String[] describe(String group, List<String> files) {
        String count = files.size() > 1 ? " " + Lang.f("(%d files)", files.size()) : "";
        if (group.startsWith("bgm_"))
            return new String[] {presets.title(group.substring(4)) + " · " + Lang.t(MUSIC), presets.arrangement(files.get(0)) + count};
        AtmaOrder.Option option = order.options.get(group);
        if (option == null) return new String[] {group, Lang.t("Other mod")};
        String value = order.current(selection).get(group);
        String choice = value == null ? files.get(0) : option.choices.getOrDefault(value, value);
        return new String[] {Lang.catalog(option.title) + " · " + label(option.section), choiceName(choice) + count};
    }

    /** Takes a group's files out of a selection: an option goes back to the original game. */
    private void deselect(Set<String> next, String group) {
        Set<String> drop = new java.util.HashSet<>();
        if (group.startsWith("bgm_") || order.options.containsKey(group))
            for (String file : order.files(group, null)) drop.add(AtmaCatalog.key(file));
        else drop.add(AtmaCatalog.key(group));
        next.removeIf(file -> drop.contains(AtmaCatalog.key(file)));
    }

    private String downloadTitle() {
        int files = 0;
        for (List<String> group : pendingGroups().values()) files += group.size();
        return files == 0 ? Lang.t("Nothing to download") : files == 1 ? Lang.t("1 file to download")
                : Lang.f("%d files to download", files);
    }

    /** Mods Options: the chosen mods that are not on this device yet. Tapping one takes it off
     *  the list (its option goes back to the original game); Download all gets the rest. */
    private void downloadList() {
        if (busy) return;
        Map<String, List<String>> groups = pendingGroups();
        LinearLayout list = column();
        list.setPadding(dp(8), dp(4), dp(8), dp(4));
        TextView none = text(Lang.t("Everything you chose is on this device."), 16, MainActivity.TEXT);
        none.setPadding(dp(8), dp(8), 0, dp(8));
        none.setVisibility(groups.isEmpty() ? View.VISIBLE : View.GONE);
        list.addView(none);
        if (!groups.isEmpty()) {
            TextView hint = text(Lang.t("Tap a mod to take it off the list."), 14, MainActivity.DIM);
            hint.setPadding(dp(8), 0, 0, dp(6));
            list.addView(hint);
        }
        AlertDialog dialog = Ff6Menu.show(Ff6Menu.dialog(this).setTitle(downloadTitle()).setView(scroller(list))
                .setPositiveButton(Lang.t("Download all"), (d, w) -> install(false))
                .setNegativeButton(Lang.t("Close"), null));
        Button all = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (all != null && groups.isEmpty()) all.setVisibility(View.GONE);
        for (Map.Entry<String, List<String>> g : groups.entrySet()) {
            String[] name = describe(g.getKey(), g.getValue());
            View[] row = new View[1];
            row[0] = choiceRow(name[0], name[1], v -> {
                Set<String> next = new LinkedHashSet<>(selection);
                deselect(next, g.getKey());
                if (!save(next)) return;
                list.removeView(row[0]);
                dialog.setTitle(downloadTitle());
                if (pendingGroups().isEmpty()) {
                    if (list.getChildCount() > 1) list.removeViewAt(1);      // the hint
                    none.setVisibility(View.VISIBLE);
                    if (all != null) all.setVisibility(View.GONE);
                }
            });
            list.addView(row[0]);
        }
    }

    /** Downloaded Mods: every mod file on this device, with what each is for (DeleteModsDialog). */
    private void deleteList() {
        if (busy) return;
        new DeleteModsDialog(this, order, presets, previews).show();
    }

    /** Every group in the Mods pages' order, whatever is on the device (Delete mods sorts by it). */
    List<String> sectionOrder() {
        List<String> all = new ArrayList<>();
        for (AtmaOrder.Option option : order.options.values()) {
            if (option.section.equals("Fonts and interface") && !all.contains(MUSIC)) all.add(MUSIC);
            if (!all.contains(option.section)) all.add(option.section);
        }
        if (!all.contains(MUSIC)) all.add(MUSIC);
        all.add(OTHER);
        return all;
    }

    /** The selection uses this file. */
    boolean selected(String file) {
        String key = AtmaCatalog.key(file);
        return selection.stream().anyMatch(f -> AtmaCatalog.key(f).equals(key));
    }

    /**
     * Deletes mod files and what was extracted from them. An option whose file in use is gone goes
     * back to the original game, and the page follows; finished runs after any outcome. False when
     * something else is running (nothing started).
     */
    boolean deleteFiles(List<String> files, Runnable finished) {
        if (busy || files.isEmpty()) return false;
        Set<String> groups = new LinkedHashSet<>();
        for (String file : files) if (selected(file)) groups.add(group(file));
        stopMusicPreview();                                  // it may be playing one of them
        boolean one = files.size() == 1;
        run(one ? Lang.f("Deleting %s…", files.get(0)) : Lang.f("Deleting %d mods…", files.size()), p -> {
            for (String file : files)
                if (!ModsPrep.delete(this, file)) throw new IOException(Lang.f("Could not delete %s.", file));
            return one ? Lang.f("%s is deleted from this device.", files.get(0))
                    : Lang.f("%d mods are deleted from this device.", files.size());
        }, null, () -> {
            // also after a failure: whatever did go leaves the selection and the page
            refreshInstalled();
            Set<String> next = new LinkedHashSet<>(selection);
            for (String file : files)
                if (!installed.contains(AtmaCatalog.key(file)) && groups.contains(group(file))) deselect(next, group(file));
            if (!next.equals(selection)) store(next);
            refreshTabs();
            finished.run();
        });
        return true;
    }

    private void addTab(String label) {
        if (tabs.containsKey(label)) return;
        Ff6Menu.Row tab = new Ff6Menu.Row(this, label(label), 17, Ff6Menu.TEXT);
        tab.setOnClickListener(v -> show(label, true));
        tabs.put(label, tab);
        navigation.addView(tab, new LinearLayout.LayoutParams(-1, -2));
    }

    /** A group's name in the current language: the app's own groups and the catalog's sections. */
    static String label(String group) {
        return group.equals(PRESETS) || group.equals(MUSIC) || group.equals(OTHER) ? Lang.t(group) : Lang.catalog(group);
    }

    /** The catalog's plain choice words in the current language; any other choice is a mod's name,
     *  shown as written. The catalog calls the original "No Override" (installer talk). */
    static String choiceName(String name) {
        if (name == null) return null;
        if ("No Override".equalsIgnoreCase(name)) return Lang.t("Original");
        for (String word : CHOICE_WORDS) if (word.equalsIgnoreCase(name)) return Lang.t(word);
        return name;
    }

    private static final String[] CHOICE_WORDS = {Lang.mark("Default"), Lang.mark("On"), Lang.mark("Off")};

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
        TextView name = Ff6Menu.text(this, label(page), 22, Ff6Menu.GOLD, true);
        contents.addView(name);
        if (setup) {
            stepLabel.setText(Lang.f("Step %1$d of %2$d", step + 1, steps.size()));
            playButton.setText(Lang.t(step + 1 < steps.size() ? "Next" : "Done"));
            TextView hint = text(step == 0
                    ? Lang.t("Tap a row to see its choices side by side with the original game. Rows you leave alone stay original.")
                    : Lang.t(step + 1 < steps.size() ? "Tap a row to change it, or press Next." : "Tap a row to change it, or press Done."),
                    14, MainActivity.DIM);
            hint.setPadding(0, dp(4), 0, dp(8));
            contents.addView(hint);
        }
        if (page.equals(PRESETS)) {
            for (Map.Entry<String, Map<String, String>> p : presets.presets.entrySet()) {
                Set<String> files = order.preset(p.getValue());
                contents.addView(choiceRow(Lang.catalog(p.getKey()), Lang.f("%d files", files.size()), v -> usePreset(p.getKey(), files)));
            }
            contents.addView(choiceRow(Lang.t(PresetPicker.OWN), Lang.t("Start from the original game, then choose mods group by group"),
                    v -> usePreset(PresetPicker.OWN, new LinkedHashSet<>())));
        } else if (page.equals(MUSIC)) {
            for (String song : presets.songs.keySet()) {
                Map<String, String> choices = new LinkedHashMap<>();
                choices.put(AtmaPresets.DEFAULT, Lang.t("Original track"));
                for (String file : order.files("bgm_" + song, null)) choices.put(file, presets.arrangement(file));
                addOption(presets.title(song), "bgm_" + song, choices);
            }
        } else if (page.equals(OTHER)) {
            Map<String, String> other = new LinkedHashMap<>();
            if (!downloadedOnly) for (AtmaCatalog.Entry entry : catalog.entries()) addOther(other, entry.file);
            for (String file : local) addOther(other, file);
            if (other.isEmpty()) contents.addView(text(downloadedOnly ? Lang.t("No other mods downloaded.")
                    : Lang.t("Add a .7z, .zip, .ips or .dif file to use a local mod."), 14, MainActivity.DIM));
            for (String file : other.values()) {
                String key = AtmaCatalog.key(file);
                boolean selected = selection.stream().anyMatch(f -> AtmaCatalog.key(f).equals(key));
                String availability = availability(Collections.singletonList(file));
                contents.addView(choiceRow(file, selected ? Lang.t("Selected") + " · " + availability : availability, v -> {
                    Set<String> next = new LinkedHashSet<>(selection);
                    if (selected) next.removeIf(f -> AtmaCatalog.key(f).equals(key));
                    else next.add(file);
                    save(next);
                }));
            }
        } else {
            for (AtmaOrder.Option option : order.options.values())
                if (page.equals(option.section)) addOption(Lang.catalog(option.title), option.key, option.choices);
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

    void previewMusic(String song, String choice, MusicPreview.Listener listener) {
        String path = getIntent().getStringExtra(EXTRA_GAME);
        String archive = AtmaPresets.DEFAULT.equals(choice) ? null : choice;
        musicPreview.toggle(song, archive, path == null ? null : new File(path), catalog,
                !setup && !downloadedOnly, listener);
    }

    void stopMusicPreview() {
        musicPreview.stop();
    }

    void closeMusicPreview(String archive) {
        musicPreview.closeSession(archive);
    }

    void musicPreviewClosed(String error) {
        if (isFinishing() || isDestroyed()) return;
        Set<String> before = new LinkedHashSet<>(installed);
        refreshInstalled();
        if (!before.equals(installed)) show(page, false);
        if (error != null) details.setText(error);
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
        Map<String, String> named = new LinkedHashMap<>();
        for (Map.Entry<String, String> c : choices.entrySet()) named.put(c.getKey(), choiceName(c.getValue()));
        choices = named;
        List<String> values = new ArrayList<>(choices.keySet());
        List<String> names = new ArrayList<>(choices.values());
        String[] labels = new String[values.size()];
        int original = 0;
        for (int i = 0; i < values.size(); i++) {
            List<String> files = order.files(key, values.get(i));
            String label = choices.get(values.get(i));
            labels[i] = files.isEmpty() ? label : label + " · " + availability(files);
            if (files.isEmpty()) original = i;
        }
        int checked = chosen(key, values);
        String current = checked < 0 ? "" : labels[checked];
        final int selected = Math.max(0, checked), baseline = original;
        ModChoiceDialog.Deleter deleter = downloadedOnly
                ? (value, name, shown, shownNames, done) -> deleteChoice(title, key, value, name, shown, shownNames, done)
                : null;
        contents.addView(choiceRow(title, current, v -> new ModChoiceDialog(this, previews, io, key,
                values, names, labels, baseline, selected, value -> {
                    Set<String> next = new LinkedHashSet<>(selection);
                    order.select(next, key, value);
                    return save(next);
                }, deleter).show(title)));
    }

    /** The choice of an option the selection uses: the largest one whose files are all in it
     *  (an installer choice can share a base archive with another choice); -1 if none. */
    int chosen(String key, List<String> values) {
        int checked = -1, best = -1;
        for (int i = 0; i < values.size(); i++) {
            List<String> files = order.files(key, values.get(i));
            if (selection.containsAll(files) && files.size() > best) {
                best = files.size();
                checked = i;
            }
        }
        return checked;
    }

    /** Every file of a choice is on this device (the original game's: it needs none). */
    boolean onDevice(String key, String value) {
        for (String file : order.files(key, value)) if (!installed.contains(AtmaCatalog.key(file))) return false;
        return true;
    }

    /** A choice has a file on this device to delete (the original game's never does). */
    boolean deletable(String key, String value) {
        for (String file : order.files(key, value)) if (installed.contains(AtmaCatalog.key(file))) return true;
        return false;
    }

    /**
     * Downloaded Mods: deletes one choice of an option from this device, after asking. A file that
     * another choice on the device also needs stays, unless that would leave nothing to delete;
     * then it goes too, and the question names the choices that go with it. A choice in use goes
     * back to the original game.
     */
    private void deleteChoice(String title, String key, String value, String name,
                              List<String> values, List<String> names, Runnable deleted) {
        if (busy) return;
        List<String> mine = new ArrayList<>();
        for (String file : order.files(key, value)) if (installed.contains(AtmaCatalog.key(file))) mine.add(file);
        if (mine.isEmpty()) return;
        Set<String> shared = new java.util.HashSet<>();
        for (String other : values)
            if (!other.equals(value) && onDevice(key, other))
                for (String file : order.files(key, other)) shared.add(AtmaCatalog.key(file));
        List<String> doomed = new ArrayList<>();
        for (String file : mine) if (!shared.contains(AtmaCatalog.key(file))) doomed.add(file);
        if (doomed.isEmpty()) doomed.addAll(mine);
        Set<String> gone = new java.util.HashSet<>();
        for (String file : doomed) gone.add(AtmaCatalog.key(file));
        List<String> also = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            String other = values.get(i);
            if (other.equals(value) || !onDevice(key, other)) continue;
            for (String file : order.files(key, other)) {
                if (!gone.contains(AtmaCatalog.key(file))) continue;
                also.add(names.get(i));
                break;
            }
        }
        boolean used = selection.stream().anyMatch(f -> gone.contains(AtmaCatalog.key(f)));
        long bytes = 0;
        for (String file : doomed) {
            File local = ModsPrep.local(this, file);
            if (local != null) bytes += local.length();
        }

        android.text.SpannableStringBuilder message = new android.text.SpannableStringBuilder(title + ": " + name);
        message.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), 0, message.length(), 0);
        int start = message.length() + 1;
        message.append('\n').append(String.join("\n", doomed))
                .append(" · ").append(android.text.format.Formatter.formatShortFileSize(this, bytes));
        message.setSpan(new android.text.style.ForegroundColorSpan(Ff6Menu.LABEL), start, message.length(), 0);
        message.append("\n");
        if (!also.isEmpty()) message.append("\n").append(Lang.f("This also deletes %s, which needs the same file.",
                String.join(", ", also)));
        if (used) {
            int current = chosen(key, values);
            boolean it = current < 0 || values.get(current).equals(value);
            boolean track = key.startsWith("bgm_");
            message.append('\n').append(it
                    ? Lang.f(track ? "It is in use now, so %s goes back to the original track."
                            : "It is in use now, so %s goes back to the original game.", title)
                    : Lang.f(track ? "%1$s is in use now, so %2$s goes back to the original track."
                            : "%1$s is in use now, so %2$s goes back to the original game.", names.get(current), title));
        }
        message.append("\n").append(Lang.t("To use it again, download it in Mods Options."));

        Ff6Menu.showDelete(Ff6Menu.dialog(this).setTitle(Lang.t("Delete this mod?")).setMessage(message)
                .setPositiveButton(Lang.t("Delete"), (d, w) -> {
                    stopMusicPreview();                      // it may be playing the file
                    run(Lang.f("Deleting %s…", name), p -> {
                        for (String file : doomed)
                            if (!ModsPrep.delete(this, file)) throw new IOException(Lang.f("Could not delete %s.", file));
                        return Lang.f("%s is deleted from this device.", title + ": " + name);
                    }, null, () -> {
                        // also after a failure: whatever did go leaves the selection and the page
                        refreshInstalled();
                        boolean lost = false;
                        for (String file : doomed) lost |= !installed.contains(AtmaCatalog.key(file));
                        if (used && lost) {
                            Set<String> next = new LinkedHashSet<>(selection);
                            deselect(next, key);
                            store(next);
                        }
                        refreshTabs();
                        deleted.run();
                    });
                })
                .setNegativeButton(Lang.t("Keep"), null));
    }

    private String availability(List<String> files) {
        int missing = 0;
        for (String file : files) {
            if (installed.contains(AtmaCatalog.key(file))) continue;
            if (catalog.entry(file) == null) return Lang.t("File required");
            missing++;
        }
        return missing == 0 ? Lang.t("On device") : Lang.t("Download");
    }

    private void usePreset(String name, Set<String> files) {
        if (!selection.isEmpty() && !selection.equals(files)) {
            Ff6Menu.show(Ff6Menu.dialog(this).setTitle(name)
                    .setMessage(Lang.t("Replace your current mod choices?"))
                    .setPositiveButton(Lang.t("Use preset"), (d, which) -> save(files))
                    .setNegativeButton(android.R.string.cancel, null));
        } else {
            save(files);
        }
    }

    private boolean save(Set<String> next) {
        if (!store(next)) return false;
        details.setText("");
        show(page, false);
        return true;
    }

    /** save() without redrawing the page or clearing the message under it (after a delete,
     *  that message says what was deleted). */
    private boolean store(Set<String> next) {
        if (!ModsPrep.saveSelection(this, next)) {
            details.setText(Lang.t("Could not save your mod choices. Check available storage."));
            return false;
        }
        selection.clear();
        selection.addAll(next);
        return true;
    }

    private void refreshStatus() {
        int missing = 0;
        for (String file : selection) if (!installed.contains(AtmaCatalog.key(file))) missing++;
        int chosen = selection.size();
        String files = chosen == 1 ? Lang.t("1 mod file chosen") : Lang.f("%d mod files chosen", chosen);
        if (setup) status.setText(chosen == 0 ? Lang.t("Nothing changed yet: the original game")
                : missing == 0 ? files + ", " + Lang.t("all on this device.")
                : missing == chosen ? files + ". " + Lang.t(chosen == 1 ? "Play downloads it." : "Play downloads them.")
                : files + ". " + Lang.f("Play downloads the %d not on this device yet.", missing));
        else status.setText(selection.isEmpty() ? Lang.t("Original game")
                : Lang.f(chosen == 1 ? "%d file selected" : "%d files selected", chosen)
                + (busy || missing == 0 ? "" : " · " + Lang.f("%d to download", missing)));
        installButton.setEnabled(!busy && !selection.isEmpty());
        if (playButton != null) playButton.setEnabled(!busy);
        if (listButton != null) {
            if (!downloadedOnly) listButton.setText(missing == 0 ? Lang.t("To download")
                    : Lang.t("To download") + " (" + missing + ")");
            listButton.setEnabled(!busy);
        }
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
        if (request == REQ_MOD) {
            run(Lang.t("Importing mod…"), p -> {
                String name = documentName(uri);
                AtmaOrder.Item item = order.item(name);
                String filename = item == null ? name : item.file;
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    AtmaDownloads.save(this, filename, input, -1, Lang.f("Importing %s", filename), p);
                }
                return Lang.f("%s is on this device.", filename);
            }, () -> show(page, false));
        }
    }

    private String documentName(Uri uri) throws IOException {
        try (android.database.Cursor cursor = getContentResolver().query(uri,
                new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) return cursor.getString(0);
        }
        throw new IOException(Lang.t("Could not read the mod filename."));
    }

    private void loadCatalog() {
        try {
            catalog = AtmaCatalog.load(this);
        } catch (IOException e) {
            details.setText(Lang.t("Catalog") + " · " + e.getMessage());
        }
    }

    private void install(boolean play) {
        Set<String> files = new LinkedHashSet<>(selection);
        String game = getIntent().getStringExtra(EXTRA_GAME);
        run(Lang.t("Checking selected mods…"), p -> {
            ModInstall.run(this, game == null ? null : new File(game), files, p, update -> runOnUiThread(() -> {
                if (busy && !canceled) progress.show(update);
            }));
            return files.isEmpty() ? Lang.t("Original game ready.") : game == null
                    ? Lang.t("Files ready. Import your Steam folder to apply them.") : Lang.t("Mod setup ready.");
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
        run(initial, work, completed, null);
    }

    /** completed runs only after a success (may be null); finished after any outcome. */
    private void run(String initial, Work work, Runnable completed, Runnable finished) {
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
                if (canceled) throw new InterruptedIOException(Lang.t("Canceled."));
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
                details.setText(canceled ? Lang.t("Canceled. Completed files are still on this device.") : result);
                if (ok && !canceled) {
                    if (completed != null) completed.run();
                } else {
                    show(page, false);
                }
                if (finished != null) finished.run();
            });
        });
    }

    private void setBusy(boolean working) {
        busy = working;
        contents.setKeepScreenOn(working);
        if (!working) progress.hide();
        cancelButton.setVisibility(working ? View.VISIBLE : View.GONE);
        cancelButton.setEnabled(working);
        if (importButton != null) importButton.setEnabled(!working);
        refreshStatus();                                      // and the list button
    }

    private void cancel() {
        canceled = true;
        cancelButton.setEnabled(false);
        details.setText(Lang.t("Canceling…"));
    }

    @Override
    public void onBackPressed() {
        if (busy) cancel();
        else if (setup && step > 0) show(steps.get(--step), true);      // the previous group
        else super.onBackPressed();                                       // a setup's first group: back to the presets
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putString("section", page);
        state.putInt("step", step);
        super.onSaveInstanceState(state);
    }

    /** The whole screen like the launcher, the system bars a swipe away. */
    private void immersive() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController bars = getWindow().getInsetsController();
            if (bars == null) return;
            bars.hide(android.view.WindowInsets.Type.systemBars());
            bars.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) immersive();
    }

    @Override
    protected void onResume() {
        super.onResume();
        immersive();
    }

    @Override
    protected void onPause() {
        stopMusicPreview();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        canceled = true;
        closeMusicPreview(null);
        io.shutdown();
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
