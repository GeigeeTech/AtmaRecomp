package com.ff6recomp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Live second-screen panels with four bottom tabs.
 *
 * The game thread writes a JSON snapshot ten times a second (src/host/ff6_companion.c); this view
 * polls it on the UI thread and redraws when it changes. FF6's menu look: blue windows with a
 * light frame, white text, cyan labels.
 */
final class CompanionView extends View {
    interface SnapshotSource {
        /** The latest snapshot (UTF-8 JSON), or null before the game core runs. */
        byte[] state();
    }

    private static final String[] NAMES = {"Terra", "Locke", "Cyan", "Shadow", "Edgar", "Sabin", "Celes",
            "Strago", "Relm", "Setzer", "Mog", "Gau", "Gogo", "Umaro"};
    private static final String[] TABS = {"Map", "Party", "Item", "Journal"};
    private static final String[] SLOTS = {"Right hand", "Left hand", "Head", "Body", "Relic 1", "Relic 2"};
    private static final String[] STATS = {"Vigor", "Speed", "Stamina", "Magic"};
    private static final int MAP = 0, PARTY = 1, ITEMS = 2, JOURNAL = 3;
    private static final int WIN_TOP = 0xFF2A3C94, WIN_BOTTOM = 0xFF0E164A, FRAME = 0xFFCDD2EC,
            FRAME_DARK = 0xFF46508C, LABEL = 0xFF7FD3FF, TEXT = 0xFFFFFFFF, DIM = 0xFF9AA2C8,
            HP_BAR = 0xFF66E08A, HP_LOW = 0xFFFFB347, HP_CRIT = 0xFFFF6B6B, MP_BAR = 0xFF6AB8FF,
            BAR_BACK = 0xFF0A0F2E, PRESSED = 0xFF4E64C8;

    private final SnapshotSource snapshots;
    private final Session session;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Action> actions = new ArrayList<>();
    private final ScaleGestureDetector pinch;
    private final int touchSlop;
    private final RectF mapRect = new RectF(), listRect = new RectF();
    private String last = "";
    private JSONObject state;
    private int map = -1, tileX, tileY, facing, inspectedMap = -1, member = -1;
    private float centerX, centerY, zoom = 1, scroll, maxScroll, unit;
    private float downX, downY, lastX, lastY;
    private boolean follow = true, mapGesture, listGesture, dragged;

    static final class Session {
        final Map<Integer, Route> routes = new LinkedHashMap<>();
        volatile CompanionData data = new CompanionData();
        int tab = MAP;
        private boolean loading;

        void load(String gameDir) {
            if (loading) return;
            loading = true;
            new Thread(() -> data = CompanionData.load(gameDir), "FF6 companion data").start();
        }
    }

    private static final class Route {
        final BitSet tiles = new BitSet(256 * 256);
        int x, y;

        void visit(int x, int y) {
            tiles.set(y * 256 + x);
            this.x = x;
            this.y = y;
        }
    }

    private static final class Action {
        final RectF rect;
        final Runnable run;

