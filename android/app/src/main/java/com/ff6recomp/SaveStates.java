package com.ff6recomp;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.CRC32;

/**
 * Save states: the game's own save slots, and copies of them the app keeps.
 *
 * userdata/data and userdata/cloud/data hold the same container format. Five 0x5210-byte File
 * slots start at 0x70, followed by the 0x6410-byte Continue quicksave. Each slot has a CRC32 at
 * +0 covering its payload from +0x10, and a Unix timestamp in the table at 0x23F10.
 * The container has its own CRC32 covering 0x10 to the end with the CRC field at 0x60 zeroed.
 * FF6.exe checks these in 0x004EDF00 (File), 0x004EDF60 (Continue) and the container reader.
 * A kept state is a copy of Continue, which the launcher can restore before starting the game.
 * The autosave (src/host/ff6_companion.c) is one more copy of that kind, which the game replaces
 * while it runs; it loads through the title's Continue without touching the player's quicksave.
 */
final class SaveStates {
    private static final int FILE_SIZE = 0x5210, SLOTS_AT = 0x70, CONTAINER_SIZE = 0x23F50;
    private static final int CONTINUE = 5, CONTINUE_SIZE = 0x6410;
    private static final String AUTOSAVE = "autosave.ff6slot";
    private static final int TIMES_AT = 0x23F10, REVISION_AT = 0x44, CONTAINER_CRC_AT = 0x60;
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
            empty = !validSlot(data) || !parse();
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
            int names = slot < 0 || slot == CONTINUE ? NAMES_CONTINUE : NAMES;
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
                if (m.name.isEmpty()) m.name = m.actor < ACTORS.length ? ACTORS[m.actor] : Lang.t("Guest");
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
        for (int i = 0; i <= CONTINUE; i++) list.add(gameSave(c, i));
        return list;
    }

    private static Save gameSave(byte[] container, int slot) {
        return new Save(slot == CONTINUE ? Lang.t("Continue") : Lang.f("File %d", slot + 1), slot, null,
                slotBytes(container, slot), readLE(container, TIMES_AT + 8 * slot, 8));
    }

    private static byte[] slotBytes(byte[] container, int slot) {
        int at = SLOTS_AT + slot * FILE_SIZE;
        return Arrays.copyOfRange(container, at, at + (slot == CONTINUE ? CONTINUE_SIZE : FILE_SIZE));
    }

    /** The latest valid container copy. A local write can be in progress while the game runs. */
    static byte[] readContainer(String gameDir) {
        if (gameDir == null) return null;
        File local = container(gameDir), cloud = cloudContainer(gameDir);
        byte[] a = readContainer(local), b = readContainer(cloud);
        if (a == null) return b;
        if (b == null) return a;
        long ar = readLE(a, REVISION_AT, 4), br = readLE(b, REVISION_AT, 4);
        if (ar != br) return ar > br ? a : b;
        return local.lastModified() >= cloud.lastModified() ? a : b;
    }

    private static byte[] readContainer(File file) {
        try {
            if (file.length() != CONTAINER_SIZE) return null;
            byte[] c = Files.readAllBytes(file.toPath());
            return validContainer(c) ? c : null;
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    /** The save the main menu shows: the newest non-empty one, game, kept or the autosave. */
    static Save latest(Context ctx, String gameDir) {
        Save best = null;
        List<Save> all = new ArrayList<>(gameSaves(gameDir));
        all.addAll(kept(ctx));
        Save auto = autosave(ctx);
        if (auto != null) all.add(auto);
        for (Save s : all) if (!s.empty && (best == null || s.savedAt > best.savedAt)) best = s;
        return best;
    }

    // ---- states the app keeps -----------------------------------------------------------------

    static File dir(Context ctx) {
        File d = new File(ctx.getExternalFilesDir(null), "states");
        d.mkdirs();
        return d;
    }

    static File autosaveFile(Context ctx) {
        return new File(dir(ctx), AUTOSAVE);
    }

    /** The game's autosave, or null when there is none. */
    static Save autosave(Context ctx) {
        File f = autosaveFile(ctx);
        if (f.length() != CONTINUE_SIZE) return null;
        try {
            Save save = new Save(Lang.t("Autosave"), -1, f, Files.readAllBytes(f.toPath()), f.lastModified() / 1000);
            return save.empty ? null : save;
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    static boolean isAutosave(Save save) {
        return save.file != null && AUTOSAVE.equals(save.file.getName());
    }

    /** Get a save ready to start and return its autoload (FF6_AUTOLOAD). The autosave goes
     *  through the title's Continue as "a" while the player's quicksave stays in its slot; with
     *  no quicksave there, the autosave is put in that slot like a kept state. */
    static String prepare(Context ctx, String gameDir, Save save) throws IOException {
        if (isAutosave(save) && hasQuicksave(gameDir)) return "a:" + save.seconds;
        loadIntoContinue(ctx, gameDir, save);
        return autoload(save);
    }

    /** Load anywhere's restart (GameReload), once the game's process has ended: any kept state goes
     *  through the title's Continue as "a" from its own file (GameActivity.EXTRA_CONTINUE_FILE), so
     *  the player's quicksave stays in its slot, as with the in-place reload. With no quicksave
     *  there, the state is put in that slot as the Save States page does. */
    static String prepareRestart(Context ctx, String gameDir, Save save) throws IOException {
        if (save.file != null && hasQuicksave(gameDir)) return "a:" + save.seconds;
        loadIntoContinue(ctx, gameDir, save);
        return autoload(save);
    }

    /** The container's Continue holds a quicksave: the title offers Continue. */
    private static boolean hasQuicksave(String gameDir) {
        byte[] c = readContainer(gameDir);
        return c != null && !gameSave(c, CONTINUE).empty;
    }

    static List<Save> kept(Context ctx) {
        List<Save> list = new ArrayList<>();
        File[] files = dir(ctx).listFiles((d, n) -> n.startsWith("state-") && n.endsWith(".ff6slot"));
        if (files == null) return list;
        for (File f : files) {
            Save save = readKept(f);
            if (save != null) list.add(save);
        }
        list.sort(Comparator.comparingLong((Save s) -> s.savedAt)
                .thenComparingLong(s -> s.file.lastModified()).reversed());
        return list;
    }

    /** One kept state ("state-<unix time>[-<n>].ff6slot"), or null if it is not one or is damaged. */
    static Save readKept(File f) {
        try {
            long length = f.length();
            if (length != CONTINUE_SIZE && length != FILE_SIZE) return null;
            byte[] data = Files.readAllBytes(f.toPath());
            // Older builds dropped the tail. Restore its zero padding only if the original CRC matches.
            if (data.length == FILE_SIZE) data = Arrays.copyOf(data, CONTINUE_SIZE);
            if (data.length != CONTINUE_SIZE) return null;
            String name = f.getName().substring(6, f.getName().length() - 8);
            int suffix = name.indexOf('-');
            long time = Long.parseLong(suffix < 0 ? name : name.substring(0, suffix));
            Save save = new Save(Lang.t("Save state"), -1, f, data, time);
            return save.empty ? null : save;
        } catch (IOException | NumberFormatException | IndexOutOfBoundsException e) {
            return null;                                         // not one of ours
        }
    }

    /** Keep the Continue slot from this quicksave, or return null while the game is writing it. */
    static Save keepContinue(Context ctx, String gameDir, long revision) throws IOException {
        byte[] c = readContainer(gameDir);
        if (c == null || readLE(c, REVISION_AT, 4) != revision) return null;
        long time = readLE(c, TIMES_AT + 8 * CONTINUE, 8);
        Path tmp = Files.createTempFile(dir(ctx).toPath(), "state-" + time + "-", ".tmp");
        try {
            String name = tmp.getFileName().toString();
            Path file = tmp.resolveSibling(name.substring(0, name.length() - 4) + ".ff6slot");
            Save save = new Save(Lang.t("Save state"), -1, file.toFile(), slotBytes(c, CONTINUE), time);
            if (save.empty) throw new IOException(Lang.t("The quicksave is empty or damaged."));
            Files.write(tmp, save.data);
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
            return save;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** How the game is told which save to load at its title (FF6_AUTOLOAD, src/hle/ff6_sdl2.c):
     *  "c" Continue, "1"-"5" a File through Load Game. A kept state goes into Continue first. */
    static String autoload(Save save) {
        return (save.slot >= 0 && save.slot < CONTINUE ? String.valueOf(save.slot + 1) : "c") + ":" + save.seconds;
    }

    /** Put a kept state (a copy of a Continue slot) back in the Continue slot of both container
     *  copies, after backing them up. The game's own slots are loaded where they are. */
    static void loadIntoContinue(Context ctx, String gameDir, Save save) throws IOException {
        if (save.empty) throw new IOException(Lang.t("That save is empty."));
        if (save.slot >= 0) return;                              // the game loads it from its own slot
        byte[] c = readContainer(gameDir);
        if (c == null) throw new IOException(Lang.t("The game's save file is missing or damaged."));
        File backups = new File(dir(ctx), "backups");
        backups.mkdirs();
        Files.write(Files.createTempFile(backups.toPath(), "data-", ".bin"), c);
        File[] old = backups.listFiles();
        if (old != null && old.length > 10) {
            Arrays.sort(old, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < old.length - 10; i++) old[i].delete();
        }
        System.arraycopy(save.data, 0, c, SLOTS_AT + CONTINUE * FILE_SIZE, CONTINUE_SIZE);
        writeLE(c, TIMES_AT + 8 * CONTINUE, 8, System.currentTimeMillis() / 1000);
        writeLE(c, REVISION_AT, 4, readLE(c, REVISION_AT, 4) + 1);
        writeLE(c, CONTAINER_CRC_AT, 4, containerCrc(c));

        writeContainer(gameDir, c);
    }

    static boolean validContainer(byte[] data) {
        return data != null && data.length == CONTAINER_SIZE && readLE(data, CONTAINER_CRC_AT, 4) == containerCrc(data);
    }

    static void writeContainer(String gameDir, byte[] c) throws IOException {
        if (!validContainer(c)) throw new IOException(Lang.t("This is not a valid FFVI save container."));
        Path[] targets = {container(gameDir).toPath(), cloudContainer(gameDir).toPath()};
        Path[] staged = new Path[targets.length];
        Path previousLocal = null;
        boolean keepRollback = false;
        try {
            for (int i = 0; i < targets.length; i++) {
                Files.createDirectories(targets[i].getParent());
                Path tmp = targets[i].resolveSibling(".ff6recomp-" + UUID.randomUUID() + ".tmp");
                staged[i] = Files.createFile(tmp);
                Files.write(staged[i], c);
            }

            // Only the local file can be changed when the second replacement fails.
            previousLocal = Files.createTempFile(targets[0].getParent(), ".ff6recomp-rollback-", ".tmp");
            boolean hadLocal = true;
            try {
                Files.copy(targets[0], previousLocal, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            } catch (NoSuchFileException missingLocal) {
                hadLocal = false;
            }
            Files.move(staged[0], targets[0], StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            try {
                Files.move(staged[1], targets[1], StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException | RuntimeException failedCloudWrite) {
                try {
                    if (hadLocal) {
                        Files.move(previousLocal, targets[0], StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } else {
                        Files.deleteIfExists(targets[0]);
                    }
                } catch (IOException | RuntimeException failedRollback) {
                    failedCloudWrite.addSuppressed(failedRollback);
                    keepRollback = hadLocal;
                    throw new IOException(Lang.t("Could not restore the original save. A backup was kept."), failedCloudWrite);
                }
                throw failedCloudWrite;
            }
        } finally {
            for (Path tmp : staged) if (tmp != null) Files.deleteIfExists(tmp);
            if (previousLocal != null && !keepRollback) Files.deleteIfExists(previousLocal);
        }
    }

    private static boolean validSlot(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data, RAM, data.length - RAM);
        return readLE(data, 0, 4) == crc.getValue();
    }

    private static long containerCrc(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data, 0x10, CONTAINER_CRC_AT - 0x10);
        for (int i = 0; i < 4; i++) crc.update(0);
        int afterCrc = CONTAINER_CRC_AT + 4;
        crc.update(data, afterCrc, data.length - afterCrc);
        return crc.getValue();
    }

    private static long readLE(byte[] b, int at, int size) {
        long v = 0;
        for (int i = size - 1; i >= 0; i--) v = v << 8 | (b[at + i] & 0xFF);
        return v;
    }

    private static void writeLE(byte[] b, int at, int size, long value) {
        for (int i = 0; i < size; i++) b[at + i] = (byte) (value >>> (8 * i));
    }
}
