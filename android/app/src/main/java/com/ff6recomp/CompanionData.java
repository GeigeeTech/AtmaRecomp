package com.ff6recomp;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** Names read from the player's pinned 2015 FF6 executable, in the game's language. */
final class CompanionData {
    // English entries of the game's 13-language text tables (file offsets in the pinned FF6.exe)
    private static final int ITEM_TEXT = 0xC9D3C1;          // items, Bushido, spells, espers, Blitzes...
    private static final int LOCATION_TEXT = 0xD8F8B2;
    private static final int MONSTER_TEXT = 0xCC29F3;       // by monster ID ($33A8 in battle)
    private static final int KEY_ITEM_TEXT = 0xD38E7A;      // key items, Cider to Master's Crown
    private static final int COMMAND_TEXT = 0xCBF701;       // battle commands by SNES ID: Attack, Items...
    private static final int LANGUAGES = 13;
    private static final int ENGLISH = 1;
    /** Japanese (slot 0) comes before an entry's English record: read from this much earlier. */
    private static final int BEFORE = 1024;
    private static final int ESPER_TEXT_INDEX = 336;
    private static final Pattern STYLE_MARKER = Pattern.compile("^[\\u0000-\\u001f\\u022c\\u022e]+");
    private static final Pattern SPACES = Pattern.compile(" +");

    /** The text slot the names are in (GameSettings.LANGUAGE). */
    final int language;
    private String[] names = new String[0];
    private String[] places = new String[0];
    private String[] monsters = new String[0];
    private String[] keyItems = new String[0];
    private String[] commands = new String[0];

    CompanionData() {
        this(ENGLISH);
    }

    private CompanionData(int language) {
        this.language = language;
    }

    static CompanionData load(String gameDir) {
        return load(gameDir, ENGLISH);
    }

    /** The names in one of the game's languages; a name it leaves empty stays English. */
    static CompanionData load(String gameDir, int language) {
        return load(gameDir, language, false);
    }

    /** The drop picker needs only the item names, even when no companion is running. */
    static CompanionData loadItems(String gameDir, int language) {
        return load(gameDir, language, true);
    }

    private static CompanionData load(String gameDir, int language, boolean itemsOnly) {
        CompanionData data = new CompanionData(language);
        if (gameDir == null || gameDir.isEmpty()) return data;
        try (RandomAccessFile exe = new RandomAccessFile(new File(gameDir, "FF6.exe"), "r")) {
            data.names = names(exe, ITEM_TEXT, 0x18000, itemsOnly ? 271 : 390, language);
            if (itemsOnly) return data;
            data.places = names(exe, LOCATION_TEXT, 0x26000, 432, language);
            data.monsters = names(exe, MONSTER_TEXT, 0x40000, 420, language);
            data.keyItems = names(exe, KEY_ITEM_TEXT, 0x2000, 19, language);
            data.commands = names(exe, COMMAND_TEXT, 0x2000, 0x1E, language);
        } catch (IOException ignored) {
            // Keep the numeric labels when the executable cannot be read.
        }
        return data;
    }

    private static String[] names(RandomAccessFile file, int offset, int bytes, int count, int language)
            throws IOException {
        String[] english = names(file, offset, bytes, count, ENGLISH, null);
        if (language == ENGLISH || language < 0 || language >= LANGUAGES) return english;
        return names(file, offset, bytes, count, language, english);
    }

    /**
     * Each entry is 13 records split by 00 C8 B5, in the game's order: Japanese, English, (empty),
     * German ... Brazilian Portuguese. The table offsets are entry 0's English record, so from there
     * a language's record of entry n is 13n + language - 1; Japanese is the one before English.
     */
    private static String[] names(RandomAccessFile file, int offset, int bytes, int count, int language,
                                  String[] fallback) throws IOException {
        int before = language == 0 ? BEFORE : 0;
        file.seek(offset - before);
        byte[] block = new byte[bytes + before];
        file.readFully(block);
        String[] result = new String[count];
        int start = before, record = 0, wanted = language - ENGLISH;
        if (language == 0) {                        // start at entry 0's Japanese record
            int p = before - 4;
            while (p >= 0 && !split(block, p)) p--;
            if (p < 0) return fallback != null ? fallback : result;
            start = p + 3;
            record = -1;
        }
        for (int i = start; i + 2 < block.length && (record - wanted) / LANGUAGES < count; i++) {
            if (!split(block, i)) continue;
            int entry = (record - wanted) / LANGUAGES;
            if (record >= wanted && (record - wanted) % LANGUAGES == 0 && i - start <= 120) {
                String raw = new String(block, start, i - start, StandardCharsets.UTF_8);
                String value = STYLE_MARKER.matcher(raw).replaceFirst("").replace('\r', ' ').replace('\n', ' ').trim();
                if (value.contains("  ")) value = SPACES.matcher(value).replaceAll(" ");
                if (value.codePoints().noneMatch(c -> Character.isISOControl(c) || c == 0xfffd)) {
                    result[entry] = value;
                }
            }
            record++;
            i += 2;
            start = i + 1;
        }
        for (int n = 0; fallback != null && n < count; n++) {
            if (result[n] == null || result[n].isEmpty()) result[n] = fallback[n];
        }
        return result;
    }

    private static boolean split(byte[] b, int i) {
        return b[i] == 0 && (b[i + 1] & 0xff) == 0xc8 && (b[i + 2] & 0xff) == 0xb5;
    }

    private static String at(String[] table, int id, String fallback) {
        if (id >= 0 && id < table.length && table[id] != null && !table[id].isEmpty()) return table[id];
        return fallback;
    }

    String item(int id) {
        if (id < 0 || id == 255) return "—";
        if (id < 271 && id < names.length && names[id] != null && !names[id].isEmpty()) return names[id];
        return Lang.f("Item %d", id);
    }

    String esper(int id) {
        if (id == 255) return "—";
        return id >= 0 && id <= 30 ? at(names, ESPER_TEXT_INDEX + id, Lang.f("Esper %d", id)) : Lang.f("Esper %d", id);
    }

    String monster(int id) {
        return at(monsters, id, Lang.f("Monster %d", id));
    }

    String command(int id) {
        return at(commands, id, Lang.f("Command %d", id));
    }

    /** The game names the commands it shows; an unnamed one (0x1E) is hidden in its list too. */
    boolean hasCommand(int id) {
        return commands.length == 0 || (id >= 0 && id < commands.length && commands[id] != null && !commands[id].isEmpty());
    }

    String keyItem(int index) {
        return at(keyItems, index, Lang.f("Key item %d", index + 1));
    }

    String place(int id) {
        if (id == 0) return Lang.t("World of Balance");
        if (id == 1) return Lang.t("World of Ruin");
        return at(places, id, Lang.f("Area %d", id));
    }

}
