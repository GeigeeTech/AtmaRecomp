package com.ff6recomp;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Save states: the game's own save slots, and copies of them the app keeps.
 *
 * FF6's save container (the game folder's userdata/data, and the same file in userdata/cloud) is
 * 147,280 bytes: a 0x70-byte header, six slots of 0x5210 bytes from 0x70 (Files 1-5, then
 * slot 5, the title's Continue), and each slot's save time (u64, Unix seconds) at 0x23F10 + 8i.
 * A slot is a checksum (+0, over the 0x5200 bytes after +0x10, so a slot can be moved to another
 * position as it is), then from +0x10 the SNES RAM from $1600, and the names (16 x 27 bytes of
 * UTF-8) at +0x1214. FF6.exe: 0x004EDF00 checks a slot, 0x004EE040 clears one, 0x004E7A40 saves
 * the live state into one, 0x004E68D0 loads one (docs/NOTES.md, 2026-12-01).
 *
 * A state the app keeps is one slot's 0x5210 bytes (states/state-&lt;unix time&gt;.ff6slot). Loading
 * any state puts it in the Continue slot (both container copies, after a backup) and the game
 * then starts with FF6_AUTOLOAD, which picks Continue at the title.
 */
final class SaveStates {
    static final int SLOT_SIZE = 0x5210, SLOTS_AT = 0x70, TIMES_AT = 0x23F10, CONTAINER_SIZE = 147280;
    /** The Continue slot holds the quicksave: 0x2400 bytes of state from +0x10 (names at +0x2414),
     *  a checksum over 0x6400 bytes, so 0x6410 bytes in all, reaching past the slot stride. */
    static final int CONTINUE = 5, CONTINUE_AT = SLOTS_AT + CONTINUE * SLOT_SIZE, CONTINUE_SIZE = 0x6410;
    /** The names are at +0x1214 in the Files written so far and at +0x2414 in Continue; which of
     *  the two the game uses where is not known yet, so the panel reads whichever is filled. */
    private static final int RAM = 0x10, NAMES = 0x1214, NAMES_CONTINUE = 0x2414, NAME_LEN = 27;
    private static final String[] ACTORS = {"Terra", "Locke", "Cyan", "Shadow", "Edgar", "Sabin", "Celes",
            "Strago", "Relm", "Setzer", "Mog", "Gau", "Gogo", "Umaro"};

    /** One party member as a save shows them. */
    static final class Member {
        String name;
        int actor, gfx, level, hp, maxHp, mp, maxMp, party, slot;
    }

    /** One save: a container slot (index 0-5) or a kept state (file). */
    static final class Save {
        final String title;
        final int slot;              // the container's slot, or -1 for a kept state
        final File file;             // a kept state, or null
        final byte[] data;
        final long savedAt;          // Unix seconds, 0 unknown
        final boolean empty;
        int gil, steps, seconds, map;
        final List<Member> party = new ArrayList<>();

        Save(String title, int slot, File file, byte[] data, long savedAt) {
            this.title = title;
            this.slot = slot;
            this.file = file;
            this.data = data;
            this.savedAt = savedAt;
            empty = !parse();
        }

        private int u8(int at) {
            return data[at] & 0xFF;
        }

        private int u16(int at) {
            return u8(at) | u8(at + 1) << 8;
        }

        private int ram(int snes) {
            return RAM + snes - 0x1600;
        }

        private boolean parse() {
            int names = NAMES;
            for (int i = 0; i < 16; i++) if (data[NAMES_CONTINUE + NAME_LEN * i] != 0) names = NAMES_CONTINUE;
            for (int i = 0; i < 16; i++) if (data[NAMES + NAME_LEN * i] != 0) names = NAMES;
            gil = u8(ram(0x1860)) | u8(ram(0x1861)) << 8 | u8(ram(0x1862)) << 16;
            seconds = u8(ram(0x1863)) * 3600 + u8(ram(0x1864)) * 60 + u8(ram(0x1865));
            steps = u8(ram(0x1866)) | u8(ram(0x1867)) << 8 | u8(ram(0x1868)) << 16;
            map = u16(ram(0x1F64)) & 0x1FF;
            for (int i = 0; i < 16; i++) {
                int r = ram(0x1600 + 37 * i), bits = u8(ram(0x1850 + i));
                if ((bits & 7) == 0 || u8(r + 8) == 0 || u8(r) == 0xFF) continue;
                Member m = new Member();
                m.actor = u8(r);
                m.gfx = u8(r + 1);
                m.level = u8(r + 8);
                m.hp = u16(r + 9);
                m.maxHp = u16(r + 11) & 0x3FFF;
                m.mp = u16(r + 13);
                m.maxMp = u16(r + 15) & 0x3FFF;
                m.party = bits & 7;
                m.slot = (bits >> 3) & 3;
                int at = names + NAME_LEN * i, n = 0;
                while (n < NAME_LEN && data[at + n] != 0) n++;
                m.name = new String(data, at, n, StandardCharsets.UTF_8);
                if (m.name.isEmpty()) m.name = m.actor < ACTORS.length ? ACTORS[m.actor] : "Guest";
                party.add(m);
            }
            party.sort((a, b) -> a.party != b.party ? a.party - b.party : a.slot - b.slot);
            return !party.isEmpty();
        }

        String time() {
            return String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
        }
    }

    // ---- the game's container ---------------------------------------------------------------

    static File container(String gameDir) {
        return new File(gameDir, "userdata/data");
    }

    private static File cloudContainer(String gameDir) {
        return new File(gameDir, "userdata/cloud/data");
    }

    /** Files 1-5 and Continue, newest container copy; empty when there is none yet. */
    static List<Save> gameSaves(String gameDir) {
        List<Save> list = new ArrayList<>();
        byte[] c = readContainer(gameDir);
        if (c == null) return list;
        for (int i = 0; i < 6; i++) {
            byte[] slot = Arrays.copyOfRange(c, SLOTS_AT + i * SLOT_SIZE, SLOTS_AT + (i + 1) * SLOT_SIZE);
            list.add(new Save(i == CONTINUE ? "Continue" : "File " + (i + 1), i, null, slot, u64(c, TIMES_AT + 8 * i)));
        }
        return list;
    }

    /** The newer of the two container copies (the game compares their times too), or null. */
    static byte[] readContainer(String gameDir) {
        if (gameDir == null) return null;
        File a = container(gameDir), b = cloudContainer(gameDir);
        File pick = a.isFile() && (!b.isFile() || a.lastModified() >= b.lastModified()) ? a : b;
        try {
            byte[] c = Files.readAllBytes(pick.toPath());
            return c.length == CONTAINER_SIZE ? c : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The save the main menu shows: the newest non-empty one, game or kept. */
    static Save latest(Context ctx, String gameDir) {
        Save best = null;
        List<Save> all = new ArrayList<>(gameSaves(gameDir));
        all.addAll(kept(ctx));
        for (Save s : all) if (!s.empty && (best == null || s.savedAt > best.savedAt)) best = s;
        return best;
    }

    // ---- states the app keeps -----------------------------------------------------------------

    static File dir(Context ctx) {
        File d = new File(ctx.getExternalFilesDir(null), "states");
        d.mkdirs();
        return d;
    }

    static List<Save> kept(Context ctx) {
        List<Save> list = new ArrayList<>();
        File[] files = dir(ctx).listFiles((d, n) -> n.startsWith("state-") && n.endsWith(".ff6slot"));
        if (files == null) return list;
        for (File f : files) {
            try {
                byte[] data = Files.readAllBytes(f.toPath());
                if (data.length != SLOT_SIZE) continue;
                long t = Long.parseLong(f.getName().substring(6, f.getName().length() - 8));
                list.add(new Save("Save state", -1, f, data, t));
            } catch (IOException | NumberFormatException e) {
                // not one of ours
            }
        }
        list.sort((a, b) -> Long.compare(b.savedAt, a.savedAt));
        return list;
    }

    /** Keep the container's Continue slot (just written by the game) as a new state. */
    static Save keepContinue(Context ctx, String gameDir) throws IOException {
        byte[] c = readContainer(gameDir);
        if (c == null) throw new IOException("The game's save file is not readable.");
        byte[] slot = Arrays.copyOfRange(c, SLOTS_AT + CONTINUE * SLOT_SIZE, SLOTS_AT + (CONTINUE + 1) * SLOT_SIZE);
        long now = System.currentTimeMillis() / 1000;
        File f = new File(dir(ctx), "state-" + now + ".ff6slot");
        Files.write(f.toPath(), slot);
        Save s = new Save("Save state", -1, f, slot, now);
        if (s.empty) {
            f.delete();
            throw new IOException("The save came out empty.");
        }
        return s;
    }

    /** How the game is told which save to load at its title (FF6_AUTOLOAD, src/hle/ff6_sdl2.c):
     *  "c" Continue, "1"-"5" a File through Load Game. A kept state goes into Continue first. */
    static String autoload(Save save) {
        return (save.slot >= 0 && save.slot < CONTINUE ? String.valueOf(save.slot + 1) : "c") + ":" + save.seconds;
    }

    /** Put a kept state (a copy of a Continue slot) back in the Continue slot of both container
     *  copies, after backing them up. The game's own slots are loaded where they are. */
    static void loadIntoContinue(Context ctx, String gameDir, Save save) throws IOException {
        if (save.empty) throw new IOException("That save is empty.");
        if (save.slot >= 0) return;                              // the game loads it from its own slot
        byte[] c = readContainer(gameDir);
        if (c == null) throw new IOException("The game has no save file yet. Save once in the game first.");
        File backups = new File(dir(ctx), "backups");
        backups.mkdirs();
        Files.write(new File(backups, "data-" + System.currentTimeMillis() / 1000 + ".bin").toPath(), c);
        File[] old = backups.listFiles();
        if (old != null && old.length > 10) {
            Arrays.sort(old, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < old.length - 10; i++) old[i].delete();
        }
        System.arraycopy(save.data, 0, c, SLOTS_AT + CONTINUE * SLOT_SIZE, SLOT_SIZE);
        long now = System.currentTimeMillis() / 1000;
        for (int i = 0; i < 8; i++) c[TIMES_AT + 8 * CONTINUE + i] = (byte) (now >>> (8 * i));
        for (File target : new File[] {container(gameDir), cloudContainer(gameDir)}) {
            if (!target.getParentFile().isDirectory()) continue;
            File tmp = new File(target.getParentFile(), ".ff6recomp-" + target.getName() + ".tmp");
            Files.write(tmp.toPath(), c);
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
    }

    private static long u64(byte[] b, int at) {
        long v = 0;
        for (int i = 7; i >= 0; i--) v = v << 8 | (b[at + i] & 0xFF);
        return v;
    }

    static long modified(String gameDir) {
        return gameDir == null ? 0 : Math.max(container(gameDir).lastModified(), cloudContainer(gameDir).lastModified());
    }
}
