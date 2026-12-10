package com.ff6recomp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * The map data behind the companion map, read from the game's own embedded ROM: FF6.exe runs FF6
 * Advance (the Steam build, CRC32 0x479179F5) from obb/misc/rom.bin.gz, and ff6tools'
 * ff6/ff6j-steam.json documents its tables (the offsets below are GBA addresses). A selected mod's
 * patched ROM is read first; nothing ships with the app.
 *
 * World maps (0 Balance, 1 Ruin): 256 x 256 tiles with what can walk where, the town and dungeon
 * entrances, and routes over them, through caves where a cave's exits come out elsewhere. Field
 * maps (towns, dungeons): the floor plan, the exits and where they lead, and the treasure chests.
 * No Android classes here, so the parsing can be checked on a PC against the ROM.
 */
final class MapData {
    static final int SIZE = 256;
    /** An exit's destination "the world map": 0x1FF returns where the player came from. */
    static final int WORLD = 0x1FF;
    static final int FOOT = 0, CHOCOBO = 1, AIRSHIP = 2;
    /** Field maps with place names (CompanionData). */
    static final int MAPS = 432;                            // 416 from the SNES, then the Advance version's
    /** Steps a cave (or the moving castle) costs a route, so short walks win over long tunnels. */
    static final int PORTAL_COST = 12;

    private static final int GBA = 0x08000000;
    private static final int[] WORLD_LAYOUT = {0x08605014, 0x0860FF44};
    private static final int WORLD_PROPS = 0x08047524;              // 2 x 256 u16
    private static final int SINGLE = 0x08735A9E, MULTI = 0x085FD5D2;
    private static final int TREASURE_POINTERS = 0x0862B2BC, TREASURES = 0x0862B61C, TREASURES_END = 0x0862BC34;
    private static final int MAP_PROPS = 0x086E1880, MAP_PROP_SIZE = 33;
    private static final int LAYOUT_POINTERS = 0x087FF3FC, LAYOUTS = 0x08548446;
    private static final int TILE_PROP_POINTERS = 0x085F589A, TILE_PROPS = 0x0875BDFC;
    private static final int[] PLAN_SIZES = {16, 32, 64, 128};
    private static final int CHEST_TILE = 0x13, OPEN_CHEST_TILE = 0x12;
    private static final int BLOCKED = 0xFFF7;                      // a field tile nothing walks on
    private static final int PROP_STAIRS_UP_RIGHT = 0x40, PROP_STAIRS_UP_LEFT = 0x80;   // field tile properties

    /** A trigger that changes maps: tiles x..x+w-1, y..y+h-1, to `dest` at destX, destY. */
    static final class Exit {
        final int map, x, y, w, h, dest, destX, destY;

        Exit(int map, int x, int y, int w, int h, int dest, int destX, int destY) {
            this.map = map;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.dest = dest;
            this.destX = destX;
            this.destY = destY;
        }

        boolean toWorld() {
            return dest == WORLD || dest <= 1;
        }

        float cx() {
            return x + w / 2f;
        }

        float cy() {
            return y + h / 2f;
        }
    }

    /** A treasure: `flag` is its treasure switch (set once taken). The game shows a chest only where
     *  the map has its closed chest tile (0x13) under it; elsewhere the treasure is hidden in a clock,
     *  pot or barrel, or on the bare floor, and found by searching the spot. */
    static final class Chest {
        static final int MONSTER = 2, ITEM = 4, GIL = 8;
        final int x, y, flag, type, content;
        final boolean hidden;

        Chest(int x, int y, int flag, int type, int content, boolean hidden) {
            this.x = x;
            this.y = y;
            this.flag = flag;
            this.type = type;
            this.content = content;
            this.hidden = hidden;
        }
    }

    /** A named place on a world map, at the middle of its entrance (in tiles). */
    static final class Pin {
        static final int TOWN = 0, CASTLE = 1, DUNGEON = 2, PLACE = 3, STABLE = 4;
        final float x, y;
        final String name;
        final int kind, map;

        Pin(float x, float y, String name, int kind, int map) {
            this.x = x;
            this.y = y;
            this.name = name;
            this.kind = kind;
            this.map = map;
        }
    }

    /** Where a field map can be walked: its BG1 layout through its tile properties. */
    static final class Plan {
        static final int STAIRS_UP_RIGHT = 1, STAIRS_UP_LEFT = 2;
        private static final int[] NEAR_X = {0, 0, 0, 1, -1, 1, -1, 1, -1}, NEAR_Y = {0, 1, -1, 0, 0, 1, 1, -1, -1};
        final int map, width, height;
        final boolean[] walk;
        /** Per tile: STAIRS_UP_RIGHT or STAIRS_UP_LEFT where the game walks diagonally (Zozo's
         *  stairways, for one), else 0. */
        final byte[] stairs;
        /** The walkable part, in tiles: left, top, right, bottom (exclusive). */
        final int left, top, right, bottom;
        private short[] areas;

