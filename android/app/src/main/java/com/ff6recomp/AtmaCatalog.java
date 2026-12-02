package com.ff6recomp;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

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

    /** The player's imported catalog when there is one (a newer release), otherwise the Atma Weapon
     *  2026 catalog that ships with the app (assets/atma/URLs.ini: download links only). */
    static AtmaCatalog load(Context c) throws IOException {
        File local = new File(c.getFilesDir(), "URLs.ini");
        if (!local.isFile()) local = new File(c.getFilesDir(), "atma/URLs.ini"); // prior APKs
        if (!local.isFile()) local = new File(ModsPrep.root(c), "URLs.ini");
        try (InputStream in = local.isFile() ? Files.newInputStream(local.toPath()) : c.getAssets().open(BUNDLED)) {
            return parse(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    static final String BUNDLED = "atma/URLs.ini";

    /** Import the catalog and preview images available in the selected release file. */
    static String install(Context c, InputStream in, AtmaPreviews previews, ModsPrep.Progress progress) throws IOException {
        if (in == null) throw new IOException("Could not open that document.");
        File input = File.createTempFile("atma-import-", ".tmp", c.getCacheDir());
        File ini = File.createTempFile("atma-catalog-", ".tmp", c.getFilesDir());
        try {
            AtmaDownloads.copy(in, input, 192L << 20, count -> progress.check());
            byte[] magic = new byte[4];
            try (InputStream header = Files.newInputStream(input.toPath())) {
                for (int i = 0; i < magic.length; i++) magic[i] = (byte) header.read();
            }
            if ((magic[0] == 'M' && magic[1] == 'Z')
                    || java.util.Arrays.equals(magic, new byte[] {(byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0})) {
                previews.install(input, progress);
                return "Visual previews ready.";
            }
            if (java.util.Arrays.equals(magic, new byte[] {'P', 'K', 3, 4})) {
                try (ZipFile archive = new ZipFile(input)) {
                    ZipEntry links = null, installer = null;
                    for (Enumeration<? extends ZipEntry> entries = archive.entries(); entries.hasMoreElements(); ) {
                        ZipEntry candidate = entries.nextElement();
                        String path = candidate.getName().replace('\\', '/');
                        if (candidate.isDirectory()) continue;
                        String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                        if (name.equals("urls.ini") || name.equals("url.ini")) links = candidate;
                        if (name.replace('_', ' ').matches("atma weapon(?: .*)?\\.(exe|msi)")) installer = candidate;
                    }
                    if (links == null && installer == null) throw new IOException("This ZIP has no Atma catalog or installer.");
                    if (links != null) {
                        try (InputStream contents = archive.getInputStream(links)) {
                            AtmaDownloads.copy(contents, ini, 1 << 20, count -> progress.check());
                        }
                        saveCatalog(c, ini, progress);
                    }
                    if (installer == null) return "Catalog ready.";
                    File setup = File.createTempFile("atma-installer-", ".tmp", c.getCacheDir());
                    try (InputStream contents = archive.getInputStream(installer)) {
                        AtmaDownloads.copy(contents, setup, AtmaPreviews.MAX_INSTALLER_SIZE, count -> progress.check());
                        previews.install(setup, progress);
                    } catch (IOException error) {
                        progress.check();
                        if (links == null) throw error;
                        return "Catalog ready. " + error.getMessage();
                    } finally {
                        setup.delete();
                    }
                    return links == null ? "Visual previews ready." : "Catalog and visual previews ready.";
                }
            }
            if (input.length() > (1 << 20)) throw new IOException("Choose the Atma Weapon release ZIP, installer, or URLs.ini.");
            saveCatalog(c, input, progress);
            return "Catalog ready.";
        } finally {
            input.delete();
            ini.delete();
        }
    }

    private static void saveCatalog(Context c, File ini, ModsPrep.Progress progress) throws IOException {
        try (Reader source = Files.newBufferedReader(ini.toPath(), StandardCharsets.UTF_8)) {
            if (parse(source).entries().isEmpty()) throw new IOException("No playable mod links found in this catalog.");
        }
        progress.check();
        File temp = File.createTempFile("atma-links-", ".tmp", c.getFilesDir());
        try {
            Files.copy(ini.toPath(), temp.toPath(), StandardCopyOption.REPLACE_EXISTING);
            Files.move(temp.toPath(), new File(c.getFilesDir(), "URLs.ini").toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            temp.delete();
        }
    }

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
