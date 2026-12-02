package com.ff6recomp;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** Names read from the player's pinned 2015 FF6 executable. */
final class CompanionData {
    // English entries of the game's 13-language text tables (file offsets in the pinned FF6.exe)
    private static final int ITEM_TEXT = 0xC9D3C1;          // items, Bushido, spells, espers, Blitzes...
    private static final int LOCATION_TEXT = 0xD8F8B2;
    private static final int MONSTER_TEXT = 0xCC29F3;       // by monster ID ($33A8 in battle)
    private static final int KEY_ITEM_TEXT = 0xD38E7A;      // key items, Cider to Master's Crown
    private static final int COMMAND_TEXT = 0xCBF701;       // battle commands by SNES ID: Attack, Items...
    private static final int LANGUAGES = 13;
    private static final int ESPER_TEXT_INDEX = 336;

    private String[] names = new String[0];
    private String[] places = new String[0];
    private String[] monsters = new String[0];
    private String[] keyItems = new String[0];
    private String[] commands = new String[0];

    static CompanionData load(String gameDir) {
        CompanionData data = new CompanionData();
        if (gameDir == null || gameDir.isEmpty()) return data;
        try (RandomAccessFile exe = new RandomAccessFile(new File(gameDir, "FF6.exe"), "r")) {
            data.names = names(exe, ITEM_TEXT, 0x18000, 390);
            data.places = names(exe, LOCATION_TEXT, 0x26000, 416);
            data.monsters = names(exe, MONSTER_TEXT, 0x40000, 420);
            data.keyItems = names(exe, KEY_ITEM_TEXT, 0x2000, 19);
            data.commands = names(exe, COMMAND_TEXT, 0x2000, 0x1E);
        } catch (IOException ignored) {
            // Keep the numeric labels when the executable cannot be read.
        }
        return data;
    }

    private static String[] names(RandomAccessFile file, int offset, int bytes, int count)
            throws IOException {
        file.seek(offset);
        byte[] block = new byte[bytes];
        file.readFully(block);
        String[] result = new String[count];
        int start = 0, record = 0;
        for (int i = 0; i + 2 < block.length && record / LANGUAGES < count; i++) {
            if (block[i] != 0 || (block[i + 1] & 0xff) != 0xc8 || (block[i + 2] & 0xff) != 0xb5) {
                continue;
            }
            if (record % LANGUAGES == 0 && i - start <= 90) {
                String value = new String(block, start, i - start, StandardCharsets.UTF_8)
                        .replaceFirst("^[\\u0000-\\u001f\\u022c\\u022e]+", "")   // key items' style marker
                        .replace('\r', ' ').replace('\n', ' ').trim().replaceAll(" +", " ");
                if (value.codePoints().noneMatch(c -> Character.isISOControl(c) || c == 0xfffd)) {
                    result[record / LANGUAGES] = value;
                }
            }
            record++;
            i += 2;
            start = i + 1;
        }
        return result;
    }

    private static String at(String[] table, int id, String fallback) {
        if (id >= 0 && id < table.length && table[id] != null && !table[id].isEmpty()) return table[id];
        return fallback;
    }

    String item(int id) {
        return id < 0 || id == 255 ? "—" : id < 271 ? at(names, id, "Item " + id) : "Item " + id;
    }

    String esper(int id) {
        if (id == 255) return "—";
        return id >= 0 && id <= 30 ? at(names, ESPER_TEXT_INDEX + id, "Esper " + id) : "Esper " + id;
    }

    String monster(int id) {
        return at(monsters, id, "Monster " + id);
    }

    String command(int id) {
        return at(commands, id, "Command " + id);
    }

    /** The game names the commands it shows; an unnamed one (0x1E) is hidden in its list too. */
    boolean hasCommand(int id) {
        return commands.length == 0 || (id >= 0 && id < commands.length && commands[id] != null && !commands[id].isEmpty());
    }

    String keyItem(int index) {
        return at(keyItems, index, "Key item " + (index + 1));
    }

    String place(int id) {
        if (id == 0) return "World of Balance";
        if (id == 1) return "World of Ruin";
        return at(places, id, "Area " + id);
    }

}
