package com.ff6recomp;

import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The companion's Map tab.
 *
 * On the world map: the game's own art (WorldArt) with the player's live position and heading,
 * the places with their names, the parked airship, and the story's next goal (StoryGuide) with
 * the way there: walked around mountains and through caves (MapData), or flown straight by
 * airship. A card at the bottom names the goal, how far it is and which way; with several open
 * goals it steps through them.
 *
 * In towns and dungeons: a floor plan from the game's map data with the exits, the treasure chests,
 * opened or not, and the trail walked. The guide leads where the story goes on, never to treasure:
 * room by room to the room of the goal's event (the exit on the way lit, and the way to it), then
 * to the event's spot in that room. Where only a scene leads on from here, it says to keep
 * exploring rather than send the player back out.
 *
 * Tap a place, chest or exit for what it is (and a route to a place); drag to look around; pinch,
 * double-tap or the + and − buttons to zoom. The flag button turns the guide off and on.
 */
final class CompanionMap {
    /** What the map needs from the view it draws in. */
    interface Host {
        /** Draw again; from any thread. */
        void redraw();

        /** A button for this frame. */
        void hit(RectF r, Runnable run);

        boolean pressed(RectF r);

        void note(String message);
    }

    private static final int GOLD = Ff6Menu.GOLD, TEXT = Ff6Menu.TEXT, LABEL = Ff6Menu.LABEL, DIM = 0xFFB1B9D5,
            INK = 0xE0101626, PILL = 0xC8101626, PRESSED = 0xE82C3C8C, ROUTE = 0xFFFFD54F, ROUTE_EDGE = 0xB0261800,
            GOLD_A = 0xFFEACB6E, GOLD_B = 0xFFB98E2E, GOLD_INK = 0xFF2B1D02, FIELD_BACK = 0xFF0B122B;
    private static final String[] VEHICLES = {Lang.mark("On foot"), Lang.mark("Chocobo"), Lang.mark("Airship")};
    private static final int[] VEHICLE_COLOR = {0xFF3D8BFF, 0xFFF2C230, 0xFFDCE6F5};
    private static final int[] PIN_COLOR = {0xFF3F7CE0, 0xFF8E5CD9, 0xFFD9604C, 0xFF2FA88C, 0xFFE3B341};
    private static final String[] PIN_KIND = {Lang.mark("Town"), Lang.mark("Castle"), Lang.mark("Dungeon"),
            Lang.mark("Landmark"), Lang.mark("Chocobo stable")};
    /** Pins named first, and from how close a zoom (design px per tile). */
    private static final int[] LABEL_ORDER = {MapData.Pin.TOWN, MapData.Pin.CASTLE, MapData.Pin.DUNGEON,
            MapData.Pin.PLACE, MapData.Pin.STABLE};
    private static final float[] LABEL_ZOOM = {3, 3, 6, 6, 14};
    private static final String[] COMPASS = {Lang.mark("E"), Lang.mark("SE"), Lang.mark("S"), Lang.mark("SW"),
            Lang.mark("W"), Lang.mark("NW"), Lang.mark("N"), Lang.mark("NE")};
    private static final int PLAN_TILE = 12;                // floor plan px per tile
    private static final int ICON_LOCATE = 0, ICON_PLUS = 1, ICON_MINUS = 2, ICON_GUIDE = 3, ICON_HIDDEN = 4;
    private static final int SPOT_PIN = 0, SPOT_CHEST = 1, SPOT_EXIT = 2, SPOT_AIRSHIP = 3, SPOT_HIDDEN = 4, SPOT_GIFT = 5;
    private static final int URGENT = 0xFFE8743B, GIFT = 0xFF8E5CD9;
    private static final String BALANCE_ONLY = Lang.mark("World of Balance only");

    /** Something on the map that a tap names. */
    private static final class Spot {
        final float x, y;                                   // tiles
        final String title, detail;
        final int kind;
        float sx, sy;                                       // on screen, this frame

        Spot(float x, float y, String title, String detail, int kind, float sx, float sy) {
            this.x = x;
            this.y = y;
            this.title = title;
            this.detail = detail;
            this.kind = kind;
            this.sx = sx;
            this.sy = sy;
        }

        boolean same(Spot o) {
            return o != null && o.kind == kind && o.x == x && o.y == y && o.title.equals(title);
        }
    }

    /** Where the map leads: the guide's goal, or a place the player picked. x, y: a world tile, or -1;
     *  story, sx, sy: the room where the story goes on and its spot there (StoryGuide.Goal), or -1. */
    private static final class Target {
        final String title, hint;
        final boolean custom;
        final int world, map;
        final float x, y;
        int story = -1, sx = -1, sy = -1;

        Target(String title, String hint, boolean custom, int world, int map, float x, float y) {
            this.title = title;
            this.hint = hint;
            this.custom = custom;
            this.world = world;
            this.map = map;
            this.x = x;
            this.y = y;
        }
    }

    /** The exit toward a goal from the room the player stands in, found on the router thread; inside:
     *  no exit leads on, but the player is in the goal's place (only a scene goes further). */
    private static final class Way {
        final String key;
        final MapData.Exit exit;
        final boolean inside;

        Way(String key, MapData.Exit exit, boolean inside) {
            this.key = key;
            this.exit = exit;
            this.inside = inside;
        }
    }

    /** A route for the router thread to find: on world `world` by `vehicle`, or over `plan`. */
    private static final class Request {
        final String key, distKey;
        final MapData data;
        final MapData.Plan plan;
        final int world, vehicle, start;
        final int[] goals;

        Request(String distKey, MapData data, MapData.Plan plan, int world, int vehicle, int[] goals, int start) {
            this.key = distKey + "/" + start;
            this.distKey = distKey;
            this.data = data;
            this.plan = plan;
            this.world = world;
            this.vehicle = vehicle;
            this.goals = goals;
            this.start = start;
        }
    }

    private final CompanionView.Session session;
    private final Host host;
    private final SharedPreferences prefs;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmaps = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Typeface regular = Ff6Menu.SANS, bold = Ff6Menu.SANS_BOLD;
    private final RectF area = new RectF();
    private final List<Spot> spots = new ArrayList<>();
    private final List<RectF> labels = new ArrayList<>();
    private final Map<Integer, float[]> worldSpots = new HashMap<>();

    // the game, from the snapshot
    private boolean ready, inWorld;
    private int world, vehicle, heading = 2;
    private float px = -1, py = -1, tx, ty;                 // the player on the world map: drawn, reported (tiles)
    private int fieldMap = -1, fx, fy, fdir = 2;
    private int airX = -1, airY = -1;
    private StoryGuide.Switches switches = StoryGuide.Switches.NONE;
    private int[] party = new int[0];

    // the view
    private boolean follow = true;
    private float cx, cy, worldScale, fieldScale, unit = 1;    // the middle (tiles), px per tile (0: default)
    private float minScale = 1, maxScale = 64;              // the shown map's zoom limits, px per tile
    private int inspected = -1;
    private Spot selected;
    private long lastTap;
    private float lastTapX, lastTapY;
    private boolean showingWorld;

    // this frame's goal card
    private String far, farNote;
    private float focusX = -1, focusY = -1;
    private boolean cardShown;

    // caches
    private List<StoryGuide.Goal> goals;
    private List<MapData.Pin> pins;
    private Object pinsKey;
    private int goalsLanguage = -1;
    private volatile Bitmap plan;
    private volatile int planMap = -1;
    private volatile Way way;
    private String wayAsked = "";

    // routes, found on the router thread
    private volatile Request wanted;
    private volatile MapData.Route route;
    private volatile String routeDistKey = "", routeKey = "";
    private boolean busy;                                   // guarded by this
    private String distKey = "";                            // the router thread's
    private int[] dist;

    CompanionMap(CompanionView.Session session, Host host, SharedPreferences prefs) {
        this.session = session;
        this.host = host;
        this.prefs = prefs;
    }

    // ---- the game's state ----------------------------------------------------------------------

    void update(JSONObject s) {
        ready = s.optInt("ready") == 1;
        StoryGuide.Switches sw = StoryGuide.Switches.parse(s.optString("sw", ""));
        if (sw.known() && !sw.same(switches)) {
            switches = sw;
            goals = null;
            pins = null;
        }
        int[] actors = actors(s);
        if (!Arrays.equals(actors, party)) {
            party = actors;
            goals = null;
        }
        String mode = s.optString("mode");
        if (!ready || "battle".equals(mode)) return;
        JSONArray air = s.optJSONArray("air");
        if (air != null && air.length() == 2) {
            airX = air.optInt(0, -1);
            airY = air.optInt(1, -1);
        }
        if ("world".equals(mode)) {
            int wx = s.optInt("wx", -1), wy = s.optInt("wy", -1), w = s.optInt("wmap", -1);
            if (wx < 0 || wy < 0 || w < 0 || w > 1) return;
            boolean arrived = !inWorld || w != world || px < 0;
            inWorld = true;
            world = w;
            vehicle = Math.max(0, Math.min(2, s.optInt("veh")));
            int d = s.optInt("wdir", -1);
            if (d >= 0) heading = d & 3;
            tx = wx / 16f + 0.5f;
            ty = wy / 16f + 0.5f;
            if (arrived) {
                px = tx;
                py = ty;
                arrive();
            }
            visit(w, (wx / 16) & 255, (wy / 16) & 255);
        } else {
            int x = s.optInt("x", -1), y = s.optInt("y", -1), m = s.optInt("map", -1);
            if (x < 0 || y < 0 || x > 255 || y > 255 || m < 2) return;
            if (inWorld || m != fieldMap) arrive();
            inWorld = false;
            fieldMap = m;
            fx = x;
            fy = y;
            int d = s.optInt("dir", -1);
            if (d >= 0) fdir = d & 3;
            visit(m, x, y);
        }
    }

    private void arrive() {
        follow = true;
        inspected = -1;
        selected = null;
    }

