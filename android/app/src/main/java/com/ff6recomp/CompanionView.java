package com.ff6recomp;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The companion display:
 * a header (where, play time, gil, the journal book), a row of tabs, the party on the left
 * (hideable with «) beside the tab's panel, and the command deck: Menu, Save, Load, Speed, Battles, Auto.
 *
 * Tabs: Overview (the touch battle menu in combat; the map on the
 * world map; items in fields: tap one, then who gets it, and the game uses it), Party (a member's
 * stats, gear and esper), Map (CompanionMap: the world in the game's art with the story's next
 * goal and the way there; floor plans with exits and chests in towns and dungeons), Items, Key
 * items and Extras (speed, encounters, cheats and Player info: steps, espers, Bushido, Blitzes,
 * Lores, Rages, Dances).
 *
 * The game thread writes a JSON snapshot ten times a second (src/host/ff6_companion.c); this view
 * polls it on the UI thread and redraws when it changes. It shares the launcher's navy panels,
 * gold frames and serif headings. Portraits come from the
 * player's own game files (CompanionArt).
 */
final class CompanionView extends View {
    interface SnapshotSource {
        /** The latest snapshot (UTF-8 JSON), or null before the game core runs. */
        byte[] state();
    }

    /** What the panel's buttons do in the game (GameActivity). */
    interface Commands {
        void menu();
        boolean cheatsEnabled();
        Cheats cheats(CompanionView source, CompanionData names);
        void save(java.util.function.Consumer<String> note);
        void load(java.util.function.Consumer<String> note);
        /** FF6_PANEL_* setting or toggle (src/hle/ff6_hle.h). */
        void set(int what, int value);
        /** The touch battle menu (FF6_BATTLE_*, src/host/ff6_battle_menu.c); returns its request. */
        int battle(int op, int arg);
    }

    // FF6_BATTLE_* requests and the SDL controller buttons the pad row presses
    private static final int BM_PAD = 1, BM_COMMAND = 2, BM_ITEM = 3, BM_TARGET = 5, BM_FIELD_ITEM = 6;
    private static final int PAD_A = 0, PAD_B = 1;
    private static final int MODE_COMMANDS = 3, MODE_LIST = 1, MODE_TARGETS = 5, CMD_ITEMS = 1;

    private static final String[] NAMES = {"Terra", "Locke", "Cyan", "Shadow", "Edgar", "Sabin", "Celes",
            "Strago", "Relm", "Setzer", "Mog", "Gau", "Gogo", "Umaro"};
    /** Words in lists built once are English (Lang.mark), looked up when drawn. */
    private static final String[] SLOTS = {Lang.mark("Right hand"), Lang.mark("Left hand"), Lang.mark("Head"), Lang.mark("Body"),
            Lang.mark("Relic 1"), Lang.mark("Relic 2")};
    private static final String[] STATS = {Lang.mark("Vigor"), Lang.mark("Speed"), Lang.mark("Stamina"), Lang.mark("Magic")};

    static final int TAB_AUTO = 0, TAB_PARTY = 1, TAB_MAP = 2, TAB_ITEMS = 3, TAB_KEYS = 4, TAB_EXTRAS = 5,
            SHOW_JOURNAL = 6, SHOW_FOES = 7, SHOW_BATTLE = 8, SHOW_INFO = 9;
    private static final String[] TABS = {Lang.mark("Overview"), Lang.mark("Party"), Lang.mark("Map"), Lang.mark("Items"),
            Lang.mark("Key items"), Lang.mark("Extras")};
    private static final int CMD_MENU = 0, CMD_SAVE = 1, CMD_LOAD = 2, CMD_SPEED = 3, CMD_BATTLES = 4,
            CMD_AUTO = 5;
    private static final String[] DECK = {Lang.mark("Menu"), Lang.mark("Save"), Lang.mark("Load"), Lang.mark("Speed"),
            Lang.mark("Battles"), Lang.mark("Auto")};
    private static final int SET_SPEED = 1, SET_ENCOUNTERS = 2, SET_AUTO = 5, SET_SOUND = 6, SET_GAME_SPEED = 7;
    /** Random battles in percent of the game's own (FF6_PANEL_ENCOUNTERS), as Extras lists them. */
    private static final int[] RATES = {0, 50, 100, 200};
    private static final String[] RATE_NAMES = {Lang.mark("None"), Lang.mark("Half"), Lang.mark("Normal"), Lang.mark("Double")};
    private static final String[] SPEEDS = {"1×", "2×", "3×", "4×"};
    /** The game's menu select sound (the native side plays 0x152, its item-used sound, after a use). */
    private static final int SOUND_SELECT = 0x164;

    private static final int WIN_TOP = Ff6Menu.WIN_TOP, WIN_BOTTOM = Ff6Menu.WIN_BOTTOM,
            FRAME = Ff6Menu.FRAME, FRAME_DARK = Ff6Menu.FRAME_DARK, LABEL = Ff6Menu.LABEL,
            TEXT = Ff6Menu.TEXT, DIM = 0xFFB1B9D5, GOLD = Ff6Menu.GOLD,
            GOLD_A = 0xFFEACB6E, GOLD_B = 0xFFB98E2E, GOLD_INK = 0xFF2B1D02,
            HP_BAR = Ff6Menu.HP, HP_LOW = 0xFFFFB347, HP_CRIT = Ff6Menu.ERROR, MP_BAR = Ff6Menu.MP,
            BAR_BACK = Ff6Menu.BACKDROP, PRESSED = 0xE82C3C8C, ROW_LINE = 0xFF344263,
            FACE_TOP = 0xFF3A4EA8, FACE_BOTTOM = 0xFF141C58, DECK_TOP = 0xFF4A4A78, DECK_BOTTOM = 0xFF1E1A3C,
            NOTE_BACK = 0xE0101830;
    /** Config > Window Pattern 1-6 as the game recolors its blue window (0x0056A7B0): a hue turn in
     *  degrees for Patterns 1-5, and Pattern 6 gray. */
    private static final int[] PATTERN_HUE = {0, 60, 140, 110, -90};
    private static final int PATTERN_GRAY = 5;

    /** The window colors in use: the stock blue turned to the player's Window Pattern (theme()). */
    private int winTop = WIN_TOP, winBottom = WIN_BOTTOM, pressedTop = PRESSED, rowLine = ROW_LINE,
            barBack = BAR_BACK, backdrop = Ff6Menu.BACKDROP, faceTop = FACE_TOP, faceBottom = FACE_BOTTOM,
            deckTop = DECK_TOP, deckBottom = DECK_BOTTOM, noteBack = NOTE_BACK;
    private int themePattern = -1;

    private final SnapshotSource snapshots;
    private final Session session;
    private final Commands commands;
    private final boolean embedded;
    private final SharedPreferences prefs;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Typeface regular = Ff6Menu.SANS, bold = Ff6Menu.SANS_BOLD, title = Ff6Menu.SERIF;
    private final List<Hit> hits = new ArrayList<>();
    private final ScaleGestureDetector pinch;
    private final int touchSlop;
    private final RectF mapRect = new RectF(), listRect = new RectF();
    private final CompanionMap mapView;
    private byte[] last = new byte[0];
    private long nextDebugCheck;
    private long lastGil = Long.MIN_VALUE, lastTime = Long.MIN_VALUE;
    private String gil, time;
    private JSONObject state = new JSONObject();
    private float scroll, contentH;
    private float downX, downY, lastX, lastY;
    private boolean mapGesture, listGesture, dragged, partyHidden;
    private Hit pressed;
    private Cheats editor;
    private String note;
    private long noteUntil;
    /** While a scene plays (the state's "scene") the panel dims, 0 bright to 1 dimmed; a touch
     *  wakes it for AWAKE_MS, and that first touch presses nothing. */
    private static final float DIM_MAX = 0.65f;
    private static final long AWAKE_MS = 10_000;
    private float dim;
    private boolean dimTarget, swallowTouch;
    private long awakeUntil;
    private android.animation.ValueAnimator dimming;
    private int scrolledView = -1;
    private int battleRequest, battleDone;
    private int pickItem = -1;                    // the field item waiting for who gets it

    static final class Session {
        volatile boolean writingShot;
        /** Dim while a scene plays (GameSettings.COMPANION_DIM). */
        volatile boolean dimScenes = true;
        final Map<Integer, Route> routes = new LinkedHashMap<>();
        volatile CompanionData data = new CompanionData();
        /** The embedded ROM's map data (MapData), once read. */
        volatile MapData maps;
        CompanionArt art;
        WorldArt world;
        /** Finds routes and draws floor plans for the map, off the UI thread. */
        final java.util.concurrent.ExecutorService router = java.util.concurrent.Executors.newSingleThreadExecutor();
        int tab = TAB_AUTO, member = -1;
        /** The map's destination the player picked (world, x, y), or null for the guide's goals. */
        float[] custom;
        String customName;
        int goalIndex;
        private boolean loading;
        private String gameDir;
        /** The game's language the names are read in (GameSettings.LANGUAGE). */
        private volatile int language;

        void load(String gameDir, String profile, java.io.File cache, int language) {
            if (loading) return;
            loading = true;
            this.gameDir = gameDir;
            this.language = language;
            art = new CompanionArt(gameDir, profile);
            world = new WorldArt(art, cache);
            CompanionArt files = art;
            new Thread(() -> {
                CompanionData names = CompanionData.load(gameDir, language);
                if (this.language == language) data = names;
                maps = readMaps(files);
            }, "FF6 companion data").start();
        }

        /** The language the game shows now (the snapshot's "lang"): the names again when it changed. */
        void language(int language) {
            if (!loading || language == this.language || GameSettings.LANGUAGE.index(language) < 0) return;
            this.language = language;
            String dir = gameDir;
            new Thread(() -> {
                CompanionData names = CompanionData.load(dir, language);
                if (this.language == language) data = names;
            }, "FF6 companion names").start();
        }

