package com.ff6recomp;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Atma Weapon's mod catalog: its URLs.ini, one [Category] per section and one
 * "file name = download URL" line per mod, patch or tool. Parsed as data only; nothing in it
 * is executed. (How each kind is applied, from Atma Weapon's MSI: docs/NOTES.md, 2026-11-30.)
 */
final class AtmaCatalog {
    static final class Entry {
        final String section, file, url;

        Entry(String section, String file, String url) {
            this.section = section;
            this.file = file;
            this.url = url;
        }

        boolean playable() {
            return !section.equalsIgnoreCase("Tools") && !section.equalsIgnoreCase("ReShade Presets")
                    && ModsPrep.supported(file);
        }
    }

    private final Map<String, Entry> byFile = new LinkedHashMap<>();

    static String key(String name) {
        String lower = AtmaOrder.key(name);
        switch (lower) {
            case "font_text_bamethyst38_bookantiqua.7z": return "font_bookant.7z";
            case "sprsinlock_bsmerchant.7z": return "sprsinlocke_bsmerchant.7z";
            case "s002_spooniest_snes_titlescreenclassic.7z": return "s002_alt_titlescreenclassic.7z";
            case "s025_kvg_ffmedley-veldt.7z": return "s025_alt_kvg_ffmedley_veldt.7z";
            case "s036_sh1nra358_statusd-battletheme.7z": return "s036_alt_statusd-battletheme_sh1nra358.7z";
            default: return lower;
        }
    }

    /** Atma Weapon 2026's catalog, which ships with the app (assets/atma/URLs.ini: download links
     *  only). Catalogs imported by earlier versions are removed: the app's own copy is the one used. */
    static AtmaCatalog load(Context c) throws IOException {
        for (File old : new File[] {new File(c.getFilesDir(), "URLs.ini"), new File(c.getFilesDir(), "atma/URLs.ini"),
                new File(ModsPrep.root(c), "URLs.ini")}) {
            if (old.isFile()) old.delete();
        }
        try (InputStream in = c.getAssets().open(BUNDLED)) {
            return parse(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    static final String BUNDLED = "atma/URLs.ini";

    static AtmaCatalog parse(Reader reader) throws IOException {
        AtmaCatalog cat = new AtmaCatalog();
        String section = "";
        BufferedReader br = new BufferedReader(reader);
        for (String line; (line = br.readLine()) != null; ) {
            line = line.replace("\uFEFF", "").trim();
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue;
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).trim();
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0 || section.isEmpty()) continue;
            Entry entry = new Entry(section, line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            if (entry.playable() && entry.url.regionMatches(true, 0, "https://", 0, 8)) {
                cat.byFile.put(key(entry.file), entry);
            }
        }
        return cat;
    }

    List<Entry> entries() {
        return new ArrayList<>(byFile.values());
    }

    Entry entry(String file) {
        return byFile.get(key(file));
    }
}
