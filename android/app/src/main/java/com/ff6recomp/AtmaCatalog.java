package com.ff6recomp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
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

        /** What Atma Weapon does with this file. */
        String kind() {
            String f = file.toLowerCase();
            if (section.equalsIgnoreCase("Tools")) return f.endsWith(".py") ? "script (PC tool)" : "PC tool";
            if (f.endsWith(".7z") || f.endsWith(".zip")) return "mod archive";
            if (f.endsWith(".ips")) {
                if (f.startsWith("ffvilauncher")) return "launcher patch";
                return f.contains(".exe") ? "exe code patch" : "ROM data patch";     // rom.bin = the embedded GBA ROM
            }
            if (f.endsWith(".dif")) return "exe code patch";
            if (f.endsWith(".py")) return "script";
            if (f.endsWith(".exe")) return "tool";
            return "file";
        }
    }

    final Map<String, List<Entry>> sections = new LinkedHashMap<>();

    static AtmaCatalog parse(Reader reader) throws IOException {
        AtmaCatalog cat = new AtmaCatalog();
        List<Entry> cur = null;
        String section = "";
        BufferedReader br = new BufferedReader(reader);
        for (String line; (line = br.readLine()) != null; ) {
            line = line.replace("﻿", "").trim();
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue;
            if (line.startsWith("[") && line.endsWith("]")) {
                cur = new ArrayList<>();
                section = line.substring(1, line.length() - 1).trim();
                cat.sections.put(section, cur);
                continue;
            }
            int eq = line.indexOf('=');
            if (eq > 0 && cur != null)
                cur.add(new Entry(section, line.substring(0, eq).trim(), line.substring(eq + 1).trim()));
        }
        return cat;
    }

    int fileCount() {
        int n = 0;
        for (List<Entry> l : sections.values()) n += l.size();
        return n;
    }
}
