package com.ff6recomp;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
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
        final String file, staged, var, value;

        Item(String file, String staged, String var, String value) {
            this.file = file;
            this.staged = staged;
            this.var = var;
            this.value = value;
        }
    }

    private static final Pattern COND = Pattern.compile("^\\$(\\w+)\\s+-eq\\s+\"([^\"]*)\"$");
    private static AtmaOrder cached;
    private final Map<String, Item> byFile = new HashMap<>();

    static synchronized AtmaOrder get(Context c) {
        if (cached != null) return cached;
        AtmaOrder o = new AtmaOrder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("atma_mods.tsv"), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                if (line.startsWith("#") || line.isEmpty()) continue;
                String[] f = line.split("\t", -1);
                if (f.length < 3) continue;
                Matcher m = COND.matcher(f[2].trim());
                String var = m.matches() ? m.group(1).toLowerCase(Locale.ROOT) : null, value = m.matches() ? m.group(2) : null;
                o.byFile.put(f[0].toLowerCase(Locale.ROOT), new Item(f[0], f[1], var, value));
            }
        } catch (Exception ignored) {
            // without the table, files keep their own names and no option grouping
        }
        cached = o;
        return o;
    }

    Item item(String file) {
        return byFile.get(file.toLowerCase(Locale.ROOT));
    }

    /** Every catalog file the installer can stage, with its option. */
    java.util.Collection<Item> items() {
        return byFile.values();
    }

    /** The name a file is extracted under on Windows: its place in the mod order. */
    String staged(String file) {
        Item i = item(file);
        return i != null ? i.staged : file;
    }
}