        Action(RectF rect, Runnable run) {
            this.rect = rect;
            this.run = run;
        }
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refresh();
            postDelayed(this, 100);
        }
    };

    CompanionView(Context c, SnapshotSource snapshots, Session session) {
        super(c);
        this.snapshots = snapshots;
        this.session = session;
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        pinch = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                changeZoom(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        setBackgroundColor(Color.BLACK);
        text.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
    }

    void start() {
        removeCallbacks(poll);
        post(poll);
    }

    void stop() {
        removeCallbacks(poll);
    }

    private void refresh() {
        byte[] b = snapshots.state();
        if (b == null) return;
        String s = new String(b, StandardCharsets.UTF_8);
        if (s.equals(last)) return;
        last = s;
        try {
            state = new JSONObject(s);
        } catch (org.json.JSONException e) {
            state = null;
        }
        updateRoute();
        invalidate();
    }

    private void updateRoute() {
        if (state == null || chars().length() == 0) return;
        int x = state.optInt("x", -1), y = state.optInt("y", -1);
        if (x < 0 || y < 0 || x > 255 || y > 255) return;
        int next = state.optInt("map");
        if (next != map) {
            map = next;
            inspectedMap = -1;
            follow = true;
        }
        tileX = x;
        tileY = y;
        facing = state.optInt("dir");
        Route route = session.routes.computeIfAbsent(map, ignored -> new Route());
        if (!route.tiles.isEmpty() && Math.abs(route.x - x) + Math.abs(route.y - y) <= 4) {
            int fromX = route.x, fromY = route.y;
            if (fromX == x) {
                for (int i = Math.min(fromY, y); i < Math.max(fromY, y); i++) route.visit(x, i);
            } else if (fromY == y) {
                for (int i = Math.min(fromX, x); i < Math.max(fromX, x); i++) route.visit(i, y);
            }
        }
        route.visit(x, y);
        if (follow) {
            centerX = x;
            centerY = y;
        }
    }

    // ---- drawing ------------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), u = Math.min(w, h) / 100f, m = 2.2f * u;
        unit = u;
        actions.clear();
        mapRect.setEmpty();
        listRect.setEmpty();
        RectF tabs = new RectF(m, h - m - 10 * u, w - m, h - m);
        RectF panel = new RectF(m, m, w - m, tabs.top - m);
        switch (session.tab) {
            case MAP: drawMap(c, panel, u); break;
            case PARTY: drawParty(c, panel, u); break;
            case ITEMS: drawItems(c, panel, u); break;
            case JOURNAL: drawJournal(c, panel, u); break;
        }
        drawTabs(c, tabs, u);
    }

    private void drawTabs(Canvas c, RectF r, float u) {
        float gap = 1.2f * u, width = (r.width() - (TABS.length - 1) * gap) / TABS.length;
        for (int i = 0; i < TABS.length; i++) {
            int tab = i;
            float left = r.left + i * (width + gap);
            RectF rect = new RectF(left, r.top, left + width, r.bottom);
            button(c, rect, TABS[i], u, session.tab == i, () -> select(tab));
        }
    }

    private void select(int tab) {
        if (session.tab != tab) {
            session.tab = tab;
            member = -1;
            scroll = 0;
        }
        invalidate();
    }

    private void button(Canvas c, RectF r, String title, float u, boolean selected, Runnable run) {
        window(c, r, u, selected);
        label(c, title, r.centerX(), r.centerY() + 1.25f * u, 3.5f * u,
                selected ? LABEL : TEXT, Paint.Align.CENTER);
        actions.add(new Action(r, run));
    }

    private void window(Canvas c, RectF r, float u, boolean pressed) {
        float rad = 1.4f * u;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, pressed ? PRESSED : WIN_TOP, WIN_BOTTOM, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(0.5f * u);
        paint.setColor(FRAME);
        c.drawRoundRect(r, rad, rad, paint);
        paint.setStrokeWidth(0.18f * u);
        paint.setColor(FRAME_DARK);
        RectF in = new RectF(r.left + 0.6f * u, r.top + 0.6f * u, r.right - 0.6f * u, r.bottom - 0.6f * u);
        c.drawRoundRect(in, rad * 0.7f, rad * 0.7f, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void label(Canvas c, String s, float x, float y, float size, int color, Paint.Align align) {
        text.setTextSize(size);
        text.setTextAlign(align);
        text.setColor(0xC0000000);
        c.drawText(s, x + size * 0.07f, y + size * 0.07f, text);     // FF6's text shadow
        text.setColor(color);
        c.drawText(s, x, y, text);
    }

    private JSONArray chars() {
        JSONArray a = state == null ? null : state.optJSONArray("chars");
        return a == null ? new JSONArray() : a;
    }

    private void drawMap(Canvas c, RectF r, float u) {
        window(c, r, u, false);
        int shown = inspectedMap >= 0 ? inspectedMap : map;
        Route route = session.routes.get(shown);
        if (route == null) {
            empty(c, r, "Load or start a game to show your route", u);
            return;
        }
        float x = r.left + 2.5f * u;
        label(c, session.data.place(shown), x, r.top + 5.5f * u, 4.4f * u, TEXT, Paint.Align.LEFT);
        String position = inspectedMap >= 0 ? "Last visited tile " + route.x + ", " + route.y
                : "Area " + map + "  ·  Tile " + tileX + ", " + tileY;
        label(c, position, x, r.top + 10.1f * u, 3.1f * u, LABEL, Paint.Align.LEFT);
        if (!follow) {
            button(c, new RectF(r.right - 25 * u, r.top + 2 * u, r.right - 2 * u, r.top + 10 * u),
                    "Recenter", u, false, this::recenter);
        }
        mapRect.set(r.left + 2 * u, r.top + 12 * u, r.right - 2 * u, r.bottom - 2 * u);
        c.save();
        c.clipRect(mapRect);
        c.drawColor(0xFF0B122B);
        float size = tileSize(), mx = mapRect.centerX(), my = mapRect.centerY();
        float dx = mx - centerX * size, dy = my - centerY * size;
        paint.setColor(0xFF23335C);
        paint.setStrokeWidth(Math.max(1, 0.1f * u));
        for (float gx = mapRect.left + ((dx - mapRect.left - size / 2) % size); gx < mapRect.right; gx += size) {
            c.drawLine(gx, mapRect.top, gx, mapRect.bottom, paint);
        }
        for (float gy = mapRect.top + ((dy - mapRect.top - size / 2) % size); gy < mapRect.bottom; gy += size) {
            c.drawLine(mapRect.left, gy, mapRect.right, gy, paint);
        }
        int minX = Math.max(0, (int)Math.floor((mapRect.left - dx) / size));
        int maxX = Math.min(255, (int)Math.ceil((mapRect.right - dx) / size));
        int minY = Math.max(0, (int)Math.floor((mapRect.top - dy) / size));
        int maxY = Math.min(255, (int)Math.ceil((mapRect.bottom - dy) / size));
        paint.setColor(0xFF416E99);
        for (int row = minY; row <= maxY; row++) {
            for (int tile = route.tiles.nextSetBit(row * 256 + minX);
                    tile >= 0 && tile <= row * 256 + maxX; tile = route.tiles.nextSetBit(tile + 1)) {
                float tx = dx + (tile % 256) * size, ty = dy + row * size;
                c.drawRect(tx - size * 0.44f, ty - size * 0.44f, tx + size * 0.44f, ty + size * 0.44f, paint);
            }
        }
        if (shown == map) {
            float tx = dx + tileX * size, ty = dy + tileY * size, radius = Math.max(1.2f * u, size * 0.35f);
            c.save();
            c.rotate(90 * facing, tx, ty);
            Path arrow = new Path();
            arrow.moveTo(tx, ty - radius);
            arrow.lineTo(tx + radius * 0.8f, ty + radius);
            arrow.lineTo(tx, ty + radius * 0.6f);
            arrow.lineTo(tx - radius * 0.8f, ty + radius);
            arrow.close();
            paint.setColor(0xFFFFD987);
            c.drawPath(arrow, paint);
            c.restore();
        }
        label(c, "Explored route", mapRect.left + 1.4f * u, mapRect.bottom - 1.5f * u,
                2.9f * u, LABEL, Paint.Align.LEFT);
        c.restore();
    }

    private float tileSize() {
        return 3.2f * unit * zoom;
    }

    private void changeZoom(float factor, float x, float y) {
        if (mapRect.isEmpty()) return;
        float before = tileSize();
        zoom = Math.max(0.45f, Math.min(4f, factor * zoom));
        centerX += (x - mapRect.centerX()) * (1 / before - 1 / tileSize());
        centerY += (y - mapRect.centerY()) * (1 / before - 1 / tileSize());
        follow = false;
        invalidate();
    }

    private void recenter() {
        inspectedMap = -1;
        centerX = tileX;
        centerY = tileY;
        follow = true;
        invalidate();
    }

    private void empty(Canvas c, RectF r, String message, float u) {
        label(c, message, r.centerX(), r.centerY() + u, 3.6f * u, DIM, Paint.Align.CENTER);
    }

    private void drawParty(Canvas c, RectF r, float u) {
        window(c, r, u, false);
        JSONArray all = chars();
        if (all.length() == 0) {
            empty(c, r, "Load or start a game to show the party", u);
            return;
        }
        for (int i = 0; member >= 0 && i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null && o.optInt("i") == member) {
                drawDetails(c, r, o, u);
                return;
            }
        }
        // members by party, each party in battle-slot order
        TreeMap<Integer, List<JSONObject>> parties = new TreeMap<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o == null) continue;
            List<JSONObject> p = parties.get(o.optInt("party"));
            if (p == null) parties.put(o.optInt("party"), p = new ArrayList<>());
            p.add(o);
        }
        int rows = 0;
        for (List<JSONObject> p : parties.values()) {
            p.sort((a, b) -> a.optInt("slot") - b.optInt("slot"));
            rows += p.size();
        }
        boolean several = parties.size() > 1;
        float pad = 2 * u, top = r.top + pad, avail = r.height() - 2 * pad - (several ? parties.size() * 5 * u : 0);
        float rowH = Math.min(avail / Math.max(rows, 1), 18 * u);
        for (java.util.Map.Entry<Integer, List<JSONObject>> e : parties.entrySet()) {
            if (several) {
                label(c, "Party " + e.getKey(), r.left + 3 * u, top + 3.8f * u, 3.2f * u, LABEL, Paint.Align.LEFT);
                top += 5 * u;
            }
            for (JSONObject o : e.getValue()) {
                RectF row = new RectF(r.left + pad, top, r.right - pad, top + rowH);
                drawMember(c, row, o, u);
                actions.add(new Action(row, () -> {
                    member = o.optInt("i");
                    invalidate();
                }));
                top += rowH;
            }
        }
    }

    private void drawDetails(Canvas c, RectF r, JSONObject o, float u) {
        button(c, new RectF(r.right - 23 * u, r.top + 2 * u, r.right - 2 * u, r.top + 10 * u),
                "Back", u, false, () -> {
                    member = -1;
                    invalidate();
                });
        label(c, memberName(o) + "   ·   Lv " + o.optInt("lv"), r.left + 3 * u, r.top + 7.5f * u,
                5 * u, TEXT, Paint.Align.LEFT);
        float mid = r.centerX(), x = r.left + 3 * u, y = r.top + 16 * u;
        JSONArray stats = o.optJSONArray("stats"), gear = o.optJSONArray("gear");
        detail(c, "HP", o.optInt("hp") + "/" + o.optInt("mhp"), x, mid - 3 * u, y, u);
        detail(c, "MP", o.optInt("mp") + "/" + o.optInt("mmp"), x, mid - 3 * u, y + 5 * u, u);
        for (int i = 0; stats != null && i < STATS.length; i++) {
            detail(c, STATS[i], Integer.toString(stats.optInt(i)), x, mid - 3 * u, y + (i + 2) * 5 * u, u);
        }
        detail(c, "EXP", NumberFormat.getIntegerInstance(Locale.US).format(o.optInt("exp")),
                x, mid - 3 * u, y + 30 * u, u);
        for (int i = 0; gear != null && i < SLOTS.length; i++) {
            detail(c, SLOTS[i], session.data.item(gear.optInt(i, -1)), mid + 2 * u, r.right - 3 * u, y + i * 5 * u, u);
        }
        detail(c, "Esper", session.data.esper(o.optInt("esper", 255)), mid + 2 * u, r.right - 3 * u, y + 30 * u, u);
    }

    private void detail(Canvas c, String title, String value, float left, float right, float y, float u) {
        label(c, title, left, y, 3.1f * u, LABEL, Paint.Align.LEFT);
        label(c, value, right, y, 3.45f * u, TEXT, Paint.Align.RIGHT);
    }

    private static String memberName(JSONObject o) {
        String name = o.optString("name");
        if (!name.isEmpty()) return name;
        int actor = o.optInt("actor", -1);
        if (actor >= 0 && actor < NAMES.length) return NAMES[actor];
        return "Guest";
    }

    private void drawMember(Canvas c, RectF r, JSONObject o, float u) {
        float k = Math.min(1f, r.height() / (18 * u));        // rows shrink when the party is large
        String name = memberName(o);
        int st1 = o.optInt("st1"), hp = o.optInt("hp"), mhp = o.optInt("mhp"), mp = o.optInt("mp"), mmp = o.optInt("mmp");
        boolean ko = (st1 & 0x80) != 0 || (mhp > 0 && hp == 0);
        float x = r.left + 1.5f * u, base = r.top + r.height() * 0.42f;
        label(c, name, x, base, 5f * u * k, ko ? HP_CRIT : TEXT, Paint.Align.LEFT);
        label(c, "LV", x, base + 5.2f * u * k, 3.2f * u * k, LABEL, Paint.Align.LEFT);
        label(c, String.valueOf(o.optInt("lv")), x + 13 * u, base + 5.2f * u * k, 3.8f * u * k, TEXT, Paint.Align.RIGHT);
        String tags = statusTags(st1, ko);
        if (!tags.isEmpty()) label(c, tags, x + 16 * u, base + 5.2f * u * k, 3f * u * k, HP_LOW, Paint.Align.LEFT);

        float bx = r.left + r.width() * 0.40f, bw = r.width() * 0.34f, bh = 1.6f * u * k;
        float nx = r.right - 1.5f * u;
        double f = mhp > 0 ? (double) hp / mhp : 0;
        int hpColor = ko ? HP_CRIT : f < 0.25 ? HP_CRIT : f < 0.5 ? HP_LOW : HP_BAR;
        float y1 = r.top + r.height() * 0.36f, y2 = r.top + r.height() * 0.76f;
        label(c, "HP", bx - 1.2f * u, y1, 3.2f * u * k, LABEL, Paint.Align.RIGHT);
        bar(c, bx + 0.6f * u, y1 - bh * 1.6f, bw, bh, f, hpColor);
        label(c, hp + "/" + mhp, nx, y1, 3.8f * u * k, TEXT, Paint.Align.RIGHT);
        if (mmp > 0) {
            label(c, "MP", bx - 1.2f * u, y2, 3.2f * u * k, LABEL, Paint.Align.RIGHT);
            bar(c, bx + 0.6f * u, y2 - bh * 1.6f, bw, bh, (double) mp / mmp, MP_BAR);
            label(c, mp + "/" + mmp, nx, y2, 3.8f * u * k, TEXT, Paint.Align.RIGHT);
        }
    }

    private void drawItems(Canvas c, RectF r, float u) {
        window(c, r, u, false);
        JSONArray items = state == null ? null : state.optJSONArray("items");
        int count = items == null ? 0 : items.length();
        panelTitle(c, r, "Inventory", chars().length() == 0 ? ""
                : NumberFormat.getIntegerInstance(Locale.US).format(state.optLong("gil")) + " gil", u);
        if (count == 0) {
            empty(c, r, chars().length() == 0 ? "Load or start a game to show items" : "No items in your inventory", u);
            return;
        }
        float rowHeight = 7.6f * u;
        startList(c, r, count, rowHeight, u);
        for (int i = (int)(scroll / rowHeight); i < count; i++) {
            RectF row = listRow(i, rowHeight);
            if (row.top >= listRect.bottom) break;
            JSONArray item = items.optJSONArray(i);
            if (item != null) {
                rowLabel(c, row, session.data.item(item.optInt(0)), "×" + item.optInt(1), u);
            }
        }
        c.restore();
    }

    private void drawJournal(Canvas c, RectF r, float u) {
        window(c, r, u, false);
        int count = session.routes.size();
        panelTitle(c, r, "Visited this session", state == null || chars().length() == 0 ? ""
                : NumberFormat.getIntegerInstance(Locale.US).format(state.optLong("steps")) + " steps", u);
        if (count == 0) {
            empty(c, r, "Locations appear as you explore", u);
            return;
        }
        List<Integer> visited = new ArrayList<>(session.routes.keySet());
        float rowHeight = 7.6f * u;
        startList(c, r, count, rowHeight, u);
        for (int i = (int)(scroll / rowHeight); i < count; i++) {
            RectF row = listRow(i, rowHeight);
            if (row.top >= listRect.bottom) break;
            int id = visited.get(count - 1 - i);
            rowLabel(c, row, session.data.place(id), id == map ? "Here" : "Area " + id, u);
            if (row.intersect(listRect)) actions.add(new Action(row, () -> viewRoute(id)));
        }
        c.restore();
    }

    private void viewRoute(int id) {
        select(MAP);
        if (id == map) {
            recenter();
            return;
        }
        Route route = session.routes.get(id);
        inspectedMap = id;
        centerX = route.x;
        centerY = route.y;
        follow = false;
    }

    private void panelTitle(Canvas c, RectF r, String title, String trailing, float u) {
        label(c, title, r.left + 3 * u, r.top + 6.4f * u, 4.4f * u, TEXT, Paint.Align.LEFT);
        label(c, trailing, r.right - 3 * u, r.top + 6.4f * u, 3.4f * u, LABEL, Paint.Align.RIGHT);
    }

    private void startList(Canvas c, RectF r, int count, float rowHeight, float u) {
        listRect.set(r.left + 2 * u, r.top + 9 * u, r.right - 2 * u, r.bottom - 2 * u);
        maxScroll = Math.max(0, count * rowHeight - listRect.height());
        scroll = Math.min(scroll, maxScroll);
        c.save();
        c.clipRect(listRect);
    }

    private RectF listRow(int row, float rowHeight) {
        float top = listRect.top + row * rowHeight - scroll;
        return new RectF(listRect.left, top, listRect.right, top + rowHeight);
    }

    private void rowLabel(Canvas c, RectF row, String title, String trailing, float u) {
        paint.setColor(0xFF344A80);
        c.drawRect(row.left, row.bottom - 0.2f * u, row.right, row.bottom, paint);
        label(c, title, row.left + u, row.centerY() + 1.3f * u, 4 * u, TEXT, Paint.Align.LEFT);
        label(c, trailing, row.right - u, row.centerY() + 1.3f * u, 3.6f * u, LABEL, Paint.Align.RIGHT);
    }

    private static String statusTags(int st1, boolean ko) {
        if (ko) return "KO";
        StringBuilder s = new StringBuilder();
        String[] names = {"Blind", "Zombie", "Poison", "Magitek", "Clear", "Imp", "Stone"};
        for (int i = 0; i < names.length; i++) {
            if ((st1 & (1 << i)) == 0) continue;
            if (s.length() > 0) s.append(" · ");
            s.append(names[i]);
        }
        return s.toString();
    }

    private void bar(Canvas c, float x, float y, float w, float h, double f, int color) {
        f = Math.max(0, Math.min(1, f));
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(BAR_BACK);
        c.drawRoundRect(new RectF(x, y, x + w, y + h), h / 2, h / 2, paint);
        if (f > 0) {
            paint.setColor(color);
            c.drawRoundRect(new RectF(x, y, x + (float) (w * f), y + h), h / 2, h / 2, paint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int i = e.getActionIndex();
        if (mapGesture) pinch.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    downX = lastX = e.getX(i);
                    downY = lastY = e.getY(i);
                    dragged = false;
                    mapGesture = mapRect.contains(downX, downY);
                    listGesture = listRect.contains(downX, downY);
                    if (mapGesture) pinch.onTouchEvent(e);
                } else {
                    dragged = true;
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                    if (!dragged) {
                        for (Action a : actions) {
                            if (a.rect.contains(downX, downY) && a.rect.contains(e.getX(i), e.getY(i))) {
                                a.run.run();
                                performClick();
                                break;
                            }
                        }
                    }
                    mapGesture = listGesture = false;
                } else {
                    int remaining = i == 0 ? 1 : 0;
                    lastX = e.getX(remaining);
                    lastY = e.getY(remaining);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                float x = e.getX(), y = e.getY();
                if (!dragged && Math.hypot(x - downX, y - downY) > touchSlop) dragged = true;
                if (dragged && e.getPointerCount() == 1 && !pinch.isInProgress()) {
                    if (mapGesture) {
                        follow = false;
                        centerX = Math.max(0, Math.min(255, centerX - (x - lastX) / tileSize()));
                        centerY = Math.max(0, Math.min(255, centerY - (y - lastY) / tileSize()));
                        invalidate();
                    } else if (listGesture) {
                        scroll = Math.max(0, Math.min(maxScroll, scroll - y + lastY));
                        invalidate();
                    }
                }
                lastX = x;
                lastY = y;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                mapGesture = listGesture = false;
                return true;
            default:
                return true;
        }
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }
}