        /** A selected mod's patched ROM first (its tables where the Steam build keeps them), else main.obb's. */
        private static MapData readMaps(CompanionArt files) {
            try (ObbReader r = files.openObb()) {
                MapData d = MapData.fromGzip(files.bytes("misc/rom.bin.gz", r), StoryGuide.PORTALS);
                if (d == null && r != null) d = MapData.fromGzip(r.read("misc/rom.bin.gz"), StoryGuide.PORTALS);
                return d;
            } catch (java.io.IOException | RuntimeException | OutOfMemoryError e) {
                return null;
            }
        }
    }

    static final class Route {
        final BitSet tiles = new BitSet(256 * 256);
        int x, y;

        void visit(int x, int y) {
            tiles.set(y * 256 + x);
            this.x = x;
            this.y = y;
        }
    }

    private static final class Hit {
        final RectF rect;
        final Runnable run;
        final boolean feedback;

        Hit(RectF rect, Runnable run, boolean feedback) {
            this.rect = rect;
            this.run = run;
            this.feedback = feedback;
        }
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refresh();
            postDelayed(this, 100);
        }
    };

    CompanionView(Context c, SnapshotSource snapshots, Session session, Commands commands, boolean embedded) {
        super(c);
        this.snapshots = snapshots;
        this.session = session;
        this.commands = commands;
        this.embedded = embedded;
        prefs = c.getSharedPreferences("ff6companion", Context.MODE_PRIVATE);
        partyHidden = prefs.getBoolean("party_hidden", false);
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        mapView = new CompanionMap(session, new CompanionMap.Host() {
            @Override public void redraw() {
                postInvalidateOnAnimation();
            }

            @Override public void hit(RectF r, Runnable run) {
                hits.add(new Hit(r, run, true));
            }

            @Override public boolean pressed(RectF r) {
                return pressedOn(r);
            }

            @Override public void note(String message) {
                CompanionView.this.note(message);
            }
        }, prefs);
        pinch = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                mapView.zoom(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        setBackgroundColor(Color.BLACK);
    }

    void start() {
        removeCallbacks(poll);
        post(poll);
    }

    void stop() {
        if (dimming != null) dimming.cancel();
        if (editor != null) editor.dismiss();
        editor = null;
        removeCallbacks(poll);
    }

    void editorClosed() {
        editor = null;
        invalidate();
    }

    /** Developer aid, in debuggable builds only: files/companion.tap ("x y") taps the panel there,
     *  and files/companion.shot makes it draw itself into files/companion.png with its snapshot in
     *  companion.json for diagnostics when the display is off. */
    private void selfShot() {
        if ((getContext().getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return;
        // Keep diagnostic file checks off most of the live panel's 100 ms refreshes.
        long now = SystemClock.uptimeMillis();
        if (now < nextDebugCheck) return;
        nextDebugCheck = now + 400;
        java.io.File dir = getContext().getExternalFilesDir(null);
        java.io.File tap = dir == null ? null : new java.io.File(dir, "companion.tap");
        if (tap != null && tap.isFile()) {                  // "x y": a tap there (adb cannot reach this panel while its screen is off)
            try {
                String[] xy = new String(java.nio.file.Files.readAllBytes(tap.toPath()), StandardCharsets.US_ASCII).trim().split("\\s+");
                float x = Float.parseFloat(xy[0]), y = Float.parseFloat(xy[1]);
                long t = SystemClock.uptimeMillis();
                MotionEvent down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0);
                MotionEvent up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0);
                onTouchEvent(down);
                onTouchEvent(up);
                down.recycle();
                up.recycle();
            } catch (java.io.IOException | RuntimeException ignored) {
                // a developer aid only
            }
            tap.delete();
        }
        java.io.File request = dir == null ? null : new java.io.File(dir, "companion.shot");
        if (request == null || session.writingShot || getWidth() == 0 || getHeight() == 0 || !request.delete()) return;
        Bitmap b = Bitmap.createBitmap(getWidth(), getHeight(), Bitmap.Config.ARGB_8888);
        draw(new Canvas(b));
        // Snapshot bytes are immutable. Keep them with this frame while live updates continue.
        byte[] captured = last;
        session.writingShot = true;
        new Thread(() -> {
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(dir, "companion.png"))) {
                if (b.compress(Bitmap.CompressFormat.PNG, 100, out))
                    java.nio.file.Files.write(new java.io.File(dir, "companion.json").toPath(), captured);
            } catch (java.io.IOException ignored) {
                // a developer aid only
            } finally {
                b.recycle();
                session.writingShot = false;
            }
        }, "FF6 companion screenshot").start();
    }

    private void refresh() {
        selfShot();
        updateDim();
        boolean noteShown = note != null;
        if (noteShown && SystemClock.uptimeMillis() > noteUntil) {
            note = null;
            invalidate();
        }
        byte[] b = snapshots.state();
        // JNI returns a fresh byte array. Decode only when the snapshot actually changes.
        if (b == null || java.util.Arrays.equals(b, last)) return;
        last = b;
        try {
            state = new JSONObject(new String(b, StandardCharsets.UTF_8));
        } catch (org.json.JSONException e) {
            state = new JSONObject();
        }
        if (state.has("lang")) session.language(state.optInt("lang"));
        long balance = state.optLong("gil"), seconds = state.optLong("time");
        if (balance != lastGil) {
            lastGil = balance;
            gil = String.format(Locale.US, "%,d G", balance);
        }
        if (seconds != lastTime) {
            lastTime = seconds;
            time = String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
        }
        int done = state.optInt("bmDone");
        if (done != battleDone) {                   // a battle menu request finished
            battleDone = done;
            String result = state.optString("bmNote");
            if (done == battleRequest && !result.isEmpty()) note(result);
        }
        mapView.update(state);
        invalidate();
    }

    private boolean ready() {
        return state.optInt("ready") == 1;
    }

    private void updateDim() {
        boolean want = session.dimScenes && state.optInt("scene") == 1 && editor == null
                && SystemClock.uptimeMillis() > awakeUntil;
        if (want == dimTarget) return;
        dimTarget = want;
        if (dimming != null) dimming.cancel();
        dimming = android.animation.ValueAnimator.ofFloat(dim, want ? 1f : 0f).setDuration(want ? 600 : 250);
        dimming.addUpdateListener(a -> {
            dim = (float) a.getAnimatedValue();
            invalidate();
        });
        dimming.start();
    }

    @Override
    public void draw(Canvas c) {
        super.draw(c);
        if (dim > 0) c.drawColor(Math.round(DIM_MAX * dim * 255) << 24);
    }

    private boolean battle() {
        return "battle".equals(state.optString("mode"));
    }

    private JSONArray chars() {
        JSONArray a = state.optJSONArray("chars");
        return a == null ? new JSONArray() : a;
    }

    /** The windows follow the game's Window Pattern ("win") as the player changes it in Config. */
    private void theme() {
        int pattern = state.optInt("win", -1);
        if (pattern == themePattern) return;
        themePattern = pattern;
        float turn = pattern >= 0 && pattern < PATTERN_HUE.length ? PATTERN_HUE[pattern] : 0;
        boolean gray = pattern == PATTERN_GRAY;
        winTop = recolor(WIN_TOP, turn, gray);
        winBottom = recolor(WIN_BOTTOM, turn, gray);
        pressedTop = recolor(PRESSED, turn, gray);
        rowLine = recolor(ROW_LINE, turn, gray);
        barBack = recolor(BAR_BACK, turn, gray);
        backdrop = recolor(Ff6Menu.BACKDROP, turn, gray);
        faceTop = recolor(FACE_TOP, turn, gray);
        faceBottom = recolor(FACE_BOTTOM, turn, gray);
        deckTop = recolor(DECK_TOP, turn, gray);
        deckBottom = recolor(DECK_BOTTOM, turn, gray);
        noteBack = recolor(NOTE_BACK, turn, gray);
    }

    /** `color` turned `degrees` in hue, or gray as the game makes Pattern 6: (max + min) / 2. */
    private static int recolor(int color, float degrees, boolean gray) {
        int a = Color.alpha(color);
        if (gray) {
            int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
            int l = (Math.max(r, Math.max(g, b)) + Math.min(r, Math.min(g, b))) / 2;
            return Color.argb(a, l, l, l);
        }
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[0] = ((hsv[0] + degrees) % 360 + 360) % 360;
        return Color.HSVToColor(a, hsv);
    }

    void note(String message) {
        note = message;
        noteUntil = SystemClock.uptimeMillis() + 2200;
        invalidate();
    }

    // ---- drawing ------------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        // The shorter phone panel needs larger text and tap targets. Keep enough vertical
        // room for four party cards, equipment rows and the battle target list.
        boolean compact = embedded && h < w;
        boolean narrow = embedded && h > w * 1.32f;
        float u = narrow ? Math.min(w / 850f, h / 1500f) : Math.min(w / 1080f, h / (compact ? 900f : 1080f));
        float pad = 14 * u, gap = 12 * u;
        hits.clear();
        mapRect.setEmpty();
        listRect.setEmpty();
        theme();
        c.drawColor(backdrop);
        if (!ready()) {
            label(c, Lang.t("Companion"), w / 2, h / 2 - 18 * u, 46 * u, GOLD, Paint.Align.CENTER, title);
            label(c, Lang.t("Start or load a game to see your party."), w / 2, h / 2 + 35 * u,
                    26 * u, DIM, Paint.Align.CENTER, regular);
            // Load anywhere, the title too: the latest save state
            RectF r = new RectF(w / 2 - 150 * u, h / 2 + 90 * u, w / 2 + 150 * u, h / 2 + 194 * u);
            deckButton(c, r, false, pressedOn(r), u);
            deckIcon(c, CMD_LOAD, r.centerX(), r.top + 38 * u, TEXT, u);
            String l = Lang.t("Load save state");
            label(c, l, r.centerX(), r.bottom - 20 * u, fit(l, r.width() - 16 * u, 26 * u, bold), TEXT,
                    Paint.Align.CENTER, bold);
            hits.add(new Hit(r, () -> command(CMD_LOAD), true));
            drawNote(c, w / 2, r.bottom + 96 * u, u);
            return;
        }
        boolean battle = battle();

        // header: where, play time, gil, the journal book
        RectF head = new RectF(pad, pad, w - pad, pad + 96 * u);
        window(c, head, u, false);
        RectF journal = new RectF(head.right - 116 * u, head.top + 10 * u, head.right - 10 * u, head.bottom - 10 * u);
        deckButton(c, journal, session.tab == SHOW_JOURNAL, pressedOn(journal), u);
        RectF book = new RectF(journal.centerX() - 20 * u, journal.top + 8 * u,
                journal.centerX() + 20 * u, journal.top + 42 * u);
        drawBook(c, book, pressedOn(journal), u);
        label(c, Lang.t("Journal"), journal.centerX(), journal.bottom - 10 * u, 20 * u, TEXT, Paint.Align.CENTER, bold);
        hits.add(new Hit(journal, () -> show(SHOW_JOURNAL), true));
        float right = journal.left - 20 * u;
        text.setTypeface(regular);
        text.setTextSize(32 * u);
        float gilW = Math.max(text.measureText(gil), 120 * u);
        label(c, Lang.t("Gil"), right - gilW, head.top + 36 * u, 22 * u, LABEL, Paint.Align.LEFT, regular);
        label(c, gil, right - gilW, head.top + 76 * u, 32 * u, GOLD, Paint.Align.LEFT, regular);
        float tx = right - gilW - 40 * u - Math.max(text.measureText(time), 130 * u);
        label(c, Lang.t("Time"), tx, head.top + 36 * u, 22 * u, LABEL, Paint.Align.LEFT, regular);
        label(c, time, tx, head.top + 76 * u, 32 * u, TEXT, Paint.Align.LEFT, regular);
        int here = mapView.current();
        String where = battle ? Lang.t("Battle") : session.data.place(here >= 0 ? here : state.optInt("map"));
        float whereWidth = tx - head.left - 42 * u;
        label(c, ellipsize(where, whereWidth, 38 * u, title), head.left + 22 * u, head.centerY() + 13 * u,
                38 * u, GOLD, Paint.Align.LEFT, title);

        // tabs and the party's «
        float tabTop = head.bottom + gap, tabH = (compact || narrow ? 84 : 64) * u, hideW = (compact ? 84 : 70) * u;
        int tabCols = narrow ? 3 : TABS.length;
        float tw = (w - 2 * pad - hideW - tabCols * 8 * u) / tabCols;
        float tabBottom = tabTop + tabH + (TABS.length - 1) / tabCols * (tabH + 8 * u);
        for (int i = 0; i < TABS.length; i++) {
            int tab = i;
            float x = pad + i % tabCols * (tw + 8 * u), y = tabTop + i / tabCols * (tabH + 8 * u);
            RectF r = new RectF(x, y, x + tw, y + tabH);
            boolean sel = session.tab == i || (i == TAB_EXTRAS && session.tab == SHOW_INFO);
            tabShape(c, r, sel, pressedOn(r), u);
            String name = Lang.t(i == TAB_AUTO && battle ? "Battle" : TABS[i]);
            label(c, name, r.centerX(), r.centerY() + 10 * u, fit(name, r.width() - 14 * u, (compact ? 32 : 27) * u, sel ? bold : regular),
                    sel ? GOLD_INK : TEXT, Paint.Align.CENTER, sel ? bold : regular);
            hits.add(new Hit(r, () -> show(tab), true));
        }
        RectF hide = new RectF(w - pad - hideW, tabTop, w - pad, tabBottom);
        tabShape(c, hide, false, pressedOn(hide), u);
        String arrow = narrow ? (partyHidden ? "⌄" : "⌃") : (partyHidden ? "»" : "«");
        label(c, arrow, hide.centerX(), hide.centerY() + 12 * u, 36 * u, TEXT, Paint.Align.CENTER, bold);
        hits.add(new Hit(hide, () -> {
            partyHidden = !partyHidden;
            prefs.edit().putBoolean("party_hidden", partyHidden).apply();
            invalidate();
        }, true));

        // the deck
        int deckCols = narrow ? 3 : DECK.length;
        float deckH = 104 * u, deckTop = h - pad - deckH - (DECK.length - 1) / deckCols * (deckH + 10 * u);
        float bw = (w - 2 * pad - (deckCols - 1) * 10 * u) / deckCols;
        for (int i = 0; i < DECK.length; i++) {
            int cmd = i;
            float x = pad + i % deckCols * (bw + 10 * u), y = deckTop + i / deckCols * (deckH + 10 * u);
            RectF r = new RectF(x, y, x + bw, y + deckH);
            boolean on = isOn(cmd);
            deckButton(c, r, on, pressedOn(r), u);
            String l = Lang.t(DECK[i]);
            if (cmd == CMD_SPEED) l = battle() ? on ? Lang.f("Battle %d×", autoOn() ? 4 : battleSpeed()) : Lang.t("Battle speed")
                    : on ? Lang.f("Game %d×", gameSpeed()) : Lang.t("Game speed");
            else if (cmd == CMD_BATTLES && on)
                l = Lang.t(encounters() == 0 ? "No battles" : encounters() == 50 ? "Battles ½" : "Battles 2×");
            else if (cmd == CMD_AUTO) l = Lang.t(on ? "Auto: On" : "Auto: Off");
            deckIcon(c, cmd, r.centerX(), r.top + 38 * u, on ? GOLD : TEXT, u);
            label(c, l, r.centerX(), r.bottom - 20 * u, fit(l, r.width() - 16 * u, (compact ? 31 : 26) * u, bold), on ? GOLD : TEXT,
                    Paint.Align.CENTER, bold);
            hits.add(new Hit(r, () -> command(cmd), true));
        }

        // body: the party column and the panel
        float top = tabBottom + gap, bottom = deckTop - gap, start = pad;
        if (!partyHidden && narrow) {
            float gridBottom = top + 310 * u;
            drawPartyCards(c, new RectF(pad, top, w - pad, gridBottom), u, 2);
            top = gridBottom + gap;
        } else if (!partyHidden) {
            float colW = Math.min(410 * u, (w - 2 * pad - gap) * 0.36f);
            drawPartyCards(c, new RectF(pad, top, pad + colW, bottom), u, 1);
            start += colW + gap;
        }
        RectF panel = new RectF(start, top, w - pad, bottom);
        window(c, panel, u, false);
        int view = session.tab;
        if (view == TAB_AUTO) view = battle ? SHOW_BATTLE : "world".equals(state.optString("mode")) ? TAB_MAP : TAB_ITEMS;
        if (view != scrolledView) {
            scrolledView = view;
            scroll = 0;
        }
        RectF in = new RectF(panel.left + 20 * u, panel.top + 16 * u, panel.right - 20 * u, panel.bottom - 16 * u);
        c.save();
        c.clipRect(panel.left + 4 * u, panel.top + 4 * u, panel.right - 4 * u, panel.bottom - 4 * u);
        contentH = 0;
        switch (view) {
            case SHOW_FOES: drawFoes(c, in, u); break;
            case SHOW_BATTLE: drawBattle(c, in, u); break;
            case TAB_PARTY: drawParty(c, in, u, narrow); break;
            case TAB_MAP: drawMap(c, in, u); break;
            case TAB_ITEMS: drawItems(c, in, u); break;
            case TAB_KEYS: drawKeys(c, in, u); break;
            case TAB_EXTRAS: drawExtras(c, in, u); break;
            case SHOW_INFO: drawPlayerInfo(c, in, u); break;
            case SHOW_JOURNAL: drawJournal(c, in, u); break;
        }
        c.restore();
        if (pickItem >= 0) {
            if (battle) pickItem = -1;
            else drawItemTarget(c, panel, u);
        }
        if (!listRect.isEmpty()) {
            float max = Math.max(0, contentH - listRect.height());
            scroll = Math.min(scroll, max);
            if (max > 0) {                       // a thin scroll bar
                float th = Math.max(40 * u, listRect.height() * listRect.height() / contentH);
                float ty = listRect.top + (listRect.height() - th) * (scroll / max);
                paint.setShader(null);
                paint.setColor(0x60C7CFE3);
                c.drawRoundRect(panel.right - 12 * u, ty, panel.right - 7 * u, ty + th, 3 * u, 3 * u, paint);
            }
        }
        drawNote(c, panel.centerX(), panel.bottom - 20 * u, u);
    }

    /** The note (a command's answer) centred on cx, its bottom at bottom. */
    private void drawNote(Canvas c, float cx, float bottom, float u) {
        if (note != null) {
            text.setTypeface(bold);
            text.setTextSize(28 * u);
            float nw = text.measureText(note) + 48 * u;
            RectF r = new RectF(cx - nw / 2, bottom - 56 * u, cx + nw / 2, bottom);
            paint.setShader(null);
            paint.setColor(noteBack);
            c.drawRoundRect(r, 14 * u, 14 * u, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2 * u);
            paint.setColor(GOLD);
            c.drawRoundRect(r, 14 * u, 14 * u, paint);
            paint.setStyle(Paint.Style.FILL);
            label(c, note, r.centerX(), r.centerY() + 10 * u, 28 * u, GOLD, Paint.Align.CENTER, bold);
        }
    }

    private boolean pressedOn(RectF r) {
        return pressed != null && pressed.rect.equals(r);
    }

    private void show(int view) {
        if (session.tab != view) {
            session.tab = view;
            scroll = 0;
        }
        invalidate();
    }

    /** The battle speed the player chose, 1× to 4× (Auto plays at 4× whatever it is). */
    private int battleSpeed() {
        return Math.max(1, Math.min(4, state.optInt("battleSpeed", 1)));
    }

    /** The game speed the player chose, 1× to 4×: the field and the world map (menus stay at 1×). */
    private int gameSpeed() {
        return Math.max(1, Math.min(4, state.optInt("gameSpeed", 1)));
    }

    private void gameSpeedNote(int speed) {
        note(speed == 1 ? Lang.t("Normal game speed") : Lang.f("%d× on the field and world map", speed));
    }

    /** While Auto is on, battles play at 4× and the chosen speed waits for Auto to go off. */
    private void speedNote(int speed) {
        if (autoOn()) note(speed == 1 ? Lang.t("Normal speed once Auto is off") : Lang.f("%d× once Auto is off", speed));
        else note(speed == 1 ? Lang.t("Normal battle speed") : Lang.f("%d× during battles", speed));
    }

    private boolean autoOn() {
        return state.optInt("auto") == 1;
    }

    /** The speed button is for the scene, as R3: lit in battle while battles run faster (a chosen
     *  speed above 1×, or Auto at 4×), elsewhere while the game speed is above 1×. */
    private boolean isOn(int cmd) {
        if (cmd == CMD_SPEED) return battle() ? autoOn() || battleSpeed() > 1 : gameSpeed() > 1;
        if (cmd == CMD_BATTLES) return encounters() != 100;
        if (cmd == CMD_AUTO) return autoOn();
        return false;
    }

    private int encounters() {
        return state.optInt("encounters", 100);
    }

    /** For this session; the launcher's Random battles setting is the rate each game starts with. */
    private void setEncounters(int rate) {
        if (rate == encounters()) return;
        commands.set(SET_ENCOUNTERS, rate);
        note(rate == 0 ? Lang.t("No random battles") : rate == 50 ? Lang.t("Half as many random battles")
                : rate == 200 ? Lang.t("Twice as many random battles") : Lang.t("Normal random battles"));
    }

    private void command(int cmd) {
        switch (cmd) {
            case CMD_MENU:
                commands.menu();
                break;
            case CMD_SAVE:
                commands.save(this::note);
                break;
            case CMD_LOAD:
                commands.load(this::note);
                break;
            case CMD_SPEED:                     // the next speed, as R3 steps it: 1×, 2×, 3×, 4×, 1×
                if (battle()) {
                    commands.set(SET_SPEED, 0);
                    speedNote(battleSpeed() % 4 + 1);
                } else {
                    commands.set(SET_GAME_SPEED, 0);
                    gameSpeedNote(gameSpeed() % 4 + 1);
                }
                break;
            case CMD_BATTLES:
                setEncounters(MainActivity.nextEncounters(encounters()));
                break;
            case CMD_AUTO:                      // the snapshot shows the switch on its next poll
                commands.set(SET_AUTO, 0);
                note(autoOn() ? Lang.t("Auto off") : Lang.t("Auto on: battles play at 4×"));
                break;
        }
    }

    // ---- the party ----------------------------------------------------------------------------

    /** The party in the order the game lists it: by party, then battle slot. */
    private List<JSONObject> members() {
        List<JSONObject> list = new ArrayList<>();
        JSONArray all = chars();
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null) list.add(o);
        }
        list.sort((a, b) -> a.optInt("party") != b.optInt("party") ? a.optInt("party") - b.optInt("party")
                : a.optInt("slot") - b.optInt("slot"));
        return list;
    }

    /** The party in play: in a battle the characters fighting it, in their battle slots ("fight");
     *  elsewhere the party the player controls ("cparty"). With the party split (Narshe, the
     *  Floating Continent, Kefka's Tower), that is the party being switched to or attacked. */
    private List<JSONObject> activeParty() {
        if (battle()) {
            List<JSONObject> list = new ArrayList<>();
            for (JSONObject m : members()) if (m.optInt("fight", -1) >= 0) list.add(m);
            list.sort((a, b) -> a.optInt("fight") - b.optInt("fight"));
            if (!list.isEmpty()) return list;
        }
        return currentParty();
    }

    private void drawPartyCards(Canvas c, RectF col, float u, int columns) {
        List<JSONObject> list = activeParty();
        int rows = 4 / columns;
        float gap = 10 * u, cardH = (col.height() - (rows - 1) * gap) / rows;
        float cardW = (col.width() - (columns - 1) * gap) / columns;
        for (int i = 0; i < Math.min(list.size(), 4); i++) {
            float x = col.left + i % columns * (cardW + gap), y = col.top + i / columns * (cardH + gap);
            RectF r = new RectF(x, y, x + cardW, y + cardH);
            JSONObject o = list.get(i);
            boolean sel = session.tab == TAB_PARTY && session.member == o.optInt("i");
            window(c, r, u, pressedOn(r) || sel);
            drawCard(c, r, o, u);
            int id = o.optInt("i");
            hits.add(new Hit(r, () -> {
                session.member = id;
                show(TAB_PARTY);
            }, true));
        }
    }

    private void drawCard(Canvas c, RectF r, JSONObject o, float u) {
        float in = 14 * u, size = Math.min(r.height() - 2 * in, 120 * u);
        RectF face = new RectF(r.left + in, r.top + (r.height() - size) / 2, r.left + in + size, r.top + (r.height() + size) / 2);
        drawFace(c, face, o, u);
        float x = face.right + 16 * u, right = r.right - in;
        int st1 = o.optInt("st1"), hp = o.optInt("hp"), mhp = o.optInt("mhp"), mp = o.optInt("mp"), mmp = o.optInt("mmp");
        boolean ko = (st1 & 0x80) != 0 || (mhp > 0 && hp == 0);
        float nameY = r.top + r.height() * 0.30f;
        label(c, Lang.f("Lv %d", o.optInt("lv")), right, nameY, 24 * u, LABEL, Paint.Align.RIGHT, regular);
        text.setTextSize(24 * u);
        float lvW = text.measureText(Lang.f("Lv %d", o.optInt("lv"))) + 12 * u;
        label(c, ellipsize(memberName(o), right - x - lvW, 30 * u, bold), x, nameY, 30 * u, ko ? HP_CRIT : TEXT, Paint.Align.LEFT, bold);
        double f = mhp > 0 ? (double) hp / mhp : 0;
        int hpColor = ko || f < 0.25 ? HP_CRIT : f < 0.5 ? HP_LOW : HP_BAR;
        float y1 = r.top + r.height() * 0.58f, y2 = r.top + r.height() * 0.84f;
        statBar(c, "HP", hp, mhp, f, hpColor, x, right, y1, u);
        if (mmp > 0) statBar(c, "MP", mp, mmp, (double) mp / mmp, MP_BAR, x, right, y2, u);
        else {
            String tags = statusTags(st1, ko);
            if (!tags.isEmpty()) label(c, tags, x, y2, 22 * u, HP_LOW, Paint.Align.LEFT, regular);
        }
    }

    private void statBar(Canvas c, String name, int value, int max, double f, int color, float x, float right, float y, float u) {
        label(c, name, x, y, 22 * u, LABEL, Paint.Align.LEFT, regular);
        String v = value + "/" + max;
        text.setTextSize(24 * u);
        float vw = text.measureText(v);
        label(c, v, right, y, 24 * u, TEXT, Paint.Align.RIGHT, regular);
        float bx = x + 44 * u, bw = right - vw - 14 * u - bx;
        if (bw > 20 * u) bar(c, bx, y - 13 * u, bw, 10 * u, f, color);
    }

    private void drawFace(Canvas c, RectF r, JSONObject o, float u) {
        CompanionArt.Portrait portrait = session.art == null ? null : session.art.face(o.optInt("gfx", -1), this::postInvalidate);
        if (portrait != null) {
            portrait.draw(c, r, bitmapPaint);
        } else {
            paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, faceTop, faceBottom, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, 8 * u, 8 * u, paint);
            paint.setShader(null);
            String n = memberName(o);
            label(c, n.isEmpty() ? "?" : n.substring(0, 1), r.centerX(), r.centerY() + 16 * u, 46 * u, LABEL, Paint.Align.CENTER, bold);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2 * u);
        paint.setColor(FRAME);
        c.drawRoundRect(r, 8 * u, 8 * u, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private static String memberName(JSONObject o) {
        String name = o.optString("name");
        if (!name.isEmpty()) return name;
        int actor = o.optInt("actor", -1);
        if (actor >= 0 && actor < NAMES.length) return NAMES[actor];
        return Lang.t("Guest");
    }

    private void drawParty(Canvas c, RectF in, float u, boolean narrow) {
        List<JSONObject> list = members(), active = activeParty();
        if (list.isEmpty()) {
            empty(c, in, Lang.t("No party yet"), u);
            return;
        }
        if (!active.isEmpty()) list = active;   // the column picks from the party in play
        JSONObject o = list.get(0);
        for (JSONObject m : list) if (m.optInt("i") == session.member) o = m;
        session.member = o.optInt("i");
        RectF face = new RectF(in.left, in.top, in.left + 132 * u, in.top + 132 * u);
        drawFace(c, face, o, u);
        float x = face.right + 22 * u;
        label(c, memberName(o), x, in.top + 44 * u, 38 * u, TEXT, Paint.Align.LEFT, bold);
        String sub = Lang.f("Lv %d", o.optInt("lv")) + "   ·   " + Lang.t(o.optInt("row") == 1 ? "Back row" : "Front row");
        String tags = statusTags(o.optInt("st1"), (o.optInt("st1") & 0x80) != 0);
        label(c, tags.isEmpty() ? sub : sub + "   ·   " + tags, x, in.top + 84 * u, 26 * u, LABEL, Paint.Align.LEFT, regular);
        label(c, "EXP " + String.format(Locale.US, "%,d", o.optInt("exp")), x, in.top + 122 * u, 26 * u, TEXT, Paint.Align.LEFT, regular);
        float mid = in.centerX(), y = in.top + 190 * u, row = 46 * u;
        JSONArray stats = o.optJSONArray("stats"), gear = o.optJSONArray("gear");
        detail(c, "HP", o.optInt("hp") + " / " + o.optInt("mhp"), in.left, mid - 24 * u, y, u);
        detail(c, "MP", o.optInt("mp") + " / " + o.optInt("mmp"), in.left, mid - 24 * u, y + row, u);
        for (int i = 0; stats != null && i < STATS.length; i++) {
            detail(c, Lang.t(STATS[i]), Integer.toString(stats.optInt(i)), in.left, mid - 24 * u, y + (i + 2) * row, u);
        }
        for (int i = 0; gear != null && i < SLOTS.length; i++) {
            detail(c, Lang.t(SLOTS[i]), session.data.item(gear.optInt(i, -1)), mid + 24 * u, in.right, y + i * row, u);
        }
        detail(c, Lang.t("Esper"), session.data.esper(o.optInt("esper", 255)), mid + 24 * u, in.right, y + 6 * row, u);
        if (list.size() > 1 && !partyHidden && !narrow) {
            label(c, Lang.t("Tap a party member on the left to see them here"), in.centerX(), in.bottom - 6 * u, 22 * u, DIM, Paint.Align.CENTER, regular);
        }
    }

    private void detail(Canvas c, String title, String value, float left, float right, float y, float u) {
        label(c, title, left, y, 24 * u, LABEL, Paint.Align.LEFT, regular);
        text.setTextSize(24 * u);
        float tw = text.measureText(title) + 16 * u;
        label(c, ellipsize(value, right - left - tw, 27 * u, regular), right, y, 27 * u, TEXT, Paint.Align.RIGHT, regular);
        rowLine(c, left, right, y + 14 * u, u);
    }

    // ---- panels -------------------------------------------------------------------------------

    private void drawFoes(Canvas c, RectF in, float u) {
        JSONArray foes = state.optJSONArray("foes");
        label(c, Lang.t("Enemies"), in.left, in.top + 30 * u, 30 * u, TEXT, Paint.Align.LEFT, bold);
        if (foes == null || foes.length() == 0) {
            empty(c, in, Lang.t("No enemies left"), u);
            return;
        }
        listRect.set(in.left, in.top + 50 * u, in.right, in.bottom);
        float rh = 88 * u, start = listRect.top - scroll;
        for (int i = 0; i < foes.length(); i++) {
            JSONObject e = foes.optJSONObject(i);
            if (e == null) continue;
            float y = start + i * rh;
            int hp = e.optInt("hp"), mhp = e.optInt("mhp");
            double f = mhp > 0 ? (double) hp / mhp : 0;
            label(c, session.data.monster(e.optInt("id")), in.left, y + 36 * u, 28 * u, hp == 0 ? DIM : TEXT, Paint.Align.LEFT, bold);
            label(c, hp + " / " + mhp, in.right, y + 36 * u, 26 * u, TEXT, Paint.Align.RIGHT, regular);
            bar(c, in.left, y + 52 * u, in.width(), 12 * u, f, hp == 0 ? HP_CRIT : f < 0.25 ? HP_CRIT : f < 0.5 ? HP_LOW : HP_BAR);
            rowLine(c, in.left, in.right, y + rh - 6 * u, u);
        }
        contentH = foes.length() * rh;
    }

    // ---- the touch battle menu (Auto in battle) -----------------------------------------------
    // The game's own battle menu, mirrored ("bm" in the snapshot): whose turn, the command list,
    // the Item list, the target list. A tap moves the game's cursor there and presses OK (the
    // native side measures the cursor after every press), so the pad and taps can be mixed.

    private void battle(int op, int arg) {
        battleRequest = commands.battle(op, arg);
    }

    private void drawBattle(Canvas c, RectF in, float u) {
        JSONObject bm = state.optJSONObject("bm");
        if (bm == null) {
            drawFoes(c, in, u);
            return;
        }
        float gap = 12 * u, y = in.top;
        // the enemies: one small tile each
        JSONArray foes = state.optJSONArray("foes");
        int nf = foes == null ? 0 : foes.length();
        if (nf > 0) {
            int cols = Math.min(3, nf), rows = Math.min(2, (nf + cols - 1) / cols);
            float tw = (in.width() - (cols - 1) * 10 * u) / cols, th = 64 * u;
            for (int i = 0; i < Math.min(nf, cols * 2); i++) {
                JSONObject e = foes.optJSONObject(i);
                if (e == null) continue;
                float x = in.left + (i % cols) * (tw + 10 * u), ty = y + (i / cols) * (th + 8 * u);
                int hp = e.optInt("hp"), mhp = e.optInt("mhp");
                double f = mhp > 0 ? (double) hp / mhp : 0;
                label(c, ellipsize(session.data.monster(e.optInt("id")), tw * 0.62f, 24 * u, bold), x, ty + 26 * u, 24 * u,
                        hp == 0 ? DIM : TEXT, Paint.Align.LEFT, bold);
                label(c, Integer.toString(hp), x + tw, ty + 26 * u, 22 * u, TEXT, Paint.Align.RIGHT, regular);
                bar(c, x, ty + 38 * u, tw, 10 * u, f, f < 0.25 ? HP_CRIT : f < 0.5 ? HP_LOW : HP_BAR);
            }
            y += rows * (th + 8 * u);
            rowLine(c, in.left, in.right, y, u);
            y += gap;
        }
        // whose turn
        int slot = bm.optInt("slot", -1), mode = bm.optInt("mode");
        JSONObject who = memberInSlot(slot);
        String turn = slot < 0 ? Lang.t("Waiting for a turn…")
                : Lang.f("%s's turn", who == null ? Lang.f("Slot %d", slot + 1) : memberName(who));
        label(c, turn, in.left, y + 34 * u, 34 * u, slot < 0 ? DIM : GOLD, Paint.Align.LEFT, bold);
        y += 58 * u;
        // OK and Back, for anything the buttons above do not cover (the controller moves the hand)
        float padH = 78 * u;
        RectF padRow = new RectF(in.left, in.bottom - padH, in.right, in.bottom);
        drawPadRow(c, padRow, u);
        RectF menu = new RectF(in.left, y, in.right, padRow.top - gap);
        if (slot < 0) {
            empty(c, menu, Lang.t("The menu comes up here on a character's turn"), u);
        } else if (mode == MODE_COMMANDS) {
            drawCommandButtons(c, menu, bm, u);
        } else if (mode == MODE_LIST && bm.optInt("chosen") == CMD_ITEMS) {
            drawBattleItems(c, menu, bm, u);
        } else if (mode == MODE_LIST) {
            empty(c, menu, Lang.t("Choose on the game screen with the controller, then OK"), u);
        } else if (mode == MODE_TARGETS) {
            drawTargets(c, menu, bm, u);
        } else {
            empty(c, menu, "…", u);
        }
    }

    /** The party member fighting in battle slot `slot`, or null. */
    private JSONObject memberInSlot(int slot) {
        if (slot < 0) return null;
        for (JSONObject m : members()) if (m.optInt("fight", -1) == slot) return m;
        for (JSONObject m : currentParty()) if (m.optInt("slot") == slot) return m;
        return null;
    }

    private void drawCommandButtons(Canvas c, RectF r, JSONObject bm, float u) {
        JSONArray cmds = bm.optJSONArray("cmds");
        List<int[]> list = new ArrayList<>();               // {place in the game's list, command}
        for (int i = 0; cmds != null && i < cmds.length(); i++) {
            int id = cmds.optInt(i, 255);
            if (id != 255 && session.data.hasCommand(id)) list.add(new int[] {i, id});   // the game hides unnamed ones too
        }
        if (list.isEmpty()) {
            empty(c, r, Lang.t("No commands"), u);
            return;
        }
        int cols = 2, rows = (list.size() + 1) / 2, cur = bm.optInt("cur", -1);
        float gap = 12 * u, bw = (r.width() - gap) / cols, bh = Math.min(120 * u, (r.height() - (rows - 1) * gap) / rows);
        for (int k = 0; k < list.size(); k++) {
            int place = list.get(k)[0], id = list.get(k)[1];
            float x = r.left + (k % cols) * (bw + gap), y = r.top + (k / cols) * (bh + gap);
            RectF b = new RectF(x, y, x + bw, y + bh);
            bigButton(c, b, session.data.command(id), place == cur, u, () -> battle(BM_COMMAND, place));
        }
    }

    /** The target list: the game reuses the command list's places for its targets (each one's
     *  ID: a party member's actor ID first). A tap moves the hand there and confirms. */
    private void drawTargets(Canvas c, RectF r, JSONObject bm, float u) {
        JSONArray ids = bm.optJSONArray("cmds");
        List<String> names = targetNames(bm);
        int cur = bm.optInt("cur", -1);
        float gap = 12 * u, y = r.top;
        label(c, Lang.t("Choose who"), r.left, y + 30 * u, 28 * u, TEXT, Paint.Align.LEFT, regular);
        y += 48 * u;
        int cols = 2, rows = Math.max(1, (names.size() + 1) / 2);
        float bw = (r.width() - gap) / cols, bh = Math.min(96 * u, (r.bottom - y - (rows - 1) * gap) / rows);
        for (int k = 0; k < names.size(); k++) {
            int place = k;
            float x = r.left + (k % cols) * (bw + gap), by = y + (k / cols) * (bh + gap);
            bigButton(c, new RectF(x, by, x + bw, by + bh), names.get(k), place == cur, u, () -> battle(BM_TARGET, place));
        }
        if (names.isEmpty()) label(c, Lang.t("Move the hand with the controller, then OK"), r.left, y + 30 * u, 26 * u, DIM, Paint.Align.LEFT, regular);
    }

    /** The target list's names, by place: the game puts the targets at the front of the command
     *  list's places, so they are named only when that front is exactly the party (by battle slot:
     *  "party" in "bm") or exactly the enemies (by monster ID). Empty when neither fits. */
    private List<String> targetNames(JSONObject bm) {
        List<String> names = new ArrayList<>();
        JSONArray ids = bm.optJSONArray("cmds"), slots = bm.optJSONArray("party"), foes = state.optJSONArray("foes");
        if (ids == null) return names;
        List<Integer> party = new ArrayList<>();
        for (int i = 0; slots != null && i < slots.length(); i++) if (slots.optInt(i, 255) != 255) party.add(slots.optInt(i));
        boolean allies = !party.isEmpty() && ids.length() >= party.size();
        for (int k = 0; allies && k < party.size(); k++) allies = ids.optInt(k) == party.get(k);
        if (allies) {
            for (int id : party) {
                String name = Lang.t("Ally");
                for (JSONObject m : members()) if (m.optInt("actor", -1) == id) name = memberName(m);
                names.add(name);
            }
            return names;
        }
        int nf = foes == null ? 0 : foes.length();
        boolean enemies = nf > 0 && ids.length() >= nf;
        for (int k = 0; enemies && k < nf; k++) enemies = ids.optInt(k) == (foes.optJSONObject(k).optInt("id") & 0xFF);
        for (int k = 0; enemies && k < nf; k++) names.add(session.data.monster(foes.optJSONObject(k).optInt("id")));
        return names;
    }

    /** The Item list the game opened, in its order: the inventory, either all of it or only what is
     *  used from a battle (the native side checks which by the list's length). */
    private void drawBattleItems(Canvas c, RectF r, JSONObject bm, float u) {
        List<int[]> shown = battleItems(bm.optInt("list"));
        if (shown.isEmpty()) {
            empty(c, r, Lang.t("No items"), u);
            return;
        }
        listRect.set(r);
        int cols = 2, cur = bm.optInt("lcur", -1);
        float gap = 10 * u, cw = (r.width() - gap) / cols, rh = 72 * u, start = r.top - scroll;
        for (int i = 0; i < shown.size(); i++) {
            int id = shown.get(i)[0], count = shown.get(i)[1];
            float x = r.left + (i % cols) * (cw + gap), y = start + (i / cols) * (rh + 8 * u);
            if (y + rh < r.top - 4 * u || y > r.bottom + 4 * u) continue;
            RectF b = new RectF(x, y, x + cw, y + rh);
            boolean at = i == cur;
            deckButton(c, b, at, pressedOn(b), u);
            String n = Integer.toString(count);
            text.setTextSize(26 * u);
            float nw = text.measureText(n) + 24 * u;
            label(c, ellipsize(session.data.item(id), cw - nw - 24 * u, 28 * u, bold), b.left + 18 * u, b.centerY() + 10 * u,
                    28 * u, at ? GOLD : TEXT, Paint.Align.LEFT, bold);
            label(c, n, b.right - 18 * u, b.centerY() + 10 * u, 26 * u, LABEL, Paint.Align.RIGHT, regular);
            RectF hit = new RectF(b);
            if (hit.intersect(r)) hits.add(new Hit(hit, () -> battle(BM_ITEM, id), true));
        }
        contentH = ((shown.size() + cols - 1) / cols) * (rh + 8 * u);
    }

    /** The Items tab: in battle the Item command with that item (then its target is chosen);
     *  in the field the game's own menu uses it (FF6_BATTLE_FIELD_ITEM). */
    private void useItem(int id) {
        if (battle()) {
            battle(BM_ITEM, id);
            show(TAB_AUTO);
        } else {
            pickItem = id;                          // then who gets it, as the game's Items menu asks
            commands.set(SET_SOUND, SOUND_SELECT);
            invalidate();
        }
    }

    /** The current party in the order the game's Items menu lists it (by battle slot). */
    private List<JSONObject> currentParty() {
        int party = state.optInt("cparty", 0);
        List<JSONObject> all = members(), list = new ArrayList<>();
        for (JSONObject m : all) if (m.optInt("party") == party) list.add(m);
        if (list.isEmpty() && !all.isEmpty()) {     // the party number did not match: the first party
            int first = all.get(0).optInt("party");
            for (JSONObject m : all) if (m.optInt("party") == first) list.add(m);
        }
        list.sort((a, b) -> a.optInt("slot") - b.optInt("slot"));
        return list;
    }

    /** "Use <item> on…": the party as the game's Items menu shows it; a tap uses it there. */
    private void drawItemTarget(Canvas c, RectF panel, float u) {
        RectF box = new RectF(panel.left + 30 * u, panel.top + 40 * u, panel.right - 30 * u, panel.bottom - 40 * u);
        paint.setShader(null);
        paint.setColor(0xC0000010);
        c.drawRect(panel, paint);
        window(c, box, u, false);
        hits.add(new Hit(panel, () -> { }, false));                 // taps outside the buttons do nothing
        int id = pickItem;
        label(c, ellipsize(Lang.f("Use %s on…", session.data.item(id)), box.width() - 48 * u, 32 * u, bold), box.left + 24 * u,
                box.top + 52 * u, 32 * u, GOLD, Paint.Align.LEFT, bold);
        List<JSONObject> party = currentParty();
        float gap = 12 * u, y = box.top + 80 * u, bh = Math.min(104 * u, (box.height() - 200 * u) / Math.max(1, party.size()));
        for (int k = 0; k < party.size(); k++) {
            JSONObject m = party.get(k);
            int battleSlot = m.optInt("slot");                    // the game names party members by battle slot
            RectF b = new RectF(box.left + 24 * u, y + k * (bh + gap), box.right - 24 * u, y + k * (bh + gap) + bh);
            deckButton(c, b, false, pressedOn(b), u);
            label(c, memberName(m), b.left + 24 * u, b.centerY() + 11 * u, 32 * u, TEXT, Paint.Align.LEFT, bold);
            String hp = "HP " + m.optInt("hp") + "/" + m.optInt("mhp") + (m.optInt("mmp") > 0 ? "   MP " + m.optInt("mp") + "/" + m.optInt("mmp") : "");
            label(c, hp, b.right - 24 * u, b.centerY() + 10 * u, 26 * u, LABEL, Paint.Align.RIGHT, regular);
            hits.add(new Hit(b, () -> {
                pickItem = -1;
                commands.set(SET_SOUND, SOUND_SELECT);
                battle(BM_FIELD_ITEM, id | battleSlot << 12);
                note(Lang.f("Using %s…", session.data.item(id)));
            }, true));
        }
        RectF cancel = new RectF(box.right - 24 * u - 240 * u, box.bottom - 96 * u, box.right - 24 * u, box.bottom - 20 * u);
        bigButton(c, cancel, Lang.t("Cancel"), false, u, () -> {
            pickItem = -1;
            invalidate();
        });
    }

    /** The inventory as the battle Item list shows it: {item, count}. */
    private List<int[]> battleItems(int listed) {
        List<int[]> all = new ArrayList<>(), usable = new ArrayList<>();
        JSONArray items = state.optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONArray it = items.optJSONArray(i);
            if (it == null) continue;
            int id = it.optInt(0), count = it.optInt(1);
            all.add(new int[] {id, count});
            if (id >= 0xE7 && id <= 0xFE) usable.add(new int[] {id, count});
        }
        return listed == usable.size() && listed != all.size() ? usable : all;
    }

    /** OK and Back under the battle menu. The arrows are gone: the controller moves the hand. */
    private void drawPadRow(Canvas c, RectF r, float u) {
        String[] labels = {"OK", Lang.t("Back")};
        int[] buttons = {PAD_A, PAD_B};
        float gap = 10 * u, bw = (r.width() - gap * (labels.length - 1)) / labels.length;
        for (int i = 0; i < labels.length; i++) {
            RectF b = new RectF(r.left + i * (bw + gap), r.top, r.left + i * (bw + gap) + bw, r.bottom);
            int button = buttons[i];
            deckButton(c, b, false, pressedOn(b), u);
            label(c, labels[i], b.centerX(), b.centerY() + 11 * u, 30 * u, TEXT, Paint.Align.CENTER, bold);
            hits.add(new Hit(b, () -> battle(BM_PAD, button), true));
        }
    }

    /** A large command button; `at` outlines it in gold (the game's cursor is there). */
    private void bigButton(Canvas c, RectF b, String text, boolean at, float u, Runnable run) {
        deckButton(c, b, at, pressedOn(b), u);
        label(c, text, b.centerX(), b.centerY() + 13 * u, fit(text, b.width() - 24 * u, 36 * u, bold), at ? GOLD : TEXT,
                Paint.Align.CENTER, bold);
        hits.add(new Hit(b, run, true));
    }

    private void drawItems(Canvas c, RectF in, float u) {
        JSONArray items = state.optJSONArray("items");
        if (items == null || items.length() == 0) {
            empty(c, in, Lang.t("No items"), u);
            return;
        }
        listRect.set(in);
        int cols = 2;
        float font = (embedded ? 32 : 26) * u;
        float colGap = 28 * u, cw = (in.width() - colGap) / cols, rh = 2 * font, start = in.top - scroll;
        for (int i = 0; i < items.length(); i++) {
            JSONArray it = items.optJSONArray(i);
            if (it == null) continue;
            float x = in.left + (i % cols) * (cw + colGap), y = start + (i / cols) * rh;
            if (y + rh < in.top - 4 * u || y > in.bottom + 4 * u) continue;
            String count = String.valueOf(it.optInt(1));
            text.setTextSize(font);
            float nw = text.measureText(count) + 16 * u;
            label(c, ellipsize(session.data.item(it.optInt(0)), cw - nw, font, regular), x, y + rh / 2 + 9 * u,
                    font, TEXT, Paint.Align.LEFT, regular);
            label(c, count, x + cw, y + rh / 2 + 9 * u, font, LABEL, Paint.Align.RIGHT, regular);
            if (i % cols == cols - 1 || i == items.length() - 1) rowLine(c, in.left, in.right, y + rh, u);
            int id = it.optInt(0);
            RectF hit = new RectF(x, y, x + cw, y + rh);
            if (hit.intersect(in)) hits.add(new Hit(hit, () -> useItem(id), true));
        }
        contentH = ((items.length() + cols - 1) / cols) * rh;
    }

    /** A setting's name on the left and its choices on the right, the chosen one lit. */
    private void optionRow(Canvas c, RectF in, float top, float h, String name, String[] options, int chosen,
                           java.util.function.IntConsumer pick, float u) {
        float nameW = Math.min(250 * u, in.width() * 0.34f), gap = 10 * u;
        label(c, name, in.left, top + h / 2 + 10 * u, fit(name, nameW - 14 * u, 28 * u, regular), TEXT,
                Paint.Align.LEFT, regular);
        float x0 = in.left + nameW, ow = (in.right - x0 - (options.length - 1) * gap) / options.length;
        for (int i = 0; i < options.length; i++) {
            int choice = i;
            RectF r = new RectF(x0 + i * (ow + gap), top, x0 + i * (ow + gap) + ow, top + h);
            boolean on = i == chosen;
            deckButton(c, r, on, pressedOn(r), u);
            label(c, options[i], r.centerX(), r.centerY() + 9 * u, fit(options[i], r.width() - 12 * u, 26 * u, bold),
                    on ? GOLD : TEXT, Paint.Align.CENTER, bold);
            hits.add(new Hit(r, () -> pick.accept(choice), true));
        }
    }

    private void drawKeys(Canvas c, RectF in, float u) {
        JSONArray keys = state.optJSONArray("keys");
        if (keys == null || keys.length() == 0) {
            empty(c, in, Lang.t("No key items yet"), u);
            return;
        }
        listRect.set(in);
        float rh = 52 * u, start = in.top - scroll;
        for (int i = 0; i < keys.length(); i++) {
            float y = start + i * rh;
            label(c, session.data.keyItem(keys.optInt(i)), in.left, y + rh / 2 + 9 * u, 27 * u, TEXT, Paint.Align.LEFT, regular);
            rowLine(c, in.left, in.right, y + rh, u);
        }
        contentH = keys.length() * rh;
    }

    /** A list's words, looked up (they are kept in English). */
    private static String[] shown(String[] words) {
        String[] out = new String[words.length];
        for (int i = 0; i < words.length; i++) out[i] = Lang.t(words[i]);
        return out;
    }

    private void drawExtras(Canvas c, RectF in, float u) {
        // the deck's boosters, every choice in view
        float gap = 16 * u;
        float bh = Math.min(112 * u, (in.height() - 6 * gap) / 5.4f), step = bh + gap;
        optionRow(c, in, in.top, bh, Lang.t("Game speed"), SPEEDS, gameSpeed() - 1, i -> {
            commands.set(SET_GAME_SPEED, i + 1);
            gameSpeedNote(i + 1);
        }, u);
        optionRow(c, in, in.top + step, bh, Lang.t("Battle speed"), SPEEDS, battleSpeed() - 1, i -> {
            commands.set(SET_SPEED, i + 1);
            speedNote(i + 1);
        }, u);
        int rate = 2;
        for (int i = 0; i < RATES.length; i++) if (RATES[i] == encounters()) rate = i;
        float second = in.top + 2 * step;
        optionRow(c, in, second, bh, Lang.t("Random battles"), shown(RATE_NAMES), rate, i -> setEncounters(RATES[i]), u);

        float top = second + bh + 2 * gap;
        rowLine(c, in.left, in.right, top, u);
        top += 2 * gap;
        float height = Math.min(146 * u, (in.bottom - top - gap) / 2);
        extrasLink(c, new RectF(in.left, top, in.right, top + height), true, u);
        top += height + gap;
        extrasLink(c, new RectF(in.left, top, in.right, top + height), false, u);
    }

    /** The entire row opens the editor. Switching cheats on always takes a separate tap. */
    private void extrasLink(Canvas c, RectF r, boolean cheats, float u) {
        boolean on = cheats && commands.cheatsEnabled();
        deckButton(c, r, on, pressedOn(r), u);
        float x = r.left + 54 * u, y = r.centerY();
        paint.setColor(GOLD);
        paint.setStrokeWidth(4 * u);
        paint.setStrokeCap(Paint.Cap.ROUND);
        if (cheats) {
            for (int i = -1; i <= 1; i++) {
                float cy = y + i * 16 * u;
                c.drawLine(x - 21 * u, cy, x + 21 * u, cy, paint);
                c.drawCircle(x + (i == 0 ? 10 : -10) * u, cy, 6 * u, paint);
            }
        } else {
            for (int i = -1; i <= 1; i++) {
                float left = x + (i * 16 - 5) * u;
                c.drawRoundRect(left, y - (7 + i * 12) * u, left + 10 * u, y + 19 * u, 3 * u, 3 * u, paint);
            }
        }
        float end = r.right - 62 * u;
        if (cheats) {
            String status = Lang.t(on ? "On" : "Off");
            float width = Math.min(210 * u, r.width() * 0.3f);
            label(c, status, end, y + 10 * u, fit(status, width, 30 * u, bold),
                    on ? GOLD : DIM, Paint.Align.RIGHT, bold);
            end -= width;
        }
        String name = Lang.t(cheats ? "Cheats" : "Player info");
        float fs = fit(name, end - x - 52 * u, 34 * u, bold);
        label(c, name, x + 48 * u, y + fs * 0.35f, fs, TEXT, Paint.Align.LEFT, bold);
        label(c, "›", r.right - 30 * u, y + 13 * u, 42 * u, GOLD, Paint.Align.CENTER, bold);
        hits.add(new Hit(r, cheats ? () -> editor = commands.cheats(this, session.data) : () -> show(SHOW_INFO), true));
    }

    private void drawPlayerInfo(Canvas c, RectF in, float u) {
        float backW = Math.min(in.width() * 0.35f, 220 * u);
        RectF back = new RectF(in.left, in.top, in.left + backW, in.top + 82 * u);
        bigButton(c, back, "‹ " + Lang.t("Back"), false, u, () -> show(TAB_EXTRAS));
        String heading = Lang.t("Player info");
        label(c, heading, in.right, back.centerY() + 12 * u,
                fit(heading, in.width() - backW - 24 * u, 36 * u, title), GOLD, Paint.Align.RIGHT, title);
        JSONObject k = state.optJSONObject("counters");
        String[][] rows = {
                {Lang.t("Steps"), String.format(Locale.US, "%,d", state.optLong("steps"))},
                {Lang.t("Espers"), k == null ? "-" : k.optInt("espers") + " / 27"},
                {Lang.t("Bushido (Cyan)"), k == null ? "-" : k.optInt("bushido") + " / 8"},
                {Lang.t("Blitzes (Sabin)"), k == null ? "-" : k.optInt("blitz") + " / 8"},
                {Lang.t("Lores (Strago)"), k == null ? "-" : k.optInt("lores") + " / 24"},
                {Lang.t("Rages (Gau)"), k == null ? "-" : String.valueOf(k.optInt("rages"))},
                {Lang.t("Dances (Mog)"), k == null ? "-" : k.optInt("dances") + " / 8"},
        };
        float y = back.bottom + 16 * u, rh = Math.min(100 * u, (in.bottom - y) / rows.length);
        for (int i = 0; i < rows.length; i++) {
            float ry = y + i * rh, fs = Math.min(32 * u, rh * 0.53f);
            float baseline = ry + rh / 2 + fs * 0.36f;
            label(c, rows[i][0], in.left, baseline, fit(rows[i][0], in.width() * 0.65f, fs, regular),
                    LABEL, Paint.Align.LEFT, regular);
            label(c, rows[i][1], in.right, baseline, fit(rows[i][1], in.width() * 0.32f, fs, bold),
                    TEXT, Paint.Align.RIGHT, bold);
            if (i < rows.length - 1) rowLine(c, in.left, in.right, ry + rh, u);
        }
    }

    private void drawJournal(Canvas c, RectF in, float u) {
        label(c, Lang.t("Journal"), in.left, in.top + 30 * u, 30 * u, TEXT, Paint.Align.LEFT, bold);
        label(c, Lang.t("Visited this session"), in.right, in.top + 30 * u, 24 * u, LABEL, Paint.Align.RIGHT, regular);
        int count = session.routes.size();
        if (count == 0) {
            empty(c, in, Lang.t("Places appear as you explore"), u);
            return;
        }
        listRect.set(in.left, in.top + 50 * u, in.right, in.bottom);
        List<Integer> visited = new ArrayList<>(session.routes.keySet());
        float rh = 56 * u, start = listRect.top - scroll;
        for (int i = 0; i < count; i++) {
            float y = start + i * rh;
            int id = visited.get(count - 1 - i);
            label(c, session.data.place(id), in.left, y + rh / 2 + 9 * u, 27 * u, TEXT, Paint.Align.LEFT, regular);
            label(c, id == mapView.current() ? Lang.t("Here") : Lang.t("Show route"), in.right, y + rh / 2 + 9 * u, 24 * u, LABEL, Paint.Align.RIGHT, regular);
            rowLine(c, in.left, in.right, y + rh, u);
            RectF row = new RectF(in.left, y, in.right, y + rh);
            if (row.intersect(listRect)) hits.add(new Hit(row, () -> viewRoute(id), false));
        }
        contentH = count * rh;
    }

    private void viewRoute(int id) {
        show(TAB_MAP);
        mapView.inspect(id);
    }

    /** The map fills the panel edge to edge. */
    private void drawMap(Canvas c, RectF in, float u) {
        RectF area = new RectF(in.left - 14 * u, in.top - 10 * u, in.right + 14 * u, in.bottom + 10 * u);
        mapView.draw(c, area, u);
        mapRect.set(area);
    }

    // ---- shapes and text ----------------------------------------------------------------------

    private void window(Canvas c, RectF r, float u, boolean lit) {
        float rad = 12 * u;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, lit ? pressedTop : winTop, winBottom, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth((lit ? 3 : 2) * u);
        paint.setColor(FRAME);
        c.drawRoundRect(r, rad, rad, paint);
        paint.setStrokeWidth(u);
        paint.setColor(FRAME_DARK);
        RectF in = new RectF(r.left + 5 * u, r.top + 5 * u, r.right - 5 * u, r.bottom - 5 * u);
        c.drawRoundRect(in, rad * 0.7f, rad * 0.7f, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void tabShape(Canvas c, RectF r, boolean selected, boolean hot, float u) {
        float rad = 12 * u;
        paint.setStyle(Paint.Style.FILL);
        if (selected) paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, GOLD_A, GOLD_B, Shader.TileMode.CLAMP));
        else paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, hot ? pressedTop : winTop, winBottom, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2 * u);
        paint.setColor(selected ? 0xFFF8E6A8 : FRAME);
        c.drawRoundRect(r, rad, rad, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void deckButton(Canvas c, RectF r, boolean on, boolean hot, float u) {
        float rad = 12 * u;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(0, r.top, 0, r.bottom, hot ? pressedTop : on ? deckTop : winTop,
                on ? deckBottom : winBottom, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth((on ? 3 : 2) * u);
        paint.setColor(on ? GOLD : FRAME);
        c.drawRoundRect(r, rad, rad, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    /** Small line icons for the command deck. */
    private void deckIcon(Canvas c, int cmd, float cx, float cy, int color, float u) {
        paint.setShader(null);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(4 * u);
        paint.setStrokeCap(Paint.Cap.ROUND);
        float s = 18 * u;
        switch (cmd) {
            case CMD_MENU:
                for (int i = -1; i <= 1; i++) c.drawLine(cx - s, cy + i * s * 0.6f, cx + s, cy + i * s * 0.6f, paint);
                break;
            case CMD_SAVE: {
                RectF r = new RectF(cx - s, cy - s, cx + s, cy + s);
                c.drawRoundRect(r, 4 * u, 4 * u, paint);
                c.drawRect(cx - s * 0.5f, cy - s, cx + s * 0.4f, cy - s * 0.35f, paint);
                c.drawRect(cx - s * 0.6f, cy + s * 0.15f, cx + s * 0.6f, cy + s, paint);
                break;
            }
            case CMD_LOAD: {
                Path p = new Path();
                p.moveTo(cx - s, cy + s * 0.8f);
                p.lineTo(cx - s, cy - s * 0.8f);
                p.lineTo(cx - s * 0.3f, cy - s * 0.8f);
                p.lineTo(cx - s * 0.1f, cy - s * 0.5f);
                p.lineTo(cx + s, cy - s * 0.5f);
                p.lineTo(cx + s, cy + s * 0.8f);
                p.close();
                c.drawPath(p, paint);
                break;
            }
            case CMD_SPEED: {
                paint.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 2; i++) {
                    float x0 = cx - s + i * s;
                    Path p = new Path();
                    p.moveTo(x0, cy - s * 0.7f);
                    p.lineTo(x0 + s, cy);
                    p.lineTo(x0, cy + s * 0.7f);
                    p.close();
                    c.drawPath(p, paint);
                }
                break;
            }
            case CMD_BATTLES: {
                Path p = new Path();
                p.moveTo(cx, cy - s);
                p.lineTo(cx + s * 0.9f, cy - s * 0.6f);
                p.lineTo(cx + s * 0.75f, cy + s * 0.3f);
                p.lineTo(cx, cy + s);
                p.lineTo(cx - s * 0.75f, cy + s * 0.3f);
                p.lineTo(cx - s * 0.9f, cy - s * 0.6f);
                p.close();
                c.drawPath(p, paint);
                break;
            }
            case CMD_AUTO: {
                c.drawCircle(cx, cy, s, paint);
                paint.setStyle(Paint.Style.FILL);
                Path p = new Path();
                p.moveTo(cx - s * 0.28f, cy - s * 0.5f);
                p.lineTo(cx + s * 0.55f, cy);
                p.lineTo(cx - s * 0.28f, cy + s * 0.5f);
                p.close();
                c.drawPath(p, paint);
                break;
            }
        }
        paint.setStyle(Paint.Style.FILL);
    }

    /** The journal: a closed book. */
    private void drawBook(Canvas c, RectF b, boolean hot, float u) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(hot ? 0xFFFFF4D0 : 0xFFF4EBD0);
        c.drawRoundRect(b, 6 * u, 6 * u, paint);
        paint.setColor(0xFF8A5A2A);
        c.drawRect(b.left, b.top, b.left + 10 * u, b.bottom, paint);
        paint.setColor(0xFF6A7AB0);
        for (int i = 1; i <= 3; i++) {
            float y = b.top + i * b.height() / 4.5f + 4 * u;
            c.drawRect(b.left + 18 * u, y, b.right - 10 * u, y + 3 * u, paint);
        }
    }

    private void label(Canvas c, String s, float x, float y, float size, int color, Paint.Align align, Typeface face) {
        text.setTypeface(face);
        text.setTextSize(size);
        text.setTextAlign(align);
        if (color != GOLD_INK) {
            text.setColor(0x90000000);
            c.drawText(s, x + size * 0.04f, y + size * 0.04f, text);
        }
        text.setColor(color);
        c.drawText(s, x, y, text);
    }

    private float fit(String s, float width, float size, Typeface face) {
        text.setTypeface(face);
        text.setTextSize(size);
        float w = text.measureText(s);
        return w <= width ? size : size * width / w;
    }

    private String ellipsize(String s, float width, float size, Typeface face) {
        text.setTypeface(face);
        text.setTextSize(size);
        if (width <= 0 || text.measureText(s) <= width) return s;
        String dots = "…";
        int n = s.length();
        while (n > 0 && text.measureText(s.substring(0, n) + dots) > width) n--;
        return s.substring(0, n) + dots;
    }

    private void empty(Canvas c, RectF r, String message, float u) {
        label(c, message, r.centerX(), r.centerY(), 28 * u, DIM, Paint.Align.CENTER, regular);
    }

    private void rowLine(Canvas c, float left, float right, float y, float u) {
        paint.setShader(null);
        paint.setColor(rowLine);
        c.drawRect(left, y - u, right, y + u, paint);
    }

    private static String statusTags(int st1, boolean ko) {
        if (ko) return "KO";
        StringBuilder s = new StringBuilder();
        String[] names = {Lang.t("Blind"), Lang.t("Zombie"), Lang.t("Poison"), Lang.t("Magitek"), Lang.t("Clear"), Lang.t("Imp"), Lang.t("Stone")};
        for (int i = 0; i < names.length; i++) {
            if ((st1 & (1 << i)) == 0) continue;
            if (s.length() > 0) s.append(" · ");
            s.append(names[i]);
        }
        return s.toString();
    }

    private void bar(Canvas c, float x, float y, float w, float h, double f, int color) {
        f = Math.max(0, Math.min(1, f));
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(barBack);
        c.drawRoundRect(new RectF(x, y, x + w, y + h), h / 2, h / 2, paint);
        if (f > 0) {
            paint.setColor(color);
            c.drawRoundRect(new RectF(x, y, x + (float) (w * f), y + h), h / 2, h / 2, paint);
        }
    }

    // ---- touch --------------------------------------------------------------------------------

    private Hit hitAt(float x, float y) {
        for (int i = hits.size() - 1; i >= 0; i--) if (hits.get(i).rect.contains(x, y)) return hits.get(i);
        return null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            boolean dimmed = dimTarget || dim > 0.05f;
            awakeUntil = SystemClock.uptimeMillis() + AWAKE_MS;
            swallowTouch = dimmed;
            if (dimmed) updateDim();
        }
        if (swallowTouch) {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) swallowTouch = false;
            return true;
        }
        int i = e.getActionIndex();
        if (mapGesture) pinch.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                downX = lastX = e.getX(i);
                downY = lastY = e.getY(i);
                dragged = false;
                pressed = hitAt(downX, downY);              // the map's own buttons first
                mapGesture = pressed == null && mapRect.contains(downX, downY);
                listGesture = listRect.contains(downX, downY);
                if (mapGesture) pinch.onTouchEvent(e);
                if (pressed != null) invalidate();
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN:
                dragged = true;
                pressed = null;
                return true;
            case MotionEvent.ACTION_UP: {
                Hit h = pressed;
                pressed = null;
                if (!dragged && h != null && h.rect.contains(e.getX(i), e.getY(i))) {
                    if (h.feedback) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    h.run.run();
                    performClick();
                } else if (!dragged && mapGesture) {
                    mapView.tap(e.getX(i), e.getY(i));
                    performClick();
                }
                mapGesture = listGesture = false;
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int remaining = i == 0 ? 1 : 0;
                lastX = e.getX(remaining);
                lastY = e.getY(remaining);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                float x = e.getX(), y = e.getY();
                if (!dragged && Math.hypot(x - downX, y - downY) > touchSlop) {
                    dragged = true;
                    if (pressed != null) {
                        pressed = null;
                        invalidate();
                    }
                }
                if (dragged && e.getPointerCount() == 1 && !pinch.isInProgress()) {
                    if (mapGesture) {
                        mapView.pan(x - lastX, y - lastY);
                    } else if (listGesture) {
                        scroll = Math.max(0, scroll - y + lastY);
                        invalidate();
                    }
                }
                lastX = x;
                lastY = y;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                mapGesture = listGesture = false;
                pressed = null;
                invalidate();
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