    private static int[] actors(JSONObject s) {
        JSONArray a = s.optJSONArray("chars");
        if (a == null) return new int[0];
        int[] out = new int[a.length()];
        for (int i = 0; i < out.length; i++) {
            JSONObject o = a.optJSONObject(i);
            out[i] = o == null ? -1 : o.optInt("actor", -1);
        }
        Arrays.sort(out);
        return out;
    }

    /** The trail: each tile stepped on, with short gaps between snapshots filled in. */
    private void visit(int map, int x, int y) {
        CompanionView.Route trail = session.routes.computeIfAbsent(map, ignored -> new CompanionView.Route());
        if (!trail.tiles.isEmpty() && Math.abs(trail.x - x) + Math.abs(trail.y - y) <= 4) {
            if (trail.x == x) {
                for (int i = Math.min(trail.y, y); i < Math.max(trail.y, y); i++) trail.visit(x, i);
            } else if (trail.y == y) {
                for (int i = Math.min(trail.x, x); i < Math.max(trail.x, x); i++) trail.visit(i, y);
            }
        }
        trail.visit(x, y);
    }

    /** The map the player is on: 0 or 1 on a world map, a field map, or -1. */
    int current() {
        return inWorld ? world : fieldMap;
    }

    /** Show a map from the journal: where the player was last on it. */
    void inspect(int id) {
        CompanionView.Route trail = session.routes.get(id);
        if (id == current() || trail == null) {
            recenter();
            return;
        }
        inspected = id;
        follow = false;
        selected = null;
        cx = trail.x + 0.5f;
        cy = trail.y + 0.5f;
        host.redraw();
    }

    private void recenter() {
        inspected = -1;
        follow = true;
        selected = null;
        host.redraw();
    }

    /** Hidden treasure on the map: 2 shown with what it holds, 1 the spots only, 0 off. */
    private int hiddenMode() {
        return prefs.getInt("map_hidden", 2);
    }

    /** The story is still in the World of Balance: what's only there can still be had, for now. */
    private boolean beforeFall() {
        return switches.known() && StoryGuide.world(switches) == StoryGuide.BALANCE;
    }

    private boolean guideOn() {
        return prefs.getBoolean("map_guide", true);
    }

    private List<StoryGuide.Goal> goals() {
        if (goals == null || goalsLanguage != Lang.language()) {          // the guide's words: the language now
            goals = StoryGuide.goals(switches, party);
            goalsLanguage = Lang.language();
        }
        return goals;
    }

    private Target target(MapData data) {
        if (session.custom != null) {
            return new Target(session.customName, Lang.t("Your destination"), true, (int) session.custom[0], -1,
                    session.custom[1], session.custom[2]);
        }
        if (!guideOn()) return null;
        List<StoryGuide.Goal> list = goals();
        if (list.isEmpty()) return null;
        StoryGuide.Goal g = list.get(Math.floorMod(session.goalIndex, list.size()));
        float x = g.x, y = g.y;
        if (g.aboard) {                                     // the airship, where it's parked; flying it, nowhere
            boolean flying = inWorld && vehicle == MapData.AIRSHIP;
            if (!flying && hasAirship(g.world) && (airX > 0 || airY > 0)) {
                x = airX + 0.5f;
                y = airY + 0.5f;
            }
        } else if (x < 0 && g.map >= 0 && data != null) {
            float[] at = worldSpots.computeIfAbsent(g.world * 1000 + g.map, k -> data.worldSpot(g.world, g.map));
            if (at != null) {
                x = at[0];
                y = at[1];
            }
        }
        Target t = new Target(g.title, g.hint, false, g.world, g.map, x, y);
        t.story = g.story;
        t.sx = g.sx;
        t.sy = g.sy;
        return t;
    }

    // ---- drawing -------------------------------------------------------------------------------

    /** The map in `r`; its buttons go to the host. */
    void draw(Canvas c, RectF r, float u) {
        area.set(r);
        unit = u;
        spots.clear();
        labels.clear();
        far = farNote = null;
        focusX = focusY = -1;
        MapData data = session.maps;
        if (data != worldSpotsData) {
            worldSpots.clear();
            worldSpotsData = data;
        }
        c.save();
        Path clip = new Path();
        clip.addRoundRect(r, 10 * u, 10 * u, Path.Direction.CW);
        c.clipPath(clip);
        c.drawColor(FIELD_BACK);
        int shown = inspected >= 0 ? inspected : current();
        showingWorld = shown == 0 || shown == 1;
        if (shown < 0) {
            centered(c, r, Lang.t("Your map appears as you explore"), u);
            c.restore();
            return;
        }
        Target t = target(data);
        String[] title = title(data, shown, r, u);
        RectF chip = titleChip(title, r, u);
        labels.add(new RectF(chip.left - 6 * u, chip.top - 6 * u, chip.right + 6 * u, chip.bottom + 6 * u));
        labels.add(new RectF(r.right - 82 * u, r.top, r.right, r.top + 12 * u + 5 * 58 * u + 4 * 10 * u + 8 * u));
        if (selected != null || t != null) labels.add(new RectF(r.left, r.bottom - 160 * u, r.right, r.bottom));
        boolean moving = false;
        if (showingWorld) moving = drawWorld(c, r, u, data, shown, t);
        else drawField(c, r, u, data, shown, t);
        panel(c, chip, 14 * u, u, false);
        label(c, title[0], chip.left + 18 * u, chip.top + 34 * u, 28 * u, TEXT, Paint.Align.LEFT, bold);
        label(c, title[1], chip.left + 18 * u, chip.top + 62 * u, 20 * u, LABEL, Paint.Align.LEFT, regular);
        drawControls(c, r, u);
        cardShown = false;
        if (selected != null) drawSelection(c, r, u);
        else if (t != null) drawGoalCard(c, r, u, t);
        c.restore();
        if (moving) host.redraw();
    }

    private MapData worldSpotsData;

    // ---- the world map ----

    private float worldScale(float u, RectF r) {
        float min = Math.min(r.width(), r.height()) / 256f, max = 48 * u;
        if (worldScale <= 0) worldScale = 10 * u;
        worldScale = Math.max(min, Math.min(max, worldScale));
        minScale = min;
        maxScale = max;
        return worldScale;
    }

    /** `v` (tiles) moved by whole worlds to lie nearest `to`: the world map wraps around. */
    private static float near(float v, float to) {
        return v + 256 * Math.round((to - v) / 256);
    }

    /** Draws world w; true while the player marker is still gliding to its new spot. */
    private boolean drawWorld(Canvas c, RectF r, float u, MapData data, int w, Target t) {
        boolean live = inspected < 0 && inWorld && w == world && px >= 0, moving = false;
        if (live) {
            float dx = tx - px, dy = ty - py;
            if (Math.abs(dx) > 48 || Math.abs(dy) > 48 || Math.abs(dx) + Math.abs(dy) < 0.02f) {
                px = tx;
                py = ty;
            } else {
                px += dx * 0.3f;
                py += dy * 0.3f;
                moving = true;
            }
        }
        float s = worldScale(u, r);
        if (follow && live) {
            cx = px;
            cy = py;
        }
        float ox = r.centerX() - cx * s, oy = r.centerY() - cy * s;
        WorldArt art = session.world;
        if (art != null) {
            art.frame();
            art.drawSea(c, w, s, ox, oy, r, paint);
            Bitmap overview = art.overview(w, host::redraw);
            if (overview != null) {
                for (int kx = -1; kx <= 1; kx++) {
                    for (int ky = -1; ky <= 1; ky++) {
                        RectF dst = new RectF(ox + kx * 256 * s, oy + ky * 256 * s, ox + (kx + 1) * 256 * s, oy + (ky + 1) * 256 * s);
                        if (RectF.intersects(dst, r)) c.drawBitmap(overview, null, dst, bitmaps);
                    }
                }
            }
            if (s > WorldArt.OVERVIEW_TILE * 1.3f) {        // closer than the overview: the images themselves
                int sample = s > 20 ? 1 : 2;
                float cell = WorldArt.CELL * s;
                int c0 = (int) Math.floor((r.left - ox) / cell), c1 = (int) Math.floor((r.right - ox) / cell);
                int r0 = (int) Math.floor((r.top - oy) / cell), r1 = (int) Math.floor((r.bottom - oy) / cell);
                for (int row = r0; row <= r1; row++) {
                    for (int col = c0; col <= c1; col++) {
                        Bitmap b = art.cell(w, Math.floorMod(row, 16), Math.floorMod(col, 16), sample, host::redraw);
                        if (b == null) continue;
                        RectF dst = new RectF(ox + col * cell, oy + row * cell, ox + (col + 1) * cell, oy + (row + 1) * cell);
                        art.drawSea(c, w, s, ox, oy, dst, paint);
                        if (b != WorldArt.SEA) c.drawBitmap(b, null, dst, bitmaps);
                    }
                }
            }
        }
        drawTrail(c, r, u, s, ox, oy, session.routes.get(w), true);
        drawPins(c, r, u, s, ox, oy, data, w);
        if (live && vehicle != MapData.AIRSHIP && hasAirship(w) && (airX > 0 || airY > 0)) {
            float ax = near(airX + 0.5f, cx), ay = near(airY + 0.5f, cy);
            float sx = ox + ax * s, sy = oy + ay * s;
            airship(c, sx, sy, u);
            spots.add(new Spot(airX + 0.5f, airY + 0.5f, Lang.t("Airship"), Lang.t("Parked here"), SPOT_AIRSHIP, sx, sy));
        }
        boolean placed = t != null && t.world == w && t.x >= 0;
        if (placed && live) {
            float gx = near(t.x, px), gy = near(t.y, py);
            if (vehicle == MapData.AIRSHIP) {
                Path line = new Path();
                line.moveTo(ox + px * s, oy + py * s);
                line.lineTo(ox + gx * s, oy + gy * s);
                strokeRoute(c, line, u);
                far = Math.round(Math.hypot(gx - px, gy - py)) + "";
                farNote = Lang.f("tiles · %s", compass(gx - px, gy - py));
            } else {
                MapData.Route way = worldRoute(data, w, t);
                if (way != null) {
                    drawRoute(c, way, ox, oy, s, px, py, u);
                    far = way.steps + "";
                    farNote = Lang.f("steps · %s", compass(gx - px, gy - py));
                } else {
                    far = Math.round(Math.hypot(gx - px, gy - py)) + "";
                    farNote = Lang.f("tiles · %s", compass(gx - px, gy - py));
                    if (data != null && routeDistKey.equals(lastDistKey) && route == null) {
                        farNote += " · " + Lang.t(vehicle == MapData.CHOCOBO ? "no path by chocobo" : "no path on foot");
                    }
                }
            }
        }
        if (placed) {
            float gx = near(t.x, cx), gy = near(t.y, cy);
            goalPin(c, ox + gx * s, oy + gy * s, u);
            spots.add(new Spot(t.x, t.y, t.title, Lang.t(t.custom ? "Your destination" : "Next goal"), SPOT_PIN,
                    ox + gx * s, oy + gy * s));
            focusX = gx;
            focusY = gy;
            offscreen(c, r, u, ox + gx * s, oy + gy * s, t);
        }
        if (live) player(c, ox + px * s, oy + py * s, heading, VEHICLE_COLOR[vehicle], u);
        return moving;
    }

