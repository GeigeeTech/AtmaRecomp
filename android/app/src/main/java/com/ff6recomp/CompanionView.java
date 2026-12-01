package com.ff6recomp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

/**
 * The companion panel on the second screen: the party (level, HP and MP, status) with gil and
 * steps above it, and a deck of pad buttons below (Menu, Hint, Start, L, R, Cancel, Confirm, and
 * the touch controller's switch).
 *
 * The game thread writes a JSON snapshot ten times a second (src/host/ff6_companion.c); this view
 * polls it on the UI thread and redraws when it changes. FF6's menu look: blue windows with a
 * light frame, white text, cyan labels.
 */
final class CompanionView extends View {
    interface Host {
        /** The latest snapshot (UTF-8 JSON), or null before the game core runs. */
        byte[] state();

        /** Hold or release one pad button (TouchControls' bit numbers). */
        void press(int bit, boolean down);

        boolean touchPadShown();

        void toggleTouchPad();
    }

    private static final int A = 4, B = 5, X = 6, Y = 7, L = 8, R = 9, START = 10, TOGGLE = -1;
    private static final int MIN_PRESS_MS = 70;
    private static final String[] NAMES = {"Terra", "Locke", "Cyan", "Shadow", "Edgar", "Sabin", "Celes",
            "Strago", "Relm", "Setzer", "Mog", "Gau", "Gogo", "Umaro"};
    private static final int WIN_TOP = 0xFF2A3C94, WIN_BOTTOM = 0xFF0E164A, FRAME = 0xFFCDD2EC,
            FRAME_DARK = 0xFF46508C, LABEL = 0xFF7FD3FF, TEXT = 0xFFFFFFFF, DIM = 0xFF9AA2C8,
            HP_BAR = 0xFF66E08A, HP_LOW = 0xFFFFB347, HP_CRIT = 0xFFFF6B6B, MP_BAR = 0xFF6AB8FF,
            BAR_BACK = 0xFF0A0F2E, PRESSED = 0xFF4E64C8;

