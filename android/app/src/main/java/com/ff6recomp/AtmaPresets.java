package com.ff6recomp;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Atma Weapon's presets and its music names, read from its installer (never run):
 * - assets/atma_presets.tsv: what the installer's "Remastered" and "Classic (SNES)" buttons set,
 *   as option values ("spriteset" = "BRAVESTEEL") plus one archive per song ("bgm_s005" =
 *   "s005_KVG.7z", or "Default" for the game's own track). "Create Your Own" starts from nothing.
 * - assets/atma_music.tsv: FF6ModManager's title for each song (sNNN.akb) and its description of
 *   each arrangement named in the archives (s005_KVG.7z: "KVG's NOS mod").
 * Options map to files through AtmaOrder (atma_mods.tsv: each file's option and value).
 */
final class AtmaPresets {
    static final String DEFAULT = "Default";

    /** preset -> option -> value, in the installer's order */
    final Map<String, Map<String, String>> presets = new LinkedHashMap<>();
    /** song ("s005") -> title ("" when FF6ModManager has none) */
    final Map<String, String> songs = new TreeMap<>();
    private final Map<String, String> labels = new LinkedHashMap<>();
    private static AtmaPresets cached;

    static synchronized AtmaPresets get(Context c) {
        if (cached != null) return cached;
        AtmaPresets p = new AtmaPresets();
        for (String[] f : read(c, "atma_presets.tsv")) {
            if (f.length < 3) continue;
            Map<String, String> m = p.presets.get(f[0]);
            if (m == null) p.presets.put(f[0], m = new LinkedHashMap<>());
            m.put(f[1].toLowerCase(Locale.ROOT), f[2]);
        }
        for (String[] f : read(c, "atma_music.tsv")) {
            if (f.length >= 3 && f[0].equals("label")) p.labels.put(f[1], f[2]);
            else if (f.length >= 1 && f[0].matches("s\\d{3}")) p.songs.put(f[0], f.length > 1 ? f[1] : "");
        }
        cached = p;
        return p;
    }

    private static List<String[]> read(Context c, String asset) {
        List<String[]> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open(asset), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                if (line.startsWith("#") || line.isEmpty()) continue;
                out.add(line.split("\t", -1));
            }
        } catch (Exception ignored) {
            // without the table: no presets, songs by number only
        }
        return out;
    }

    /** "Song 5 · Awakening" style title for sNNN. */
    String title(String song) {
        String t = songs.get(song);
        return t == null || t.isEmpty() ? "Song " + song : t;
    }

    /** s005_KVG.7z -> "KVG's NOS mod"; unknown arrangements keep their own name. */
    String arrangement(String archive) {
        String a = archive.replaceFirst("(?i)^s\\d{3}_", "").replaceFirst("(?i)\\.7z$", "");
        for (Map.Entry<String, String> e : labels.entrySet())
            if (a.equalsIgnoreCase(e.getKey())) return e.getValue();
        return a.replace('_', ' ');
    }
}