    private String lastDistKey = "";

    private boolean hasAirship(int w) {
        return w == 0 ? switches.map(367) && !switches.map(164) : switches.map(205);   // airship controls learned
    }

    private MapData.Route worldRoute(MapData data, int w, Target t) {
        if (data == null) return null;
        int goal = ((int) Math.floor(t.y) & 255) * 256 + ((int) Math.floor(t.x) & 255);
        int start = ((int) Math.floor(ty) & 255) * 256 + ((int) Math.floor(tx) & 255);
        String key = "w" + w + "/" + vehicle + "/" + goal;
        lastDistKey = key;
        want(new Request(key, data, null, w, vehicle, new int[] {goal}, start));
        return key.equals(routeDistKey) ? route : null;
    }

    /** The way on toward goal room `goal` from room `room` of field map `map`, once the router
     *  thread has found it; null until then. Rooms are walked through, not scenes, so where none
     *  leads to the goal and the player is in its place already, the way is to keep exploring.
     *  Otherwise it is to the place's entrance map, or out to the world map. */
    private Way way(MapData data, int map, int room, Target t, int goal) {
        int sx = t.story >= 0 ? t.sx : -1, sy = t.story >= 0 ? t.sy : -1, place = t.map;
        String key = map + "/" + room + "/" + goal + "/" + sx + "," + sy + "/" + place + "/" + data.hashCode();
        Way w = way;
        if (w != null && w.key.equals(key)) return w;
        if (!key.equals(wayAsked)) {
            wayAsked = key;
            int x = fx, y = fy;
            session.router.execute(() -> {
                MapData.Exit e = goal >= 0 ? data.exitToward(map, x, y, goal, sx, sy) : null;
                boolean inside = false;
                if (e == null && goal >= 0) {
                    inside = contains(data.area(goal), map) || (place >= 0 && contains(data.area(place), map));
                    if (!inside && place >= 0 && place != goal) e = data.exitToward(map, x, y, place, -1, -1);
                }
                if (e == null && !inside) e = data.exitToward(map, x, y, MapData.WORLD, -1, -1);
                way = new Way(key, e, inside);
                host.redraw();
            });
        }
        return null;
    }

    private static boolean contains(int[] maps, int map) {
        for (int m : maps) if (m == map) return true;
        return false;
    }

    /** Treasure left behind each pin's entrance, per pin's map; cleared with the pins. */
    private final Map<Integer, int[]> pinCounts = new HashMap<>();

    /** Treasure on field maps `maps`: {chests left, chests, hidden left, hidden, left only in the
     *  World of Balance}. Hidden ones count only while the map shows them; a chest that two
     *  versions of a map share (one switch) counts once. */
    private int[] count(MapData data, int[] maps) {
        int mode = hiddenMode();
        int[] n = new int[5];
        Set<Integer> seen = new HashSet<>();
        for (int m : maps) {
            boolean fallen = StoryGuide.balanceOnly(data, m);
            for (MapData.Chest ch : data.chests(m)) {
                if (ch.type == 0 || (ch.hidden && mode == 0) || !seen.add(ch.flag)) continue;
                tally(n, ch.hidden, switches.opened(ch.flag), fallen);
            }
            for (MapExtras.Extra e : MapExtras.on(m)) {
                if (!e.treasure() || (e.kind == MapExtras.BURIED && mode == 0)) continue;
                tally(n, e.kind == MapExtras.BURIED, e.done(switches), fallen);
            }
        }
        return n;
    }

    private static void tally(int[] n, boolean hidden, boolean taken, boolean fallen) {
        int i = hidden ? 2 : 0;
        n[i + 1]++;
        if (taken) return;
        n[i]++;
        if (fallen) n[4]++;
    }

    /** "2 chests, 1 hidden left", "all treasure found", or null where there's none. */
    private static String left(int[] n) {
        if (n[1] + n[3] == 0) return null;
        if (n[0] + n[2] == 0) return Lang.t("all treasure found");
        if (n[2] == 0) return Lang.f(n[0] == 1 ? "1 chest left" : "%d chests left", n[0]);
        if (n[0] == 0) return Lang.f("%d hidden left", n[2]);
        return Lang.f(n[0] == 1 ? "1 chest, %2$d hidden left" : "%1$d chests, %2$d hidden left", n[0], n[2]);
    }

    private void drawPins(Canvas c, RectF r, float u, float s, float ox, float oy, MapData data, int w) {
        Object key = Arrays.asList(data, session.data, w, switches, hiddenMode(), Lang.language());
        if (pins == null || !key.equals(pinsKey)) {
            pins = new ArrayList<>();
            if (data != null) pins.addAll(data.pins(w, session.data::place));
            pins.addAll(StoryGuide.landmarks(switches, w, session.data::place));
            pinsKey = key;
            pinCounts.clear();
        }
        float zoom = s / u, grow = Math.max(0.7f, Math.min(1.25f, 0.55f + zoom / 16));
        List<float[]> at = new ArrayList<>();
        for (MapData.Pin p : pins) {
            float x = ox + near(p.x, cx) * s, y = oy + near(p.y, cy) * s;
            at.add(new float[] {x, y});
            if (x < r.left - 40 * u || x > r.right + 40 * u || y < r.top - 40 * u || y > r.bottom + 40 * u) continue;
            boolean big = p.kind == MapData.Pin.TOWN || p.kind == MapData.Pin.CASTLE;
            float rad = (p.kind == MapData.Pin.STABLE ? 6 : big ? 12 : 10) * u * grow;
            int[] n = data == null ? null : pinCounts.computeIfAbsent(p.map, m -> count(data, data.area(m)));
            int left = n == null ? 0 : n[0] + n[2];
            boolean urgent = left > 0 && n[4] > 0 && beforeFall();
            String detail = Lang.t(PIN_KIND[p.kind]);
            if (left > 0) {
                detail += "  ·  " + Lang.f(left == 1 ? "1 treasure left" : "%d treasures left", left);
                if (urgent) detail += " (" + (n[4] == left ? "" : n[4] + " ") + Lang.t(BALANCE_ONLY) + ")";
            }
            Spot spot = new Spot(p.x, p.y, p.name, detail, SPOT_PIN, x, y);
            if (spot.same(selected)) ring(c, x, y, rad + 7 * u, u);
            marker(c, x, y, rad, PIN_COLOR[p.kind], p.kind, u);
            if (left > 0 && zoom >= 3) badge(c, x + rad * 0.9f, y - rad * 0.9f, left, urgent, u);
            spots.add(spot);
        }
        for (int pass = 0; pass < LABEL_ORDER.length; pass++) {
            if (zoom < LABEL_ZOOM[pass]) continue;
            for (int i = 0; i < pins.size(); i++) {
                MapData.Pin p = pins.get(i);
                if (p.kind != LABEL_ORDER[pass]) continue;
                float[] xy = at.get(i);
                float rad = (p.kind == MapData.Pin.STABLE ? 6 : 12) * u * grow;
                pillLabel(c, r, p.name, xy[0], xy[1] + rad + 6 * u, xy[1] - rad - 6 * u, u);
            }
        }
    }

    // ---- field maps ----

    private float fieldScale(float u, RectF r, MapData.Plan p) {
        float min = 8 * u, max = 64 * u;
        if (p != null) min = Math.min(min, Math.min(r.width() / (p.right - p.left), r.height() / (p.bottom - p.top)));
        if (fieldScale <= 0) fieldScale = 26 * u;
        fieldScale = Math.max(min, Math.min(max, fieldScale));
        minScale = min;
        maxScale = max;
        return fieldScale;
    }