    private final Host host;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Key> keys = new ArrayList<>();
    private final SparseArray<Key> pointers = new SparseArray<>();
    private String last = "";
    private JSONObject state;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refresh();
            postDelayed(this, 100);
        }
    };

    private static final class Key {
        final String label, pad;
        final int bit;
        final RectF rect = new RectF();
        boolean down;
        long downAt;

        Key(String label, String pad, int bit) {
            this.label = label;
            this.pad = pad;
            this.bit = bit;
        }
    }

    CompanionView(Context c, Host host) {
        super(c);
        this.host = host;
        setBackgroundColor(Color.BLACK);
        text.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        keys.add(new Key("Menu", "Y", Y));
        keys.add(new Key("Hint", "X", X));
        keys.add(new Key("Start", "", START));
        keys.add(new Key("Touch pad", "", TOGGLE));
        keys.add(new Key("L", "", L));
        keys.add(new Key("R", "", R));
        keys.add(new Key("Cancel", "B", B));
        keys.add(new Key("Confirm", "A", A));
    }

    void start() {
        removeCallbacks(poll);
        post(poll);
    }

    void stop() {
        removeCallbacks(poll);
        for (Key k : keys) if (k.down) release(k);
        pointers.clear();
    }

    private void refresh() {
        byte[] b = host.state();
        if (b == null) return;
        String s = new String(b, StandardCharsets.UTF_8);
        if (s.equals(last)) return;
        last = s;
        try {
            state = new JSONObject(s);
        } catch (Exception e) {
            state = null;
        }
        invalidate();
    }

    // ---- drawing ------------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), u = Math.min(w, h) / 100f, m = 2.2f * u;
        RectF header = new RectF(m, m, w - m, m + 11 * u);
        RectF deck = new RectF(m, h - m - 25 * u, w - m, h - m);
        RectF party = new RectF(m, header.bottom + m, w - m, deck.top - m);
        drawHeader(c, header, u);
        drawParty(c, party, u);
        drawDeck(c, deck, u);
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

    private void drawHeader(Canvas c, RectF r, float u) {
        window(c, r, u, false);
        float y = r.centerY() + 1.6f * u;
        if (state == null || chars().length() == 0) {
            label(c, "FINAL FANTASY VI", r.left + 3 * u, y, 4.4f * u, TEXT, Paint.Align.LEFT);
            return;
        }
        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
        float x = r.left + 3 * u;
        label(c, "Gil", x, y, 3.6f * u, LABEL, Paint.Align.LEFT);
        label(c, nf.format(state.optLong("gil")), x + 26 * u, y, 4.4f * u, TEXT, Paint.Align.RIGHT);
        x = r.left + 36 * u;
        label(c, "Steps", x, y, 3.6f * u, LABEL, Paint.Align.LEFT);
        label(c, nf.format(state.optLong("steps")), x + 30 * u, y, 4.4f * u, TEXT, Paint.Align.RIGHT);
    }

    private JSONArray chars() {
        JSONArray a = state == null ? null : state.optJSONArray("chars");
        return a == null ? new JSONArray() : a;
    }

    private void drawParty(Canvas c, RectF r, float u) {
        window(c, r, u, false);
        JSONArray all = chars();
        if (all.length() == 0) {
            label(c, "Start or load a game: the party shows here.", r.centerX(), r.centerY(), 3.6f * u, DIM, Paint.Align.CENTER);
            return;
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
                drawMember(c, new RectF(r.left + pad, top, r.right - pad, top + rowH), o, u);
                top += rowH;
            }
        }
    }

    private void drawMember(Canvas c, RectF r, JSONObject o, float u) {
        float k = Math.min(1f, r.height() / (18 * u));        // rows shrink when the party is large
        String name = o.optString("name");
        int actor = o.optInt("actor");
        if (name.isEmpty()) name = actor < NAMES.length ? NAMES[actor] : "?";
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

    private void drawDeck(Canvas c, RectF r, float u) {
        int cols = 4, rowsN = (keys.size() + cols - 1) / cols;
        float gap = 1.6f * u, kw = (r.width() - gap * (cols - 1)) / cols, kh = (r.height() - gap * (rowsN - 1)) / rowsN;
        for (int i = 0; i < keys.size(); i++) {
            Key k = keys.get(i);
            float x = r.left + (i % cols) * (kw + gap), y = r.top + (i / cols) * (kh + gap);
            k.rect.set(x, y, x + kw, y + kh);
            boolean on = k.down || (k.bit == TOGGLE && host.touchPadShown());
            window(c, k.rect, u, on);
            float ty = k.rect.centerY() + 1.4f * u;
            label(c, k.label, k.rect.centerX(), ty, 4f * u, TEXT, Paint.Align.CENTER);
            if (!k.pad.isEmpty())
                label(c, k.pad, k.rect.right - 1.6f * u, k.rect.top + 3.6f * u, 2.8f * u, LABEL, Paint.Align.RIGHT);
            if (k.bit == TOGGLE)
                label(c, host.touchPadShown() ? "on" : "off", k.rect.right - 1.6f * u, k.rect.top + 3.6f * u, 2.8f * u, LABEL, Paint.Align.RIGHT);
        }
    }

    // ---- touch --------------------------------------------------------------------------------

    private Key keyAt(float x, float y) {
        for (Key k : keys) if (k.rect.contains(x, y)) return k;
        return null;
    }

    private void press(Key k) {
        k.down = true;
        k.downAt = SystemClock.uptimeMillis();
        if (k.bit == TOGGLE) host.toggleTouchPad();
        else host.press(k.bit, true);
        invalidate();
    }

    private void release(Key k) {
        if (!k.down) return;
        long held = SystemClock.uptimeMillis() - k.downAt;
        if (held < MIN_PRESS_MS) {                  // a tap still reaches the game as a press
            postDelayed(() -> release(k), MIN_PRESS_MS - held);
            return;
        }
        k.down = false;
        if (k.bit != TOGGLE) host.press(k.bit, false);
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int i = e.getActionIndex(), id = e.getPointerId(i);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                Key k = keyAt(e.getX(i), e.getY(i));
                if (k != null && !k.down) {
                    pointers.put(id, k);
                    press(k);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                Key k = pointers.get(id);
                pointers.remove(id);
                if (k != null) release(k);
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                for (int p = 0; p < pointers.size(); p++) release(pointers.valueAt(p));
                pointers.clear();
                return true;
            default:
                return true;
        }
    }
}