        Plan(int map, int width, int height, boolean[] walk, byte[] stairs) {
            this.map = map;
            this.width = width;
            this.height = height;
            this.walk = walk;
            this.stairs = stairs;
            int l = width, t = height, r = 0, b = 0;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    if (!walk[y * width + x]) continue;
                    l = Math.min(l, x);
                    t = Math.min(t, y);
                    r = Math.max(r, x + 1);
                    b = y + 1;
                }
            }
            if (r == 0) {
                l = t = 0;
                r = width;
                b = height;
            }
            left = l;
            top = t;
            right = r;
            bottom = b;
        }

        boolean walkable(int x, int y) {
            return x >= 0 && y >= 0 && x < width && y < height && walk[y * width + x];
        }

        /** The tiles one step from `t` into `out` (room for 8): the four around it, and the
         *  diagonal ones where either tile is a stair going that way. How many there are. */
        int around(int t, int[] out) {
            int x = t % width, y = t / width, n = 0;
            if (x + 1 < width) out[n++] = t + 1;
            if (x > 0) out[n++] = t - 1;
            if (y + 1 < height) out[n++] = t + width;
            if (y > 0) out[n++] = t - width;
            for (int dy = -1; dy <= 1; dy += 2) {
                for (int dx = -1; dx <= 1; dx += 2) {
                    int nx = x + dx, ny = y + dy;
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height) continue;
                    int b = ny * width + nx, kind = dx == dy ? STAIRS_UP_LEFT : STAIRS_UP_RIGHT;
                    if (((stairs[t] | stairs[b]) & kind) != 0) out[n++] = b;
                }
            }
            return n;
        }

        /** Rooms: the walkable tiles numbered by the area that steps join them into; -1 off the
         *  floor. One field map often holds several rooms (a town's houses, a cave's levels). */
        synchronized short[] areas() {
            if (areas != null) return areas;
            short[] a = new short[walk.length];
            Arrays.fill(a, (short) -1);
            int[] next = new int[8], stack = new int[walk.length];
            short n = 0;
            for (int s = 0; s < walk.length; s++) {
                if (!walk[s] || a[s] >= 0) continue;
                int top = 0;
                stack[top++] = s;
                a[s] = n;
                while (top > 0) {
                    int t = stack[--top], count = around(t, next);
                    for (int i = 0; i < count; i++) {
                        int b = next[i];
                        if (walk[b] && a[b] < 0) {
                            a[b] = n;
                            stack[top++] = b;
                        }
                    }
                }
                if (n < Short.MAX_VALUE) n++;
            }
            areas = a;
            return a;
        }

        /** The room at tile x, y, or right beside it (doors, NPCs and triggers often stand on a
         *  tile nothing walks on); -1 if there is none. */
        int areaAt(int x, int y) {
            short[] a = areas();
            for (int i = 0; i < NEAR_X.length; i++) {
                int nx = x + NEAR_X[i], ny = y + NEAR_Y[i];
                if (nx >= 0 && ny >= 0 && nx < width && ny < height && a[ny * width + nx] >= 0) return a[ny * width + nx];
            }
            return -1;
        }
    }

    /** A walking route: straight runs in tile coordinates (x0, y0, x1, y1, ...; tile t spans t..t+1),
     *  one per stretch, broken where it goes through a cave; `steps` is its length. */
    static final class Route {
        final List<float[]> runs;
        final int steps;

        Route(List<float[]> runs, int steps) {
            this.runs = runs;
            this.steps = steps;
        }
    }

    private final byte[] rom;
    private final byte[][] world = new byte[2][];
    private final int[][] worldProps = new int[2][256];
    private final List<List<Exit>> exits = new ArrayList<>();
    private final List<List<Chest>> chests = new ArrayList<>();
    /** Per world: pairs of tiles a cave joins (from, to, from, to...), both ways. */
    private final int[][] portals = new int[2][];
    private final BitSet[] portalEnds = {new BitSet(SIZE * SIZE), new BitSet(SIZE * SIZE)};
    private final Map<Integer, Plan> plans = new HashMap<>();
    /** Per field map: 1 if a World of Balance entrance leads there, 2 the World of Ruin, 3 both. */
    private final byte[] worlds = new byte[MAPS];
    private final Map<Integer, int[]> areas = new HashMap<>();
    private BitSet entered;

    private MapData(byte[] rom) {
        this.rom = rom;
    }

    /** The map data in obb/misc/rom.bin.gz, or null when it isn't the ROM this reads. */
    static MapData fromGzip(byte[] gz, int[][] extraPortals) {
        if (gz == null) return null;
        try (java.util.zip.GZIPInputStream in = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(gz))) {
            byte[] rom = new byte[0x800000];
            int n = 0;
            for (int r; n < rom.length && (r = in.read(rom, n, rom.length - n)) > 0; ) n += r;
            return n < rom.length ? null : parse(rom, extraPortals);
        } catch (java.io.IOException | IllegalArgumentException e) {
            return null;
        }
    }

    /** The ROM's map data; throws IllegalArgumentException when the tables are not where the Steam
     *  build keeps them (another ROM, or a mod that moved them). */
    static MapData parse(byte[] rom, int[][] extraPortals) {
        if (rom == null || rom.length < 0x800000) throw new IllegalArgumentException("no ROM");
        MapData d = new MapData(rom);
        try {
            for (int w = 0; w < 2; w++) {
                d.world[w] = d.lzss(WORLD_LAYOUT[w]);
                if (d.world[w].length < SIZE * SIZE) throw new IllegalArgumentException("world layout " + w);
                for (int i = 0; i < 256; i++) d.worldProps[w][i] = d.u16(WORLD_PROPS - GBA + 512 * w + 2 * i);
            }
            d.readExits();
            d.readChests();
            d.findWorlds();
            for (int w = 0; w < 2; w++) d.findPortals(w, extraPortals == null ? new int[0] : extraPortals[w]);
        } catch (IndexOutOfBoundsException e) {
            throw new IllegalArgumentException("ROM tables out of range", e);
        }
        return d;
    }

    // ---- reading the ROM -----------------------------------------------------------------------

    private int b(int offset) {
        return rom[offset] & 0xFF;
    }

    private int u16(int offset) {
        return b(offset) | b(offset + 1) << 8;
    }

    private int u24(int offset) {
        return u16(offset) | b(offset + 2) << 16;
    }

    /** ff6-lzss at GBA address `gba`: u16 size (counting itself), then flag bytes, low bit first: 1 a
     *  literal, 0 two bytes, `a | (b & 7) << 8` into a 2 KB ring that starts at 0x7DE, length `(b >> 3) + 3`. */
    private byte[] lzss(int gba) {
        int p = gba - GBA, end = p + u16(p);
        p += 2;
        byte[] ring = new byte[0x800];
        int r = 0x7DE, n = 0;
        byte[] out = new byte[0x4000];
        while (p < end) {
            int flags = b(p++);
            for (int bit = 0; bit < 8 && p < end; bit++) {
                if (n + 34 > out.length) out = Arrays.copyOf(out, out.length * 2);
                if ((flags & (1 << bit)) != 0) {
                    byte c = rom[p++];
                    out[n++] = c;
                    ring[r] = c;
                    r = (r + 1) & 0x7FF;
                } else {
                    int lo = b(p), hi = b(p + 1);
                    p += 2;
                    int src = lo | (hi & 7) << 8, len = (hi >> 3) + 3;
                    for (int i = 0; i < len; i++) {
                        byte c = ring[(src + i) & 0x7FF];
                        out[n++] = c;
                        ring[r] = c;
                        r = (r + 1) & 0x7FF;
                    }
                }
            }
        }
        return Arrays.copyOf(out, n);
    }

    private void readExits() {
        int single = SINGLE - GBA, multi = MULTI - GBA;
        int singles = u16(single) / 2, multis = u16(multi) / 2;
        for (int m = 0; m < MAPS; m++) {
            List<Exit> list = new ArrayList<>();
            if (m + 1 < singles) {                          // x, y, u16 map & 0x1FF (flags above), x, y
                for (int o = u16(single + 2 * m), end = u16(single + 2 * m + 2); o + 6 <= end; o += 6) {
                    int a = single + o;
                    list.add(new Exit(m, b(a), b(a + 1), 1, 1, u16(a + 2) & 0x1FF, b(a + 4), b(a + 5)));
                }
            }
            if (m + 1 < multis) {                           // x, y, length (0x80 down), u16 map, x, y
                for (int o = u16(multi + 2 * m), end = u16(multi + 2 * m + 2); o + 7 <= end; o += 7) {
                    int a = multi + o, len = (b(a + 2) & 0x7F) + 1;
                    boolean down = (b(a + 2) & 0x80) != 0;
                    list.add(new Exit(m, b(a), b(a + 1), down ? 1 : len, down ? len : 1,
                            u16(a + 3) & 0x1FF, b(a + 5), b(a + 6)));
                }
            }
            exits.add(list);
        }
    }

    private void readChests() {
        int pointers = TREASURE_POINTERS - GBA, count = (TREASURES - TREASURE_POINTERS) / 2;
        int base = TREASURES - GBA, last = TREASURES_END - TREASURES;
        Map<Integer, byte[]> layouts = new HashMap<>();
        for (int m = 0; m < MAPS; m++) {
            List<Chest> list = new ArrayList<>();
            if (m < count) {                                // x, y, u16 switch & 0x1FF, type << 4, item
                int end = Math.min(last, m + 1 < count ? u16(pointers + 2 * m + 2) : last);
                byte[] tiles = null;
                int width = width(m);
                for (int o = u16(pointers + 2 * m); o + 5 <= end; o += 5) {
                    if (tiles == null) tiles = layer1(m, layouts);
                    int a = base + o, x = b(a), y = b(a + 1), at = y * width + x;
                    int tile = tiles != null && at < tiles.length ? tiles[at] & 0xFF : CHEST_TILE;
                    list.add(new Chest(x, y, u16(a + 2) & 0x1FF, b(a + 3) >> 4, b(a + 4),
                            tile != CHEST_TILE && tile != OPEN_CHEST_TILE));
                }
            }
            chests.add(list);
        }
    }

    /** Field map `map`'s layer 1 tiles, a row of width(map) bytes per line; empty if unreadable. */
    private byte[] layer1(int map, Map<Integer, byte[]> cache) {
        int layout = u16(MAP_PROPS - GBA + MAP_PROP_SIZE * map + 13) & 0x3FF;
        byte[] tiles = cache.get(layout);
        if (tiles == null) {
            try {
                tiles = lzss(LAYOUTS + u24(LAYOUT_POINTERS - GBA + 3 * layout));
            } catch (IndexOutOfBoundsException e) {
                tiles = new byte[0];
            }
            cache.put(layout, tiles);
        }
        return tiles;
    }

    private int width(int map) {
        return PLAN_SIZES[(b(MAP_PROPS - GBA + MAP_PROP_SIZE * map + 23) & 0xC0) >> 6];
    }

    private int height(int map) {
        return PLAN_SIZES[(b(MAP_PROPS - GBA + MAP_PROP_SIZE * map + 23) & 0x30) >> 4];
    }

    /** Which worlds' entrances lead to each field map, through the maps' own exits. Maps only an
     *  event leads to (the Phantom Train, Vector...) get none. */
    private void findWorlds() {
        for (int w = 0; w < 2; w++) {
            ArrayDeque<Integer> queue = new ArrayDeque<>();
            queue.add(w);
            while (!queue.isEmpty()) {
                for (Exit e : exits.get(queue.poll())) {
                    int d = e.dest;
                    if (e.toWorld() || d >= MAPS || (worlds[d] & (1 << w)) != 0) continue;
                    worlds[d] |= (byte) (1 << w);
                    queue.add(d);
                }
            }
        }
    }

    /** A world entrance whose maps lead out at another spot of the same world (South Figaro's cave,
     *  Mt. Kolts...) joins the two spots for walking routes, both ways. */
    private void findPortals(int w, int[] extra) {
        List<Integer> pairs = new ArrayList<>();
        for (int i = 0; i + 3 < extra.length; i += 4) {
            pairs.add(extra[i + 1] * SIZE + extra[i]);
            pairs.add(extra[i + 3] * SIZE + extra[i + 2]);
        }
        for (Exit entrance : exits.get(w)) {
            if (entrance.toWorld() || entrance.dest >= MAPS) continue;
            boolean[] seen = new boolean[MAPS];
            ArrayDeque<Integer> queue = new ArrayDeque<>();
            seen[entrance.dest] = true;
            queue.add(entrance.dest);
            int hops = 0;
            while (!queue.isEmpty() && hops++ < 64) {
                int m = queue.poll();
                for (Exit e : exits.get(m)) {
                    if (e.dest == w) {                      // out to the world at a fixed spot
                        int from = entrance.y * SIZE + entrance.x, to = e.destY * SIZE + e.destX;
                        if (Math.abs(e.destX - entrance.x) + Math.abs(e.destY - entrance.y) > 2) {
                            pairs.add(from);
                            pairs.add(to);
                        }
                    } else if (!e.toWorld() && e.dest < MAPS && !seen[e.dest]) {
                        seen[e.dest] = true;
                        queue.add(e.dest);
                    }
                }
            }
        }
        portals[w] = new int[pairs.size()];
        for (int i = 0; i < pairs.size(); i++) {
            portals[w][i] = pairs.get(i);
            portalEnds[w].set(pairs.get(i));
        }
    }

    // ---- what the map shows ----------------------------------------------------------------------

    List<Exit> exits(int map) {
        return map >= 0 && map < MAPS ? exits.get(map) : new ArrayList<>();
    }

    List<Chest> chests(int map) {
        return map >= 0 && map < MAPS ? chests.get(map) : new ArrayList<>();
    }

    /** 1 if a World of Balance entrance leads to field map `map`, 2 the World of Ruin, 3 both, 0
     *  neither (only an event does). */
    int worlds(int map) {
        return map >= 0 && map < MAPS ? worlds[map] : 0;
    }

    /** The field maps of the place `map` belongs to: it and the maps its exits lead to, short of
     *  maps that a world map entrance leads to (another place's). */
    synchronized int[] area(int map) {
        if (map < 2 || map >= MAPS) return new int[0];
        int[] found = areas.get(map);
        if (found != null) return found;
        if (entered == null) {
            entered = new BitSet(MAPS);
            for (int w = 0; w < 2; w++) {
                for (Exit e : exits.get(w)) if (!e.toWorld() && e.dest < MAPS) entered.set(e.dest);
            }
        }
        List<Integer> list = new ArrayList<>();
        boolean[] seen = new boolean[MAPS];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        seen[map] = true;
        queue.add(map);
        while (!queue.isEmpty() && list.size() < 64) {
            int m = queue.poll();
            list.add(m);
            for (Exit e : exits.get(m)) {
                int d = e.dest;
                if (e.toWorld() || d >= MAPS || seen[d] || entered.get(d)) continue;
                seen[d] = true;
                queue.add(d);
            }
        }
        found = new int[list.size()];
        for (int i = 0; i < found.length; i++) found[i] = list.get(i);
        areas.put(map, found);
        return found;
    }

    /** The tile property of world w at x, y. */
    int worldTile(int w, int x, int y) {
        return worldProps[w][world[w][(y & 255) * SIZE + (x & 255)] & 0xFF];
    }

    boolean passable(int w, int vehicle, int tile) {
        int p = worldProps[w][world[w][tile] & 0xFF];
        return vehicle == CHOCOBO ? (p & 0x01) == 0 : (p & 0x10) == 0;
    }

    /** The field map's floor plan, or null when it has none. */
    synchronized Plan plan(int map) {
        if (map < 2 || map >= MAPS) return null;
        if (plans.containsKey(map)) return plans.get(map);
        Plan plan = null;
        try {
            int r = MAP_PROPS - GBA + MAP_PROP_SIZE * map;
            int layout = u16(r + 13) & 0x3FF;
            int width = width(map), height = height(map);
            byte[] tiles = lzss(LAYOUTS + u24(LAYOUT_POINTERS - GBA + 3 * layout));
            byte[] props = lzss(TILE_PROPS + u16(TILE_PROP_POINTERS - GBA + 2 * b(r + 4)));
            if (tiles.length >= width * height && props.length >= 512) {
                boolean[] walk = new boolean[width * height];
                byte[] stairs = new byte[width * height];
                for (int i = 0; i < walk.length; i++) {
                    int t = tiles[i] & 0xFF, p = (props[t] & 0xFF) | (props[256 + t] & 0xFF) << 8;
                    walk[i] = p != BLOCKED;
                    if (walk[i]) {
                        stairs[i] = (byte) (((p & PROP_STAIRS_UP_RIGHT) != 0 ? Plan.STAIRS_UP_RIGHT : 0)
                                | ((p & PROP_STAIRS_UP_LEFT) != 0 ? Plan.STAIRS_UP_LEFT : 0));
                    }
                }
                plan = new Plan(map, width, height, walk, stairs);
            }
        } catch (IndexOutOfBoundsException ignored) {
            // no plan for this one
        }
        plans.put(map, plan);
        return plan;
    }

    /** The places on world w: its entrances, one pin per place (entrances side by side share one). */
    List<Pin> pins(int w, IntFunction<String> place) {
        List<Pin> pins = new ArrayList<>();
        List<Exit> list = exits.get(w);
        boolean[] used = new boolean[list.size()];
        for (int i = 0; i < list.size(); i++) {
            Exit e = list.get(i);
            if (used[i] || e.toWorld() || e.dest >= MAPS) continue;
            float sx = 0, sy = 0;
            int n = 0;
            for (int j = i; j < list.size(); j++) {
                Exit o = list.get(j);
                if (used[j] || o.dest != e.dest || Math.abs(o.x - e.x) > 3 || Math.abs(o.y - e.y) > 3) continue;
                used[j] = true;
                sx += o.cx();
                sy += o.cy();
                n++;
            }
            pins.add(new Pin(sx / n, sy / n, place.apply(e.dest), kind(e.dest), e.dest));
        }
        return pins;
    }

    private static int kind(int map) {
        switch (map) {
            case 14: case 16: return Pin.STABLE;
            case 285: return Pin.CASTLE;
            case 20: case 32: case 74: case 75: case 157: case 158: case 169: case 188: case 189: case 198:
            case 221: case 284: case 305: case 306: case 323: case 324: case 344:
                return Pin.TOWN;
            case 68: case 71: case 95: case 101: case 132: case 134: case 166: case 167: case 297: case 353:
            case 362: case 375: case 382: case 405:
                return Pin.DUNGEON;
            default:
                return Pin.PLACE;
        }
    }

    /** Where field map `target` is entered from world w (the middle of its entrance, in tiles), going
     *  through the maps behind each entrance; null if no entrance of w leads there. */
    float[] worldSpot(int w, int target) {
        if (target < 2 || target >= MAPS) return null;
        Exit[] root = new Exit[MAPS];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (Exit e : exits.get(w)) {
            if (e.toWorld() || e.dest >= MAPS || root[e.dest] != null) continue;
            root[e.dest] = e;
            queue.add(e.dest);
        }
        while (!queue.isEmpty()) {
            int m = queue.poll();
            if (m == target) return new float[] {root[m].cx(), root[m].cy()};
            for (Exit e : exits.get(m)) {
                if (e.toWorld() || e.dest >= MAPS || root[e.dest] != null) continue;
                root[e.dest] = root[m];
                queue.add(e.dest);
            }
        }
        return null;
    }

    /** The room of field map `map` at tile x, y (Plan.areaAt): 0 where the map has no plan, -1 off
     *  the floor. */
    int areaAt(int map, int x, int y) {
        Plan p = plan(map);
        return p == null ? 0 : p.areaAt(x, y);
    }

    /** The room an exit is walked into from; -1 when no floor touches it. */
    private int exitArea(int map, Exit e) {
        Plan p = plan(map);
        if (p == null) return 0;
        for (int y = e.y; y < e.y + e.h; y++) {
            for (int x = e.x; x < e.x + e.w; x++) {
                int a = p.areaAt(x, y);
                if (a >= 0) return a;
            }
        }
        return -1;
    }

    private static long room(int map, int area) {
        return (long) map << 16 | (area & 0xFFFF);
    }

    /** The first exit out of the room the player stands in (field map `from`, tile x, y) on the way
     *  through the fewest rooms to field map `target`, to its room holding tile tx, ty when tx >= 0;
     *  or out to the world map when `target` is WORLD. A room is a walkable area of a map: one map
     *  often holds several (Narshe keeps all its houses in one), so its doors lead different ways.
     *  The search stays inside the place: going out to the world ends a way. Null when no exit
     *  leads there (only a scene does, or the player is there already). */
    Exit exitToward(int from, int x, int y, int target, int tx, int ty) {
        if (from < 2 || from >= MAPS) return null;
        boolean out = target == WORLD || target <= 1;
        if (!out && target >= MAPS) return null;
        int goalArea = out || tx < 0 ? -2 : areaAt(target, tx, ty);
        if (goalArea == -1) goalArea = -2;                  // the spot is off the floor: any room of the map
        long start = room(from, areaAt(from, x, y));
        Map<Long, Exit> first = new HashMap<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        seen.add(start);
        ArrayDeque<Long> queue = new ArrayDeque<>();
        queue.add(start);
        while (!queue.isEmpty() && seen.size() < 600) {
            long node = queue.poll();
            int m = (int) (node >>> 16), a = (short) node;
            for (Exit e : exits.get(m)) {
                if (a >= 0 && exitArea(m, e) != a) continue;   // a < 0: standing somewhere odd, any door
                Exit via = node == start ? e : first.get(node);
                if (e.toWorld()) {
                    if (out) return via;
                    continue;
                }
                if (e.dest >= MAPS) continue;
                int arrive = areaAt(e.dest, e.destX, e.destY);
                long next = room(e.dest, arrive);
                if (!seen.add(next)) continue;
                first.put(next, via);
                if (!out && e.dest == target && (goalArea == -2 || arrive == goalArea || arrive < 0)) return via;
                queue.add(next);
            }
        }
        return null;
    }

    // ---- routes ----------------------------------------------------------------------------------

    /** A map's tiles for routing: what can be walked on, and whether its edges wrap (the world). */
    abstract static class Grid {
        final int width, height;
        final boolean wrap;

        Grid(int width, int height, boolean wrap) {
            this.width = width;
            this.height = height;
            this.wrap = wrap;
        }

        abstract boolean open(int tile);

        /** Pairs of tiles joined some other way (caves), or empty. */
        int[] portals() {
            return new int[0];
        }

        /** The tiles one step from `t` into `out` (room for 8); how many. */
        int around(int t, int[] out) {
            return neighbors(this, t, out);
        }
    }

    Grid worldGrid(int w, int vehicle) {
        final BitSet ends = vehicle == FOOT ? portalEnds[w] : new BitSet();
        final int[] joined = vehicle == FOOT ? portals[w] : new int[0];
        return new Grid(SIZE, SIZE, true) {
            @Override boolean open(int tile) {
                return passable(w, vehicle, tile) || ends.get(tile);
            }

            @Override int[] portals() {
                return joined;
            }
        };
    }

    static Grid fieldGrid(Plan plan) {
        return new Grid(plan.width, plan.height, false) {
            @Override boolean open(int tile) {
                return plan.walk[tile];
            }

            @Override int around(int t, int[] out) {
                return plan.around(t, out);              // stairs go diagonally
            }
        };
    }

    /** Steps from every tile to the nearest goal tile (goals are always reachable themselves);
     *  Integer.MAX_VALUE where none can be reached. */
    static int[] distances(Grid g, int[] goals) {
        int n = g.width * g.height;
        int[] dist = new int[n];
        Arrays.fill(dist, Integer.MAX_VALUE);
        int[] joined = g.portals();
        Map<Integer, List<Integer>> links = new HashMap<>();
        for (int i = 0; i + 1 < joined.length; i += 2) {
            links.computeIfAbsent(joined[i], k -> new ArrayList<>()).add(joined[i + 1]);
            links.computeIfAbsent(joined[i + 1], k -> new ArrayList<>()).add(joined[i]);
        }
        Heap heap = new Heap();
        for (int t : goals) {
            if (t < 0 || t >= n) continue;
            dist[t] = 0;
            heap.push(0, t);
        }
        int[] around = new int[8];
        while (!heap.isEmpty()) {
            long top = heap.pop();
            int d = (int) (top >>> 24), t = (int) (top & 0xFFFFFF);
            if (d > dist[t]) continue;
            int count = g.around(t, around);
            for (int i = 0; i < count; i++) {
                int next = around[i];
                if (dist[next] > d + 1 && g.open(next)) {
                    dist[next] = d + 1;
                    heap.push(d + 1, next);
                }
            }
            List<Integer> far = links.get(t);
            if (far == null) continue;
            for (int next : far) {
                if (dist[next] > d + PORTAL_COST) {
                    dist[next] = d + PORTAL_COST;
                    heap.push(d + PORTAL_COST, next);
                }
            }
        }
        return dist;
    }

    /** The 4 tiles around `t` (wrapping on the world), into `out`; how many there are. The route
     *  code only steps through Grid.around, which a field map's grid widens with its stairs. */
    private static int neighbors(Grid g, int t, int[] out) {
        int x = t % g.width, y = t / g.width, n = 0;
        if (g.wrap) {
            out[n++] = y * g.width + (x + 1) % g.width;
            out[n++] = y * g.width + (x + g.width - 1) % g.width;
            out[n++] = ((y + 1) % g.height) * g.width + x;
            out[n++] = ((y + g.height - 1) % g.height) * g.width + x;
        } else {
            if (x + 1 < g.width) out[n++] = t + 1;
            if (x > 0) out[n++] = t - 1;
            if (y + 1 < g.height) out[n++] = t + g.width;
            if (y > 0) out[n++] = t - g.width;
        }
        return n;
    }

    /** The way from `start` down `dist` to its goal, as straight runs; null if it can't get there. */
    static Route route(Grid g, int[] dist, int start) {
        int n = g.width * g.height;
        if (start < 0 || start >= n) return null;
        int cur = start;
        if (dist[cur] == Integer.MAX_VALUE) {               // standing on something odd: start beside it
            int[] around = new int[8];
            int count = g.around(cur, around), best = -1;
            for (int i = 0; i < count; i++) if (dist[around[i]] != Integer.MAX_VALUE && (best < 0 || dist[around[i]] < dist[best])) best = around[i];
            if (best < 0) return null;
            cur = best;
        }
        int steps = dist[cur];
        Map<Integer, List<Integer>> links = new HashMap<>();
        int[] joined = g.portals();
        for (int i = 0; i + 1 < joined.length; i += 2) {
            links.computeIfAbsent(joined[i], k -> new ArrayList<>()).add(joined[i + 1]);
            links.computeIfAbsent(joined[i + 1], k -> new ArrayList<>()).add(joined[i]);
        }
        List<float[]> runs = new ArrayList<>();
        List<Integer> run = new ArrayList<>();
        run.add(start);
        if (cur != start) run.add(cur);
        int[] around = new int[8];
        int lastDir = -1;
        for (int guard = 0; dist[cur] > 0 && guard < 4096; guard++) {
            int count = g.around(cur, around), next = -1;
            for (int i = 0; i < count; i++) {
                if (dist[around[i]] != dist[cur] - 1) continue;
                if (next < 0 || i == lastDir) {
                    next = around[i];
                    if (i == lastDir) break;
                }
            }
            if (next >= 0) {
                for (int i = 0; i < count; i++) if (around[i] == next) lastDir = i;
                if (wrapped(g, cur, next)) {                // over the world's edge: a new run
                    runs.add(straighten(g, run));
                    run = new ArrayList<>();
                }
                run.add(next);
                cur = next;
                continue;
            }
            List<Integer> far = links.get(cur);
            int jump = -1;
            if (far != null) for (int o : far) if (dist[o] == dist[cur] - PORTAL_COST) jump = o;
            if (jump < 0) break;
            runs.add(straighten(g, run));
            runs.add(null);                                 // through a cave
            run = new ArrayList<>();
            run.add(jump);
            cur = jump;
            lastDir = -1;
        }
        runs.add(straighten(g, run));
        return new Route(runs, steps);
    }

    private static boolean wrapped(Grid g, int a, int b) {
        return Math.abs(a % g.width - b % g.width) > 1 || Math.abs(a / g.width - b / g.width) > 1;
    }

    /** The tiles' centers with the corners kept only where a straight line would leave open ground. */
    private static float[] straighten(Grid g, List<Integer> tiles) {
        List<Integer> keep = new ArrayList<>();
        int anchor = 0;
        keep.add(tiles.get(0));
        for (int i = 2; i < tiles.size(); i++) {
            if (!clear(g, tiles.get(anchor), tiles.get(i))) {
                anchor = i - 1;
                keep.add(tiles.get(anchor));
            }
        }
        if (tiles.size() > 1) keep.add(tiles.get(tiles.size() - 1));
        float[] out = new float[keep.size() * 2];
        for (int i = 0; i < keep.size(); i++) {
            out[2 * i] = keep.get(i) % g.width + 0.5f;
            out[2 * i + 1] = keep.get(i) / g.width + 0.5f;
        }
        return out;
    }

    /** Whether the straight line between two tiles' centers crosses open tiles only. */
    private static boolean clear(Grid g, int a, int b) {
        float ax = a % g.width + 0.5f, ay = a / g.width + 0.5f, bx = b % g.width + 0.5f, by = b / g.width + 0.5f;
        float len = Math.max(Math.abs(bx - ax), Math.abs(by - ay));
        int samples = (int) Math.ceil(len * 3);
        for (int i = 1; i < samples; i++) {
            float f = i / (float) samples;
            int x = (int) Math.floor(ax + (bx - ax) * f), y = (int) Math.floor(ay + (by - ay) * f);
            for (int dx = -1; dx <= 1; dx += 2) {           // keep the line a little off walls, too
                float ox = ax + (bx - ax) * f + dx * 0.3f, oy = ay + (by - ay) * f + dx * 0.3f;
                int tx = (int) Math.floor(ox), ty = (int) Math.floor(oy);
                if (tx < 0 || ty < 0 || tx >= g.width || ty >= g.height || !g.open(ty * g.width + tx)) return false;
            }
            if (!g.open(y * g.width + x)) return false;
        }
        return true;
    }

    /** A min-heap of (distance, tile) packed in longs. */
    private static final class Heap {
        private long[] a = new long[1 << 14];
        private int n;

        boolean isEmpty() {
            return n == 0;
        }

        void push(int d, int tile) {
            if (n == a.length) a = Arrays.copyOf(a, n * 2);
            long v = (long) d << 24 | tile;
            int i = n++;
            while (i > 0) {
                int parent = (i - 1) / 2;
                if (a[parent] <= v) break;
                a[i] = a[parent];
                i = parent;
            }
            a[i] = v;
        }

        long pop() {
            long top = a[0], v = a[--n];
            int i = 0;
            while (true) {
                int c = 2 * i + 1;
                if (c >= n) break;
                if (c + 1 < n && a[c + 1] < a[c]) c++;
                if (a[c] >= v) break;
                a[i] = a[c];
                i = c;
            }
            a[i] = v;
            return top;
        }
    }
}