    private void drawField(Canvas c, RectF r, float u, MapData data, int map, Target t) {
        MapData.Plan plan = data == null ? null : data.plan(map);
        boolean live = inspected < 0 && !inWorld && map == fieldMap;
        float s = fieldScale(u, r, plan);
        if (follow && live) {
            cx = fx + 0.5f;
            cy = fy + 0.5f;
        }
        float ox = r.centerX() - cx * s, oy = r.centerY() - cy * s;
        if (plan != null) {
            Bitmap b = planBitmap(plan);
            if (b != null) c.drawBitmap(b, null, new RectF(ox, oy, ox + plan.width * s, oy + plan.height * s), bitmaps);
        }
        drawTrail(c, r, u, s, ox, oy, session.routes.get(map), false);
        String here = session.data.place(map);
        MapData.Exit toward = null;
        int spotX = -1, spotY = -1;                         // the story's spot in this room, to walk to
        if (t != null && live && data != null) {
            int goal = t.story >= 0 ? t.story : t.map, room = data.areaAt(map, fx, fy);
            boolean spot = t.story >= 0 && t.sx >= 0 && data.areaAt(map, t.sx, t.sy) >= 0;
            if (goal == map && !spot) {
                far = Lang.t("Here");
                farNote = Lang.t("You've arrived");
            } else if (goal == map && (room < 0 || data.areaAt(map, t.sx, t.sy) == room)) {
                spotX = t.sx;
                spotY = t.sy;
            } else if (goal >= 0 || t.x >= 0) {
                Way w = way(data, map, room, t, goal);
                if (w != null && w.inside) {
                    far = Lang.t("Here");
                    farNote = Lang.t("Keep exploring");
                } else if (w != null) {
                    toward = w.exit;
                }
            }
        }
        if (data != null) {
            for (MapData.Exit e : data.exits(map)) {
                if (e.dest == map) continue;
                RectF box = new RectF(ox + e.x * s + 2 * u, oy + e.y * s + 2 * u, ox + (e.x + e.w) * s - 2 * u, oy + (e.y + e.h) * s - 2 * u);
                boolean lit = e == toward;
                String to = e.toWorld() ? Lang.t("World map") : session.data.place(e.dest);
                paint.setShader(null);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(lit ? 0xD0FFD54F : e.toWorld() ? 0xB04CD08A : 0x9070A8FF);
                c.drawRoundRect(box, 4 * u, 4 * u, paint);
                if (lit) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(3 * u);
                    paint.setColor(0x90FFD54F);
                    RectF glow = new RectF(box.left - 5 * u, box.top - 5 * u, box.right + 5 * u, box.bottom + 5 * u);
                    c.drawRoundRect(glow, 8 * u, 8 * u, paint);
                    paint.setStyle(Paint.Style.FILL);
                }
                float sx = box.centerX(), sy = box.centerY();
                Spot spot = new Spot(e.cx(), e.cy(), Lang.f("To %s", to), lit ? Lang.t("The way to your goal")
                        : e.toWorld() ? Lang.t("Out to the world map") : Lang.f("A way into %s", to), SPOT_EXIT, sx, sy);
                if (spot.same(selected)) ring(c, sx, sy, Math.max(box.width(), box.height()) / 2 + 6 * u, u);
                spots.add(spot);
                if (lit || e.toWorld() || !to.equals(here)) {
                    pillLabel(c, r, (lit ? "★ " : "") + to, sx, box.bottom + 6 * u, box.top - 6 * u, u);
                }
            }
            int mode = hiddenMode();
            boolean fallen = beforeFall() && StoryGuide.balanceOnly(data, map);
            float size = Math.max(14 * u, Math.min(30 * u, s * 0.72f));
            for (MapData.Chest ch : data.chests(map)) {
                if (ch.hidden && mode == 0) continue;
                boolean opened = switches.opened(ch.flag);
                float sx = ox + (ch.x + 0.5f) * s, sy = oy + (ch.y + 0.5f) * s;
                String title, detail;
                if (ch.hidden) {
                    title = mode == 1 ? Lang.t("Hidden treasure") : contents(ch);
                    detail = Lang.t(opened ? "Found" : mode == 1 ? "Something is hidden around here" : "Hidden here: search the spot");
                } else {
                    title = Lang.t(opened ? "Opened chest" : "Treasure chest");
                    detail = contents(ch) + (opened ? " · " + Lang.t("taken") : "");
                }
                if (fallen && !opened) detail += " · " + Lang.t(BALANCE_ONLY);
                Spot spot = new Spot(ch.x + 0.5f, ch.y + 0.5f, title, detail, ch.hidden ? SPOT_HIDDEN : SPOT_CHEST, sx, sy);
                if (spot.same(selected)) ring(c, sx, sy, size * 0.8f + 4 * u, u);
                if (ch.hidden) sparkle(c, sx, sy, size, opened, u);
                else chest(c, sx, sy, size, opened, u);
                spots.add(spot);
            }
            drawExtras(c, map, ox, oy, s, size, u, fallen, mode);
        }
        if (spotX >= 0 && plan != null) {
            float gx = spotX + 0.5f, gy = spotY + 0.5f, sx = ox + gx * s, sy = oy + gy * s;
            focusX = gx;
            focusY = gy;
            List<Integer> goals = new ArrayList<>();         // the spot, or beside it: an NPC stands on it
            for (int y = spotY - 1; y <= spotY + 1; y++) {
                for (int x = spotX - 1; x <= spotX + 1; x++) {
                    if (x >= 0 && y >= 0 && x < plan.width && y < plan.height && plan.walkable(x, y)) goals.add(y * plan.width + x);
                }
            }
            String dir = compass(gx - (fx + 0.5f), gy - (fy + 0.5f));
            if (Math.abs(spotX - fx) <= 1 && Math.abs(spotY - fy) <= 1) {
                far = Lang.t("Here");
                farNote = Lang.t("You've arrived");
            } else if (!goals.isEmpty()) {
                int[] g = new int[goals.size()];
                for (int i = 0; i < g.length; i++) g[i] = goals.get(i);
                String key = "s" + map + "/" + spotX + "," + spotY;
                lastDistKey = key;
                want(new Request(key, data, plan, 0, 0, g, Math.min(fy, plan.height - 1) * plan.width + Math.min(fx, plan.width - 1)));
                MapData.Route route = key.equals(routeDistKey) ? this.route : null;
                if (route != null) {
                    drawRoute(c, route, ox, oy, s, fx + 0.5f, fy + 0.5f, u);
                    far = route.steps + "";
                    farNote = Lang.f("steps · %s", dir);
                } else {
                    far = Math.round(Math.hypot(gx - (fx + 0.5f), gy - (fy + 0.5f))) + "";
                    farNote = Lang.f("tiles · %s", dir);
                }
            }
            goalPin(c, sx, sy, u);
            spots.add(new Spot(gx, gy, t.title, Lang.t("Next goal"), SPOT_PIN, sx, sy));
            offscreen(c, r, u, sx, sy, t);
        }
        if (toward != null && plan != null) {
            focusX = toward.cx();
            focusY = toward.cy();
            List<Integer> goals = new ArrayList<>();
            for (int y = toward.y; y < toward.y + toward.h; y++) {
                for (int x = toward.x; x < toward.x + toward.w; x++) {
                    if (x < plan.width && y < plan.height) goals.add(y * plan.width + x);
                }
            }
            int[] g = new int[goals.size()];
            for (int i = 0; i < g.length; i++) g[i] = goals.get(i);
            String key = "f" + map + "/" + toward.x + "," + toward.y;
            lastDistKey = key;
            want(new Request(key, data, plan, 0, 0, g, Math.min(fy, plan.height - 1) * plan.width + Math.min(fx, plan.width - 1)));
            MapData.Route way = key.equals(routeDistKey) ? route : null;
            String dir = compass(toward.cx() - (fx + 0.5f), toward.cy() - (fy + 0.5f));
            if (way != null) {
                drawRoute(c, way, ox, oy, s, fx + 0.5f, fy + 0.5f, u);
                far = way.steps + "";
                farNote = Lang.f("steps to the exit · %s", dir);
            } else {
                far = Lang.t("Exit");
                farNote = Lang.f("toward %s", dir);
            }
        }
        if (live) player(c, ox + (fx + 0.5f) * s, oy + (fy + 0.5f) * s, fdir, VEHICLE_COLOR[0], u);
    }

    /** What the treasure table doesn't list (MapExtras): buried items, chests that events run,
     *  gifts, choices and the auction's prizes. */
    private void drawExtras(Canvas c, int map, float ox, float oy, float s, float size, float u, boolean fallen, int mode) {
        for (MapExtras.Extra e : MapExtras.on(map)) {
            if (!e.shown(switches) || (e.kind == MapExtras.BURIED && mode == 0)) continue;
            boolean done = e.done(switches);
            float sx = ox + (e.x + 0.5f) * s, sy = oy + (e.y + 0.5f) * s;
            String name = extraName(e), title, detail = e.detail(switches);
            int kind;
            if (e.kind == MapExtras.BURIED) {
                title = mode == 1 ? Lang.t("Hidden treasure") : name;
                detail = done ? Lang.t("Found") : mode == 1 ? Lang.t("Something is buried around here") : detail;
                kind = SPOT_HIDDEN;
            } else if (e.kind == MapExtras.CHEST) {
                title = Lang.t(done ? "Opened chest" : "Treasure chest");
                detail = name + " · " + (done ? Lang.t("taken") : detail);
                kind = SPOT_CHEST;
            } else {
                title = name;
                if (e.prizes != null) detail = Lang.f("Still to win: %s", prizesLeft(e));
                kind = SPOT_GIFT;
            }
            if (fallen && !done) detail += " · " + Lang.t(BALANCE_ONLY);
            Spot spot = new Spot(e.x + 0.5f, e.y + 0.5f, title, detail, kind, sx, sy);
            if (spot.same(selected)) ring(c, sx, sy, size * 0.8f + 4 * u, u);
            if (kind == SPOT_HIDDEN) sparkle(c, sx, sy, size, done, u);
            else if (kind == SPOT_CHEST) chest(c, sx, sy, size, done, u);
            else gift(c, sx, sy, size, e.kind == MapExtras.CHOICE, u);
            spots.add(spot);
        }
    }

    private String extraName(MapExtras.Extra e) {
        if (e.title != null) return Lang.t(e.title);
        if (e.item >= 0) return session.data.item(e.item);
        if (e.esper >= 0) return Lang.f("%s magicite", session.data.esper(e.esper));
        if (e.gp >= 0) return Lang.f("%,d GP", e.gp);
        return Lang.t("Treasure");
    }

    private String prizesLeft(MapExtras.Extra e) {
        StringBuilder b = new StringBuilder();
        for (int[] p : e.prizes) {
            if (switches.map(p[0])) continue;
            if (b.length() > 0) b.append(", ");
            b.append(p[1] == 1 ? Lang.f("%s magicite", session.data.esper(p[2])) : session.data.item(p[2]));
        }
        return b.toString();
    }

    private String contents(MapData.Chest ch) {
        switch (ch.type) {
            case MapData.Chest.GIL: return Lang.f("%,d GP", ch.content * 100);
            case MapData.Chest.ITEM: return session.data.item(ch.content);
            case MapData.Chest.MONSTER: return Lang.t("A monster lurks inside");
            default: return Lang.t("Empty");
        }
    }

    /** The floor plan as a picture, made once per map on the router thread; null until then. */
    private Bitmap planBitmap(MapData.Plan p) {
        if (planMap == p.map) return plan;
        planMap = p.map;
        plan = null;
        session.router.execute(() -> {
            Bitmap b = renderPlan(p);
            if (planMap == p.map) {
                plan = b;
                host.redraw();
            }
        });
        return null;
    }

    private static Bitmap renderPlan(MapData.Plan p) {
        final int T = PLAN_TILE;
        Bitmap b;
        try {
            b = Bitmap.createBitmap(p.width * T, p.height * T, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError e) {
            return null;
        }
        Canvas c = new Canvas(b);
        Paint f = new Paint();
        f.setColor(0xFF2B3D6B);
        for (int y = 0; y < p.height; y++) {
            for (int x = 0; x < p.width; x++) if (p.walkable(x, y)) c.drawRect(x * T, y * T, x * T + T, y * T + T, f);
        }
        f.setColor(0x16FFFFFF);                              // a faint grid on the floor
        for (int y = 0; y < p.height; y++) {
            for (int x = 0; x < p.width; x++) {
                if (!p.walkable(x, y)) continue;
                c.drawRect(x * T, y * T, x * T + T, y * T + 1, f);
                c.drawRect(x * T, y * T, x * T + 1, y * T + T, f);
            }
        }
        f.setColor(0xFF8DAAE6);                              // walls: an edge where the floor ends
        float e = 2;
        for (int y = 0; y < p.height; y++) {
            for (int x = 0; x < p.width; x++) {
                if (!p.walkable(x, y)) continue;
                if (!p.walkable(x, y - 1)) c.drawRect(x * T, y * T, x * T + T, y * T + e, f);
                if (!p.walkable(x, y + 1)) c.drawRect(x * T, y * T + T - e, x * T + T, y * T + T, f);
                if (!p.walkable(x - 1, y)) c.drawRect(x * T, y * T, x * T + e, y * T + T, f);
                if (!p.walkable(x + 1, y)) c.drawRect(x * T + T - e, y * T, x * T + T, y * T + T, f);
            }
        }
        return b;
    }

    // ---- shared pieces ----

    /** The tiles walked this session, as small dots. */
    private void drawTrail(Canvas c, RectF r, float u, float s, float ox, float oy, CompanionView.Route trail, boolean wrap) {
        if (trail == null || s < 4 * u) return;
        int x0 = (int) Math.floor((r.left - ox) / s), x1 = (int) Math.ceil((r.right - ox) / s);
        int y0 = (int) Math.floor((r.top - oy) / s), y1 = (int) Math.ceil((r.bottom - oy) / s);
        if (!wrap) {
            x0 = Math.max(0, x0);
            y0 = Math.max(0, y0);
            x1 = Math.min(255, x1);
            y1 = Math.min(255, y1);
        }
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x70FFE7A0);
        float dot = Math.max(1.5f * u, s * 0.14f);
        for (int y = y0; y <= y1; y++) {
            int row = Math.floorMod(y, 256) * 256;
            for (int x = x0; x <= x1; x++) {
                if (trail.tiles.get(row + Math.floorMod(x, 256))) c.drawCircle(ox + (x + 0.5f) * s, oy + (y + 0.5f) * s, dot, paint);
            }
        }
    }

    /** A route's runs from the player (drawn at sx, sy tiles), joined by dotted hops through caves. */
    private void drawRoute(Canvas c, MapData.Route way, float ox, float oy, float s, float sx, float sy, float u) {
        Path line = new Path(), hops = new Path();
        float lastX = sx, lastY = sy;
        boolean first = true, cave = false;
        for (float[] run : way.runs) {
            if (run == null) {
                cave = true;
                continue;
            }
            if (run.length < 2) continue;
            float shiftX = near(run[0], lastX) - run[0], shiftY = near(run[1], lastY) - run[1];
            for (int i = 0; i + 1 < run.length; i += 2) {
                float x = run[i] + shiftX, y = run[i + 1] + shiftY;
                if (i == 0) {
                    if (first) {
                        line.moveTo(ox + sx * s, oy + sy * s);
                        first = false;
                        continue;
                    }
                    if (cave) {
                        hops.moveTo(ox + lastX * s, oy + lastY * s);
                        hops.lineTo(ox + x * s, oy + y * s);
                        line.moveTo(ox + x * s, oy + y * s);
                        cave = false;
                    } else {
                        line.lineTo(ox + x * s, oy + y * s);
                    }
                } else {
                    line.lineTo(ox + x * s, oy + y * s);
                }
                lastX = x;
                lastY = y;
            }
        }
        strokeRoute(c, line, u);
        if (!hops.isEmpty()) {
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(4 * u);
            paint.setColor(0xD0FFFFFF);
            paint.setPathEffect(new DashPathEffect(new float[] {0.1f, 10 * u}, 0));
            c.drawPath(hops, paint);
            paint.setPathEffect(null);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    private void strokeRoute(Canvas c, Path line, float u) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(10 * u);
        paint.setColor(ROUTE_EDGE);
        c.drawPath(line, paint);
        paint.setStrokeWidth(5 * u);
        paint.setColor(ROUTE);
        paint.setPathEffect(new DashPathEffect(new float[] {16 * u, 9 * u}, 0));
        c.drawPath(line, paint);
        paint.setPathEffect(null);
        paint.setStrokeCap(Paint.Cap.BUTT);
        paint.setStyle(Paint.Style.FILL);
    }

    /** Where the goal is when it is off the map's edge: a gold arrow on the edge toward it. */
    private void offscreen(Canvas c, RectF r, float u, float gx, float gy, Target t) {
        float bottom = r.bottom - 46 * u - (selected == null ? 132 * u : 120 * u);
        RectF in = new RectF(r.left + 46 * u, r.top + 110 * u, r.right - 90 * u, bottom);
        if (in.isEmpty() || in.contains(gx, gy)) return;
        float mx = in.centerX(), my = in.centerY(), dx = gx - mx, dy = gy - my;
        float kx = dx == 0 ? Float.MAX_VALUE : in.width() / 2 / Math.abs(dx), ky = dy == 0 ? Float.MAX_VALUE : in.height() / 2 / Math.abs(dy);
        float k = Math.min(kx, ky), ax = mx + dx * k, ay = my + dy * k;
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x70000000);
        c.drawCircle(ax + 2 * u, ay + 2 * u, 24 * u, paint);
        paint.setShader(new LinearGradient(0, ay - 24 * u, 0, ay + 24 * u, GOLD_A, GOLD_B, Shader.TileMode.CLAMP));
        c.drawCircle(ax, ay, 24 * u, paint);
        paint.setShader(null);
        c.save();
        c.rotate((float) Math.toDegrees(Math.atan2(dy, dx)), ax, ay);
        Path arrow = new Path();
        arrow.moveTo(ax + 13 * u, ay);
        arrow.lineTo(ax - 8 * u, ay - 10 * u);
        arrow.lineTo(ax - 3 * u, ay);
        arrow.lineTo(ax - 8 * u, ay + 10 * u);
        arrow.close();
        paint.setColor(GOLD_INK);
        c.drawPath(arrow, paint);
        c.restore();
        RectF hit = new RectF(ax - 30 * u, ay - 30 * u, ax + 30 * u, ay + 30 * u);
        host.hit(hit, this::focusGoal);
    }

    // ---- overlays ----

    /** The title chip's name and line below it: vehicle and tile, or chests left. */
    private String[] title(MapData data, int shown, RectF r, float u) {
        boolean live = inspected < 0;
        String name = session.data.place(shown), sub;
        if (shown <= 1) {
            sub = live && inWorld ? Lang.t(VEHICLES[vehicle]) + "  ·  " + (int) Math.floor(tx) + ", " + (int) Math.floor(ty)
                    : Lang.t("Where you were last");
        } else {
            sub = live ? Lang.f("Tile %1$d, %2$d", fx, fy) : Lang.t("Where you were last");
            String left = data == null ? null : left(count(data, new int[] {shown}));
            if (left != null) sub += "  ·  " + left;
        }
        float max = r.width() - 120 * u;
        return new String[] {ellipsize(name, max - 36 * u, 28 * u, bold), ellipsize(sub, max - 36 * u, 20 * u, regular)};
    }

    private RectF titleChip(String[] title, RectF r, float u) {
        float w = Math.max(measure(title[0], 28 * u, bold), measure(title[1], 20 * u, regular)) + 36 * u;
        return new RectF(r.left + 12 * u, r.top + 12 * u, r.left + 12 * u + w, r.top + 12 * u + 76 * u);
    }

    private void drawControls(Canvas c, RectF r, float u) {
        float d = 58 * u, x = r.right - 12 * u - d, y = r.top + 12 * u, gap = 10 * u;
        roundButton(c, new RectF(x, y, x + d, y + d), ICON_LOCATE, follow && inspected < 0, u, this::recenter);
        y += d + gap;
        roundButton(c, new RectF(x, y, x + d, y + d), ICON_PLUS, false, u, () -> zoomBy(1.6f));
        y += d + gap;
        roundButton(c, new RectF(x, y, x + d, y + d), ICON_MINUS, false, u, () -> zoomBy(1 / 1.6f));
        y += d + gap;
        roundButton(c, new RectF(x, y, x + d, y + d), ICON_GUIDE, guideOn(), u, this::toggleGuide);
        y += d + gap;
        roundButton(c, new RectF(x, y, x + d, y + d), ICON_HIDDEN, hiddenMode() == 2, u, this::toggleHidden);
    }

    private void toggleHidden() {
        int mode = (hiddenMode() + 2) % 3;                  // shown, then the spots only, then off
        prefs.edit().putInt("map_hidden", mode).apply();
        host.note(Lang.t(mode == 2 ? "Hidden treasure: shown, with what it holds"
                : mode == 1 ? "Hidden treasure: the spots only, no spoilers" : "Hidden treasure: off"));
        host.redraw();
    }

    private void toggleGuide() {
        boolean on = !guideOn();
        prefs.edit().putBoolean("map_guide", on).apply();
        host.note(Lang.t(on ? "Guide on: your next goal and the way there" : "Guide off: no story hints"));
        host.redraw();
    }

    private void drawGoalCard(Canvas c, RectF r, float u, Target t) {
        cardShown = true;
        float h = 112 * u;
        RectF card = new RectF(r.left + 12 * u, r.bottom - 12 * u - h, r.right - 12 * u, r.bottom - 12 * u);
        host.hit(card, this::focusGoal);
        panel(c, card, 16 * u, u, host.pressed(card));
        float bx = card.left + 52 * u, by = card.centerY();
        paint.setShader(new LinearGradient(0, by - 30 * u, 0, by + 30 * u, GOLD_A, GOLD_B, Shader.TileMode.CLAMP));
        c.drawCircle(bx, by, 30 * u, paint);
        paint.setShader(null);
        if (t.custom) pinGlyph(c, bx, by, 15 * u, GOLD_INK);
        else flagGlyph(c, bx, by, 15 * u, GOLD_INK, u);
        List<StoryGuide.Goal> list = t.custom ? null : goals();
        String chip = t.custom ? Lang.t("Clear route") : list != null && list.size() > 1
                ? (Math.floorMod(session.goalIndex, list.size()) + 1) + " / " + list.size() + "  ›" : null;
        float right = card.right - 18 * u, chipW = 0;
        if (chip != null) {
            chipW = measure(chip, 21 * u, bold) + 30 * u;
            RectF cr = new RectF(card.right - 12 * u - chipW, card.top + 10 * u, card.right - 12 * u, card.top + 48 * u);
            boolean hot = host.pressed(cr);
            paint.setColor(hot ? PRESSED : 0x40FFFFFF);
            c.drawRoundRect(cr, 19 * u, 19 * u, paint);
            label(c, chip, cr.centerX(), cr.centerY() + 7 * u, 21 * u, TEXT, Paint.Align.CENTER, bold);
            host.hit(cr, t.custom ? this::clearCustom : this::nextGoal);
        }
        float distW = 0;
        if (far != null) {
            distW = Math.max(measure(far, 32 * u, bold), measure(farNote, 18 * u, regular)) + 8 * u;
            float dy = chip != null ? card.top + 84 * u : card.top + 60 * u;
            label(c, far, right, dy, 32 * u, GOLD, Paint.Align.RIGHT, bold);
            label(c, farNote, right, dy + 24 * u, 18 * u, LABEL, Paint.Align.RIGHT, regular);
        }
        float left = card.left + 98 * u, width = right - left - Math.max(distW, chipW) - 12 * u;
        label(c, ellipsize(t.title, width, 27 * u, bold), left, card.top + 42 * u, 27 * u, TEXT, Paint.Align.LEFT, bold);
        String hint = t.x < 0 && showingWorld && !t.custom ? t.hint + " " + Lang.t("(no fixed spot on the map)") : t.hint;
        List<String> lines = wrap(hint, width, 20 * u, regular, 2);
        for (int i = 0; i < lines.size(); i++) {
            label(c, lines.get(i), left, card.top + 70 * u + i * 24 * u, 20 * u, DIM, Paint.Align.LEFT, regular);
        }
    }

    private void drawSelection(Canvas c, RectF r, float u) {
        Spot sp = selected;
        boolean mine = session.custom != null && session.custom[1] == sp.x && session.custom[2] == sp.y;
        boolean route = sp.kind == SPOT_PIN && showingWorld && inspected < 0;
        String what = Lang.t(mine ? "Clear route" : "Route here");
        float bh = 56 * u, bw = measure(what, 23 * u, bold) + 40 * u;
        float cardLeft = r.left + 12 * u, cardRight = r.right - 12 * u;
        float left = cardLeft + 22 * u, right = cardRight - 14 * u - bh - 10 * u - (route ? bw + 10 * u : 0);
        float width = right - left - 10 * u;
        String detail = sp.detail;
        if (showingWorld && inspected < 0 && inWorld && sp.kind != SPOT_AIRSHIP) {
            float dx = near(sp.x, px) - px, dy = near(sp.y, py) - py;
            detail += "  ·  " + Lang.f("%1$d tiles %2$s", Math.round(Math.hypot(dx, dy)), compass(dx, dy));
        }
        List<String> lines = wrap(detail, width, 21 * u, regular, 2);
        float h = lines.size() > 1 ? 130 * u : 104 * u;
        RectF card = new RectF(cardLeft, r.bottom - 12 * u - h, cardRight, r.bottom - 12 * u);
        panel(c, card, 16 * u, u, false);
        host.hit(card, () -> focusOn(sp));                  // the card: show that spot
        float top = card.centerY() - bh / 2;
        RectF close = new RectF(cardRight - 14 * u - bh, top, cardRight - 14 * u, top + bh);
        pillButton(c, close, "✕", u);
        host.hit(close, () -> {
            selected = null;
            host.redraw();
        });
        if (route) {
            RectF go = new RectF(close.left - 10 * u - bw, top, close.left - 10 * u, top + bh);
            pillButton(c, go, what, u);
            host.hit(go, mine ? this::clearCustom : () -> routeTo(sp));
        }
        label(c, ellipsize(sp.title, width, 28 * u, bold), left, card.top + 44 * u, 28 * u, TEXT, Paint.Align.LEFT, bold);
        for (int i = 0; i < lines.size(); i++) {
            label(c, lines.get(i), left, card.top + 78 * u + i * 26 * u, 21 * u, DIM, Paint.Align.LEFT, regular);
        }
    }

    private void routeTo(Spot sp) {
        session.custom = new float[] {world, sp.x, sp.y};
        session.customName = sp.title;
        selected = null;
        host.note(Lang.f("Route to %s", sp.title));
        host.redraw();
    }

    private void clearCustom() {
        session.custom = null;
        selected = null;
        host.note(Lang.t(guideOn() ? "Back to the guide's goal" : "Route cleared"));
        host.redraw();
    }

    private void nextGoal() {
        session.goalIndex++;
        host.redraw();
    }

    private void focusOn(Spot sp) {
        follow = false;
        cx = showingWorld ? near(sp.x, cx) : sp.x;
        cy = showingWorld ? near(sp.y, cy) : sp.y;
        host.redraw();
    }

    private void focusGoal() {
        if (focusX < 0) return;
        follow = false;
        cx = focusX;
        cy = focusY;
        host.redraw();
    }

    // ---- gestures (the host passes those that start on the map but not on a button) ----

    RectF area() {
        return area;
    }

    void pan(float dx, float dy) {
        float s = showingWorld ? worldScale : fieldScale;
        if (s <= 0) return;
        follow = false;
        cx -= dx / s;
        cy -= dy / s;
        if (showingWorld) {
            cx = Math.floorMod((int) Math.floor(cx * 64), 256 * 64) / 64f;
            cy = Math.floorMod((int) Math.floor(cy * 64), 256 * 64) / 64f;
        } else {
            cx = Math.max(0, Math.min(128, cx));
            cy = Math.max(0, Math.min(128, cy));
        }
        host.redraw();
    }

    /** Pinch: zoom by `factor` keeping the spot under fx, fy in place. */
    void zoom(float factor, float fx, float fy) {
        float before = showingWorld ? worldScale : fieldScale;
        if (before <= 0) return;
        float after = Math.max(minScale, Math.min(maxScale, before * factor));
        if (showingWorld) worldScale = after;
        else fieldScale = after;
        if (Math.abs(fx - area.centerX()) + Math.abs(fy - area.centerY()) > 40 * unit) follow = false;
        if (!follow) {                                      // the spot under the fingers stays put
            float tileX = cx + (fx - area.centerX()) / before, tileY = cy + (fy - area.centerY()) / before;
            cx = tileX - (fx - area.centerX()) / after;
            cy = tileY - (fy - area.centerY()) / after;
        }
        host.redraw();
    }

    private void zoomBy(float factor) {
        zoom(factor, area.centerX(), area.centerY());
    }

    /** A tap on the map: name what is there (a second tap soon after zooms in). */
    void tap(float x, float y) {
        long now = SystemClock.uptimeMillis();
        if (now - lastTap < 320 && Math.hypot(x - lastTapX, y - lastTapY) < 60 * unit) {
            lastTap = 0;
            zoom(2, x, y);
            return;
        }
        lastTap = now;
        lastTapX = x;
        lastTapY = y;
        Spot best = null;
        float bestD = 40 * unit;
        for (Spot sp : spots) {
            float d = (float) Math.hypot(sp.sx - x, sp.sy - y);
            if (d < bestD) {
                best = sp;
                bestD = d;
            }
        }
        selected = best;
        host.redraw();
    }

    // ---- the router thread ----

    private void want(Request r) {
        if (r.key.equals(routeKey)) return;
        Request w = wanted;
        if (w != null && w.key.equals(r.key)) return;
        wanted = r;
        synchronized (this) {
            if (busy) return;
            busy = true;
        }
        session.router.execute(this::findRoutes);
    }

    private void findRoutes() {
        while (true) {
            Request r = wanted;
            try {
                MapData.Grid g = r.plan != null ? MapData.fieldGrid(r.plan) : r.data.worldGrid(r.world, r.vehicle);
                if (!r.distKey.equals(distKey) || dist == null) {
                    dist = MapData.distances(g, r.goals);
                    distKey = r.distKey;
                }
                route = MapData.route(g, dist, r.start);
            } catch (RuntimeException e) {
                route = null;
            }
            routeDistKey = r.distKey;
            routeKey = r.key;
            host.redraw();
            synchronized (this) {
                if (wanted == r) {
                    busy = false;
                    return;
                }
            }
        }
    }

    // ---- shapes and text -----------------------------------------------------------------------

    private void panel(Canvas c, RectF r, float rad, float u, boolean hot) {
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(null);
        paint.setColor(0x50000000);
        c.drawRoundRect(r.left + 2 * u, r.top + 3 * u, r.right + 2 * u, r.bottom + 3 * u, rad, rad, paint);
        paint.setColor(hot ? PRESSED : INK);
        c.drawRoundRect(r, rad, rad, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f * u);
        paint.setColor(0x55FFFFFF);
        c.drawRoundRect(r, rad, rad, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void roundButton(Canvas c, RectF r, int icon, boolean lit, float u, Runnable run) {
        boolean hot = host.pressed(r);
        float x = r.centerX(), y = r.centerY(), rad = r.width() / 2;
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x50000000);
        c.drawCircle(x + 2 * u, y + 3 * u, rad, paint);
        paint.setColor(hot ? PRESSED : INK);
        c.drawCircle(x, y, rad, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth((lit ? 2.5f : 1.5f) * u);
        paint.setColor(lit ? GOLD : 0x55FFFFFF);
        c.drawCircle(x, y, rad, paint);
        int color = lit ? GOLD : TEXT;
        paint.setColor(color);
        paint.setStrokeWidth(3.5f * u);
        paint.setStrokeCap(Paint.Cap.ROUND);
        float k = 11 * u;
        switch (icon) {
            case ICON_LOCATE:
                c.drawCircle(x, y, k * 0.85f, paint);
                c.drawLine(x, y - k * 1.45f, x, y - k * 0.85f, paint);
                c.drawLine(x, y + k * 0.85f, x, y + k * 1.45f, paint);
                c.drawLine(x - k * 1.45f, y, x - k * 0.85f, y, paint);
                c.drawLine(x + k * 0.85f, y, x + k * 1.45f, y, paint);
                paint.setStyle(Paint.Style.FILL);
                c.drawCircle(x, y, k * 0.3f, paint);
                break;
            case ICON_PLUS:
                c.drawLine(x - k, y, x + k, y, paint);
                c.drawLine(x, y - k, x, y + k, paint);
                break;
            case ICON_MINUS:
                c.drawLine(x - k, y, x + k, y, paint);
                break;
            case ICON_GUIDE:
                flagGlyph(c, x, y, k * 1.2f, color, u);
                break;
            case ICON_HIDDEN:
                sparkleGlyph(c, x, y, k * 1.15f, hiddenMode(), color, u);
                break;
        }
        paint.setStrokeCap(Paint.Cap.BUTT);
        paint.setStyle(Paint.Style.FILL);
        host.hit(r, run);
    }

    private void pillButton(Canvas c, RectF r, String s, float u) {
        boolean hot = host.pressed(r);
        float rad = r.height() / 2;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, hot ? GOLD_B : GOLD_A, hot ? GOLD_A : GOLD_B, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, paint);
        paint.setShader(null);
        label(c, s, r.centerX(), r.centerY() + 8 * u, 23 * u, GOLD_INK, Paint.Align.CENTER, bold);
    }

    /** A flag: the guide. */
    private void flagGlyph(Canvas c, float x, float y, float k, int color, float u) {
        paint.setShader(null);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(Math.max(2.5f * u, k * 0.22f));
        c.drawLine(x - k * 0.55f, y - k, x - k * 0.55f, y + k, paint);
        paint.setStyle(Paint.Style.FILL);
        Path f = new Path();
        f.moveTo(x - k * 0.5f, y - k);
        f.lineTo(x + k * 0.8f, y - k * 0.55f);
        f.lineTo(x - k * 0.5f, y - k * 0.05f);
        f.close();
        c.drawPath(f, paint);
        paint.setStrokeCap(Paint.Cap.BUTT);
    }

    /** A map pin: a chosen destination. */
    private void pinGlyph(Canvas c, float x, float y, float k, int color) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        Path p = new Path();
        p.addCircle(x, y - k * 0.35f, k * 0.6f, Path.Direction.CW);
        p.moveTo(x - k * 0.5f, y);
        p.lineTo(x + k * 0.5f, y);
        p.lineTo(x, y + k);
        p.close();
        c.drawPath(p, paint);
    }

    /** A place's marker: a colored disc with a white ring and its kind's glyph. */
    private void marker(Canvas c, float x, float y, float rad, int color, int kind, float u) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x60000000);
        c.drawCircle(x + 1.5f * u, y + 2 * u, rad + 2 * u, paint);
        paint.setColor(0xFFFFFFFF);
        c.drawCircle(x, y, rad + 2 * u, paint);
        paint.setColor(color);
        c.drawCircle(x, y, rad, paint);
        if (rad < 8 * u) return;
        paint.setColor(0xFFFFFFFF);
        float k = rad * 0.5f;
        Path p = new Path();
        switch (kind) {
            case MapData.Pin.TOWN:                          // a house
                p.moveTo(x, y - k * 1.1f);
                p.lineTo(x + k, y - k * 0.1f);
                p.lineTo(x + k * 0.75f, y - k * 0.1f);
                p.lineTo(x + k * 0.75f, y + k * 0.9f);
                p.lineTo(x - k * 0.75f, y + k * 0.9f);
                p.lineTo(x - k * 0.75f, y - k * 0.1f);
                p.lineTo(x - k, y - k * 0.1f);
                p.close();
                break;
            case MapData.Pin.CASTLE:                        // a tower with battlements
                p.addRect(x - k * 0.8f, y - k * 0.45f, x + k * 0.8f, y + k * 0.95f, Path.Direction.CW);
                for (int i = 0; i < 3; i++) {
                    float bx = x - k * 0.8f + i * k * 0.6f;
                    p.addRect(bx, y - k, bx + k * 0.4f, y - k * 0.4f, Path.Direction.CW);
                }
                break;
            case MapData.Pin.DUNGEON:                       // a mountain
                p.moveTo(x - k * 1.1f, y + k * 0.85f);
                p.lineTo(x - k * 0.2f, y - k * 0.95f);
                p.lineTo(x + k * 0.25f, y - k * 0.2f);
                p.lineTo(x + k * 0.5f, y - k * 0.5f);
                p.lineTo(x + k * 1.1f, y + k * 0.85f);
                p.close();
                break;
            default:
                p.addCircle(x, y, k * 0.45f, Path.Direction.CW);
        }
        c.drawPath(p, paint);
    }

    private void ring(Canvas c, float x, float y, float rad, float u) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3 * u);
        paint.setColor(GOLD);
        c.drawCircle(x, y, rad, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    /** The goal: a gold pin standing on a ring. */
    private void goalPin(Canvas c, float x, float y, float u) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3 * u);
        paint.setColor(0xB0FFD54F);
        c.drawOval(new RectF(x - 18 * u, y - 7 * u, x + 18 * u, y + 7 * u), paint);
        paint.setStyle(Paint.Style.FILL);
        Path p = new Path();
        float top = y - 46 * u, rad = 16 * u;
        p.addCircle(x, top + rad, rad, Path.Direction.CW);
        p.moveTo(x - rad * 0.82f, top + rad * 1.55f);
        p.lineTo(x + rad * 0.82f, top + rad * 1.55f);
        p.lineTo(x, y);
        p.close();
        c.save();
        c.translate(2 * u, 3 * u);
        paint.setColor(0x70000000);
        c.drawPath(p, paint);
        c.restore();
        paint.setShader(new LinearGradient(0, top, 0, y, GOLD_A, GOLD_B, Shader.TileMode.CLAMP));
        c.drawPath(p, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2 * u);
        paint.setColor(0xFFFFF4D0);
        c.drawPath(p, paint);
        paint.setStyle(Paint.Style.FILL);
        flagGlyph(c, x, top + rad, rad * 0.62f, GOLD_INK, u);
    }

    /** The player: a disc in the vehicle's color with an arrow, and a soft cone the way they face. */
    private void player(Canvas c, float x, float y, int dir, int color, float u) {
        float angle = dir * 90 - 90;                        // 0 up, 1 right, 2 down, 3 left
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x403D8BFF);
        c.drawArc(new RectF(x - 46 * u, y - 46 * u, x + 46 * u, y + 46 * u), angle - 32, 64, true, paint);
        paint.setColor(0x60000000);
        c.drawCircle(x + 1.5f * u, y + 2.5f * u, 15 * u, paint);
        paint.setColor(0xFFFFFFFF);
        c.drawCircle(x, y, 15 * u, paint);
        paint.setColor(color);
        c.drawCircle(x, y, 11.5f * u, paint);
        c.save();
        c.rotate(dir * 90, x, y);
        Path a = new Path();
        a.moveTo(x, y - 8 * u);
        a.lineTo(x + 6 * u, y + 6 * u);
        a.lineTo(x, y + 3 * u);
        a.lineTo(x - 6 * u, y + 6 * u);
        a.close();
        paint.setColor(color == VEHICLE_COLOR[2] ? 0xFF1E2A44 : 0xFFFFFFFF);
        c.drawPath(a, paint);
        c.restore();
    }

    /** The parked airship: a small hull under a balloon. */
    private void airship(Canvas c, float x, float y, float u) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x60000000);
        c.drawCircle(x + 1.5f * u, y + 2 * u, 15 * u, paint);
        paint.setColor(0xFF1E2A44);
        c.drawCircle(x, y, 15 * u, paint);
        paint.setColor(0xFFDCE6F5);
        c.drawOval(new RectF(x - 9 * u, y - 10 * u, x + 9 * u, y - 1 * u), paint);
        Path hull = new Path();
        hull.moveTo(x - 10 * u, y + 2 * u);
        hull.lineTo(x + 10 * u, y + 2 * u);
        hull.lineTo(x + 6 * u, y + 8 * u);
        hull.lineTo(x - 6 * u, y + 8 * u);
        hull.close();
        paint.setColor(0xFFC89A5A);
        c.drawPath(hull, paint);
    }

    /** Hidden treasure: a four-pointed sparkle, gray once found. */
    private void sparkle(Canvas c, float x, float y, float size, boolean found, float u) {
        float k = size * (found ? 0.42f : 0.55f);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        if (!found) {
            paint.setColor(0x55FFE9A8);
            c.drawCircle(x, y, k * 1.15f, paint);
        }
        Path star = starPath(x, y, k);
        paint.setColor(0x70000000);
        c.save();
        c.translate(u, 2 * u);
        c.drawPath(star, paint);
        c.restore();
        paint.setColor(found ? 0xC0808A9C : 0xFFFFE07A);
        c.drawPath(star, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f * u);
        paint.setColor(found ? 0xC0404858 : 0xFF7A4E08);
        c.drawPath(star, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private static Path starPath(float x, float y, float k) {
        Path p = new Path();
        float in = k * 0.32f;
        p.moveTo(x, y - k);
        p.lineTo(x + in, y - in);
        p.lineTo(x + k, y);
        p.lineTo(x + in, y + in);
        p.lineTo(x, y + k);
        p.lineTo(x - in, y + in);
        p.lineTo(x - k, y);
        p.lineTo(x - in, y - in);
        p.close();
        return p;
    }

    /** The hidden-treasure button: a filled sparkle (shown with contents), an outline (spots
     *  only), or struck through (off). */
    private void sparkleGlyph(Canvas c, float x, float y, float k, int mode, int color, float u) {
        Path star = starPath(x, y, k);
        paint.setColor(mode == 0 ? DIM : color);
        paint.setStyle(mode == 2 ? Paint.Style.FILL : Paint.Style.STROKE);
        paint.setStrokeWidth(2.5f * u);
        paint.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(star, paint);
        if (mode == 0) {
            paint.setStyle(Paint.Style.STROKE);
            c.drawLine(x - k, y + k, x + k, y - k, paint);
        }
        paint.setStrokeJoin(Paint.Join.MITER);
    }

    /** A gift someone gives (or sells); with a warning dot where taking it loses something else. */
    private void gift(Canvas c, float x, float y, float size, boolean choice, float u) {
        float w = size * 0.86f, h = size * 0.74f;
        RectF box = new RectF(x - w / 2, y - h / 2 + h * 0.12f, x + w / 2, y + h / 2 + h * 0.12f);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x60000000);
        c.drawRoundRect(box.left + u, box.top + 2 * u, box.right + u, box.bottom + 2 * u, 3 * u, 3 * u, paint);
        paint.setColor(GIFT);
        c.drawRoundRect(box, 3 * u, 3 * u, paint);
        paint.setColor(0xFFFFE08A);
        c.drawRect(x - w * 0.09f, box.top, x + w * 0.09f, box.bottom, paint);
        c.drawRect(box.left, box.top + h * 0.22f, box.right, box.top + h * 0.36f, paint);
        c.drawOval(new RectF(x - w * 0.42f, box.top - h * 0.3f, x - w * 0.04f, box.top + h * 0.06f), paint);
        c.drawOval(new RectF(x + w * 0.04f, box.top - h * 0.3f, x + w * 0.42f, box.top + h * 0.06f), paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f * u);
        paint.setColor(0xFF2A1450);
        c.drawRoundRect(box, 3 * u, 3 * u, paint);
        paint.setStyle(Paint.Style.FILL);
        if (!choice) return;
        float d = Math.max(7 * u, size * 0.26f), bx = box.right, by = box.top;
        paint.setColor(0xFFFFFFFF);
        c.drawCircle(bx, by, d + 1.5f * u, paint);
        paint.setColor(URGENT);
        c.drawCircle(bx, by, d, paint);
        label(c, "!", bx, by + d * 0.42f, d * 1.3f, 0xFFFFFFFF, Paint.Align.CENTER, bold);
    }

    /** A count on a pin: treasure left inside; orange when some of it is only in this world. */
    private void badge(Canvas c, float x, float y, int n, boolean urgent, float u) {
        String s = n > 99 ? "99+" : String.valueOf(n);
        float size = 15 * u, h = 22 * u, w = Math.max(h, measure(s, size, bold) + 12 * u);
        RectF r = new RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x60000000);
        c.drawRoundRect(r.left + u, r.top + 2 * u, r.right + u, r.bottom + 2 * u, h / 2, h / 2, paint);
        paint.setColor(0xFFFFFFFF);
        c.drawRoundRect(r.left - 1.5f * u, r.top - 1.5f * u, r.right + 1.5f * u, r.bottom + 1.5f * u, h / 2 + 1.5f * u, h / 2 + 1.5f * u, paint);
        paint.setColor(urgent ? URGENT : GOLD_A);
        c.drawRoundRect(r, h / 2, h / 2, paint);
        label(c, s, x, y + size * 0.36f, size, urgent ? 0xFFFFFFFF : GOLD_INK, Paint.Align.CENTER, bold);
    }

    private void chest(Canvas c, float x, float y, float size, boolean opened, float u) {
        float w = size, h = size * 0.75f;
        RectF box = new RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x60000000);
        c.drawRoundRect(box.left + u, box.top + 2 * u, box.right + u, box.bottom + 2 * u, 3 * u, 3 * u, paint);
        if (opened) {
            paint.setColor(0xB0606878);
            c.drawRoundRect(box, 3 * u, 3 * u, paint);
            paint.setColor(0xB0A0A8B8);
            c.drawRect(box.left, box.top, box.right, box.top + h * 0.3f, paint);
            return;
        }
        paint.setShader(new LinearGradient(0, box.top, 0, box.bottom, 0xFFD9A24A, 0xFF8E5A1E, Shader.TileMode.CLAMP));
        c.drawRoundRect(box, 3 * u, 3 * u, paint);
        paint.setShader(null);
        paint.setColor(0xFFFFE08A);
        c.drawRect(box.left, box.top + h * 0.38f, box.right, box.top + h * 0.5f, paint);
        c.drawRect(x - w * 0.1f, box.top + h * 0.3f, x + w * 0.1f, box.top + h * 0.62f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f * u);
        paint.setColor(0xFF4A2C08);
        c.drawRoundRect(box, 3 * u, 3 * u, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    /** A name in a dark pill below a marker (or above it if that is taken); skipped where it would
     *  cover another name. */
    private void pillLabel(Canvas c, RectF r, String s, float x, float below, float above, float u) {
        float size = 19 * u, w = measure(s, size, bold) + 18 * u, h = 30 * u;
        RectF at = null;
        for (float top : new float[] {below, above - h}) {
            RectF cand = new RectF(x - w / 2, top, x + w / 2, top + h);
            if (cand.left < r.left + 4 * u || cand.right > r.right - 4 * u || cand.top < r.top || cand.bottom > r.bottom) continue;
            boolean free = true;
            for (RectF o : labels) {
                if (RectF.intersects(o, cand)) {
                    free = false;
                    break;
                }
            }
            if (free) {
                at = cand;
                break;
            }
        }
        if (at == null) return;
        labels.add(at);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(PILL);
        c.drawRoundRect(at, h / 2, h / 2, paint);
        label(c, s, at.centerX(), at.centerY() + size * 0.36f, size, TEXT, Paint.Align.CENTER, bold);
    }

    private void centered(Canvas c, RectF r, String s, float u) {
        label(c, s, r.centerX(), r.centerY(), 28 * u, DIM, Paint.Align.CENTER, regular);
    }

    private static String compass(float dx, float dy) {
        if (Math.abs(dx) + Math.abs(dy) < 0.5f) return Lang.t("here");
        double a = Math.toDegrees(Math.atan2(dy, dx));
        return Lang.t(COMPASS[(int) Math.floorMod(Math.round(a / 45), 8L)]);
    }

    private void label(Canvas c, String s, float x, float y, float size, int color, Paint.Align align, Typeface face) {
        text.setTypeface(face);
        text.setTextSize(size);
        text.setTextAlign(align);
        if (color != GOLD_INK) {
            text.setColor(0xA0000000);
            c.drawText(s, x + size * 0.05f, y + size * 0.05f, text);
        }
        text.setColor(color);
        c.drawText(s, x, y, text);
    }

    private float measure(String s, float size, Typeface face) {
        text.setTypeface(face);
        text.setTextSize(size);
        return text.measureText(s);
    }

    private String ellipsize(String s, float width, float size, Typeface face) {
        if (width <= 0 || measure(s, size, face) <= width) return s;
        int n = s.length();
        while (n > 0 && text.measureText(s.substring(0, n) + "…") > width) n--;
        return s.substring(0, n) + "…";
    }

    /** `s` broken into at most `max` lines of `width`, the last one cut short if needed. */
    private List<String> wrap(String s, float width, float size, Typeface face, int max) {
        List<String> lines = new ArrayList<>();
        if (s == null || s.isEmpty() || width <= 0) return lines;
        String[] words = s.split(" ");
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            String next = line.length() == 0 ? words[i] : line + " " + words[i];
            if (measure(next, size, face) <= width || line.length() == 0) {
                line.setLength(0);
                line.append(next);
                continue;
            }
            if (lines.size() == max - 1) {
                StringBuilder rest = new StringBuilder(line);
                for (int k = i; k < words.length; k++) rest.append(' ').append(words[k]);
                lines.add(ellipsize(rest.toString(), width, size, face));
                return lines;
            }
            lines.add(line.toString());
            line.setLength(0);
            line.append(words[i]);
        }
        if (line.length() > 0) lines.add(ellipsize(line.toString(), width, size, face));
        return lines;
    }
}
