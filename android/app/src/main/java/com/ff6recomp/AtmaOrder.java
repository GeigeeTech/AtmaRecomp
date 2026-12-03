package com.ff6recomp;

import android.content.Context;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How Atma Weapon's installer stages each catalog file (assets/atma_mods.tsv, read from its MSI):
 * the name it gets in Mods/, which sets the extraction order (Mods/*.7z in name order, later ones
 * overwrite earlier ones), and the installer option that selects it ("$titlescreen -eq ADVANCE").
 * Files of one option variable are alternatives (one title screen, one track per song); files of
 * the same option and value belong together (Celes restoration: a ROM patch and an exe patch).
 */
final class AtmaOrder {
    static final class Item {
        final String file, staged, var;
        final Set<String> values = new LinkedHashSet<>();

        Item(String file, String staged, String var) {
            this.file = file;
            this.staged = staged;
            this.var = var;
        }
    }

    static final class Option {
        final String section, key, title;
        final Map<String, String> choices = new LinkedHashMap<>();

        Option(String section, String key, String title) {
            this.section = section;
            this.key = key;
            this.title = title;
        }
    }

    private static final Pattern COND = Pattern.compile("\\$(\\w+)\\s+-eq\\s+\"([^\"]*)\"");
    private static AtmaOrder cached;
    private final Map<String, Item> byFile = new LinkedHashMap<>();
    final Map<String, Option> options = new LinkedHashMap<>();

    static synchronized AtmaOrder get(Context c) {
        if (cached != null) return cached;
        AtmaOrder o = new AtmaOrder();
        for (String[] f : AtmaPresets.read(c, "atma_mods.tsv")) {
            if (f.length < 3 || !ModsPrep.supported(f[0])) continue;
            String[] conditions = f[2].trim().split("\\s+-or\\s+");
            Matcher m = COND.matcher(conditions[0]);
            if (!m.matches()) continue;
            String var = group(key(m.group(1)));
            Item item = new Item(f[0], f[1], var);
            for (String condition : conditions) {
                m = COND.matcher(condition);
                if (m.matches() && group(key(m.group(1))).equals(var)) {
                    item.values.add(value(key(m.group(1)), m.group(2)));
                }
            }
            o.byFile.put(key(item.file), item);
        }
        for (String[] f : AtmaPresets.read(c, "atma_options.tsv")) {
            if (f.length < 5) continue;
            o.options.computeIfAbsent(f[1], k -> new Option(f[0], k, f[2])).choices.put(f[3], f[4]);
        }
        cached = o;
        return o;
    }

    Item item(String file) {
        return byFile.get(AtmaCatalog.key(file));
    }

    List<String> files(String var, String value) {
        List<String> files = new ArrayList<>();
        for (Item i : byFile.values()) {
            if (i.var.equals(var) && (value == null || i.values.stream().anyMatch(value::equalsIgnoreCase)))
                files.add(i.file);
        }
        return files;
    }

    Set<String> preset(Map<String, String> choices) {
        Set<String> result = new LinkedHashSet<>();
        for (Map.Entry<String, String> choice : choices.entrySet()) {
            String var = choice.getKey(), value = choice.getValue();
            if (group(var).equals(var) || value.equalsIgnoreCase("YES"))
                result.addAll(files(group(var), value(var, value)));
        }
        return result;
    }

    /** A preset's choices as the options list names them (grouped options, such as the Kefka
     *  battle sprites, under their group with the value that picks them). */
    Map<String, String> normalize(Map<String, String> choices) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, String> choice : choices.entrySet()) {
            String var = choice.getKey(), value = choice.getValue();
            if (group(var).equals(var)) result.put(var, value);
            else if (value.equalsIgnoreCase("YES")) result.put(group(var), value(var, value));
        }
        return result;
    }

    /** The choice each option has in a selection of files (the largest one whose files are all in
     *  it, as the Mods screen shows it); options left at the original game are not listed. */
    Map<String, String> current(Set<String> selection) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Option o : options.values()) {
            String best = null;
            int size = 0;
            for (String value : o.choices.keySet()) {
                List<String> files = files(o.key, value);
                if (!files.isEmpty() && files.size() > size && selection.containsAll(files)) {
                    best = value;
                    size = files.size();
                }
            }
            if (best != null) result.put(o.key, best);
        }
        return result;
    }

    /** The option's choice that installs nothing: the original game's (null if it has none). */
    String original(String option) {
        Option o = options.get(option);
        if (o == null) return null;
        for (String value : o.choices.keySet()) if (files(option, value).isEmpty()) return value;
        return null;
    }

    void select(Set<String> selection, String var, String value) {
        selection.removeAll(files(var, null));
        selection.addAll(files(var, value));
    }

    private static String group(String var) {
        switch (var) {
            case "mobs_altkefka_gran":
            case "mobs_altkefka_bx":
            case "mobs_altkefka_pr": return "kefka_battle";
            case "difficultymod":
            case "nightmare_edition": return "difficulty";
            default: return var;
        }
    }

    private static String value(String var, String value) {
        switch (var) {
            case "mobs_altkefka_gran": return "GRAN";
            case "mobs_altkefka_bx": return "BX";
            case "mobs_altkefka_pr": return "PR";
            case "difficultymod": return "DIFFICULTY";
            case "nightmare_edition": return "NIGHTMARE";
            default: return value;
        }
    }

    static String key(String file) {
        return file.toLowerCase(Locale.ROOT);
    }

    /** The name a file is extracted under on Windows: its place in the mod order. */
    String staged(String file) {
        Item i = item(file);
        return i != null ? i.staged : file;
    }
}
