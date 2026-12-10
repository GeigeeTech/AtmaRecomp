package com.ff6recomp;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.Locale;

/**
 * Play's work as the launcher shows it (PlayJob): the three stages (Mods, Build, Start), what is
 * happening now, a bar with its percent, the time so far and an estimate of what is left, and
 * the one action that fits: Stop while it runs, Retry and View log after a failure, Start game
 * when it is ready.
 */
final class PlayProgressView extends LinearLayout {
    interface Actions {
        void stop();
        void retry();
        void log();
        void start();
        void dismiss();
    }

    private final TextView title, label, percent, detail, timing, note;
    private final ProgressBar bar;
    private final Stages stages;
    private final Button stop, retry, log, start, back;
    private PlayJob.State state = new PlayJob.State();
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            timing.setText(timingText());
            if (state.running() && isAttachedToWindow()) postDelayed(this, 1000);
        }
    };

    PlayProgressView(Context c, Actions actions) {
        super(c);
        setOrientation(VERTICAL);
        float d = Ff6Menu.density(c);
        title = Ff6Menu.title(c, "", 22);
        addView(title);
        stages = new Stages(c);
        LayoutParams sp = new LayoutParams(-1, Math.round(58 * d));
        sp.topMargin = Math.round(8 * d);
        addView(stages, sp);

        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.BOTTOM);
        label = Ff6Menu.text(c, "", 18, Ff6Menu.TEXT, true);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(label, new LayoutParams(0, -2, 1));
        percent = Ff6Menu.text(c, "", 24, Ff6Menu.GOLD, true);
        percent.setTypeface(Ff6Menu.SERIF);
        row.addView(percent);
        LayoutParams rp = new LayoutParams(-1, -2);
        rp.topMargin = Math.round(14 * d);
        addView(row, rp);

        detail = Ff6Menu.text(c, "", 14, Ff6Menu.LABEL, false);
        detail.setMaxLines(4);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        addView(detail);

        bar = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgressDrawable(track(d));
        bar.setIndeterminateTintList(ColorStateList.valueOf(Ff6Menu.GOLD));
        LayoutParams bp = new LayoutParams(-1, Math.round(10 * d));
        bp.topMargin = Math.round(10 * d);
        addView(bar, bp);

        timing = Ff6Menu.text(c, "", 14, Ff6Menu.LABEL, false);
        timing.setPadding(0, Math.round(6 * d), 0, 0);
        addView(timing);
        note = Ff6Menu.text(c, "", 14, Ff6Menu.TEXT, false);
        note.setPadding(0, Math.round(10 * d), 0, 0);
        note.setLineSpacing(0, 1.1f);
        addView(note);

        addView(new View(c), new LayoutParams(-1, 0, 1));
        LinearLayout buttons = new LinearLayout(c);
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        back = button(c, buttons, Lang.t("Back"), v -> actions.dismiss());
        log = button(c, buttons, Lang.t("View log"), v -> actions.log());
        retry = button(c, buttons, Lang.t("Retry"), v -> actions.retry());
        stop = button(c, buttons, Lang.t("Stop"), v -> actions.stop());
        start = button(c, buttons, Lang.t("Start game"), v -> actions.start());
        Ff6Menu.accent(start);
        Ff6Menu.accent(retry);
        addView(buttons, new LayoutParams(-1, -2));
    }

    private static Button button(Context c, LinearLayout row, String text, OnClickListener action) {
        Button b = Ff6Menu.button(c, text, action);
        LayoutParams lp = new LayoutParams(-2, -2);
        lp.leftMargin = Math.round(10 * Ff6Menu.density(c));
        row.addView(b, lp);
        return b;
    }

    private static Drawable track(float d) {
        GradientDrawable back = new GradientDrawable();
        back.setColor(0xB0050A24);
        back.setStroke(Math.max(1, Math.round(d)), 0x40D8BC74);
        back.setCornerRadius(5 * d);
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {0xFFB8892E, Ff6Menu.GOLD, 0xFFFFF1C4});
        fill.setCornerRadius(5 * d);
        LayerDrawable layers = new LayerDrawable(new Drawable[] {back, new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL)});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        return layers;
    }

    void show(PlayJob.State s) {
        state = s;
        boolean running = s.running(), failed = s.status == PlayJob.Status.FAILED, ready = s.status == PlayJob.Status.READY;
        title.setText(failed ? s.error : Lang.t(ready ? "Ready to play" : s.stage == PlayJob.BUILD && s.firstBuild
                ? "Building the game" : "Preparing the game"));
        title.setTextColor(failed ? Ff6Menu.ERROR : Ff6Menu.GOLD);
        stages.show(s);
        label.setText(s.canceling ? Lang.t("Stopping…") : failed ? Lang.t("What happened") : s.label);
        detail.setText(failed ? s.reason : s.canceling ? Lang.t("Ending the build. Steps that finished are kept.") : s.detail);
        detail.setTextColor(failed ? Ff6Menu.TEXT : Ff6Menu.LABEL);
        boolean known = s.percent >= 0;
        percent.setText(running && known ? s.percent + "%" : ready ? "✓" : "");
        bar.setVisibility(failed ? GONE : VISIBLE);
        bar.setIndeterminate(running && !known);
        if (!running || known) bar.setProgress(ready ? 100 : Math.max(0, s.percent), true);
        Boolean fast = PlayJob.get().fastBuild();
        note.setText(running && s.stage == PlayJob.BUILD && Boolean.TRUE.equals(fast) ? Lang.t("Fast build adjusts to this device's "
                + "CPU and memory and keeps the screen on.")
                : running && s.stage == PlayJob.BUILD && Boolean.FALSE.equals(fast) ? Lang.t("Screen off build: the screen goes "
                + "dark and turns off. When the game is ready, it waits for you: press Start game.")
                : running && s.firstBuild && s.stage == PlayJob.BUILD ? Lang.t("The first build translates and compiles the "
                + "game on this device, once. Later starts take seconds.")
                : failed && s.buildFailed ? Lang.t("Steps that finished are kept: Retry does not repeat them.")
                : "");
        note.setVisibility(note.getText().length() == 0 ? GONE : VISIBLE);
        stop.setVisibility(running ? VISIBLE : GONE);
        stop.setEnabled(!s.canceling);
        retry.setVisibility(failed ? VISIBLE : GONE);
        log.setVisibility(failed && s.buildFailed ? VISIBLE : GONE);
        start.setVisibility(ready ? VISIBLE : GONE);
        back.setVisibility(failed || ready ? VISIBLE : GONE);
        removeCallbacks(tick);
        tick.run();
    }

    /** The button a controller should land on. */
    Button primary() {
        return state.running() ? stop : state.status == PlayJob.Status.FAILED ? retry : start;
    }

    private String timingText() {
        PlayJob.State s = state;
        if (s.started == 0 || s.status == PlayJob.Status.FAILED || s.status == PlayJob.Status.IDLE) return "";
        long end = s.running() ? SystemClock.elapsedRealtime() : s.finished;
        String spent = elapsed(end - s.started);
        if (!s.running()) return Lang.f("Done in %s", spent);
        long left = s.left();
        return Lang.f("Elapsed %s", spent) + (left >= 0 ? "   ·   " + timeLeft(left) : "");
    }

    static String elapsed(long ms) {
        long sec = Math.max(0, ms / 1000);
        return sec >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
                : String.format(Locale.US, "%d:%02d", sec / 60, sec % 60);
    }

    static String timeLeft(long ms) {
        long sec = ms / 1000;
        if (sec < 45) return Lang.t("less than a minute left");
        long min = Math.max(1, Math.round(sec / 60.0));
        return min == 1 ? Lang.t("about 1 minute left") : Lang.f("about %d minutes left", min);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        removeCallbacks(tick);
        tick.run();
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    /** Mods → Build → Start: finished ones filled, the current one glowing, the rest outlined. */
    private static final class Stages extends View {
        private static final String[] NAMES = {Lang.mark("Mods"), Lang.mark("Build"), Lang.mark("Start")};
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private PlayJob.State s = new PlayJob.State();

        Stages(Context c) {
            super(c);
        }

        void show(PlayJob.State s) {
            this.s = s;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), d = getResources().getDisplayMetrics().density, r = 9 * d, cy = r + 4 * d;
            boolean ready = s.status == PlayJob.Status.READY, failed = s.status == PlayJob.Status.FAILED;
            float pulse = 0.5f + 0.5f * (float) Math.sin(SystemClock.uptimeMillis() / 260.0);
            float[] x = new float[3];
            for (int i = 0; i < 3; i++) x[i] = r + 30 * d + i * (w - 2 * (r + 30 * d)) / 2;
            for (int i = 0; i < 2; i++) {
                boolean done = ready || i < s.stage;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2 * d);
                p.setColor(done ? Ff6Menu.GOLD : 0x50D8BC74);
                c.drawLine(x[i] + r + 4 * d, cy, x[i + 1] - r - 4 * d, cy, p);
            }
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(13 * d);
            p.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < 3; i++) {
                boolean done = ready || i < s.stage, now = !ready && i == s.stage;
                int color = now && failed ? Ff6Menu.ERROR : done || now ? Ff6Menu.GOLD : 0x80D8BC74;
                if (now && s.running()) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor((int) (0x50 * pulse) << 24 | 0xF2CF6E);
                    c.drawCircle(x[i], cy, r + 5 * d, p);
                }
                p.setStyle(done ? Paint.Style.FILL : Paint.Style.STROKE);
                p.setStrokeWidth(2 * d);
                p.setColor(color);
                c.drawCircle(x[i], cy, r, p);
                if (done) {                                  // a check mark
                    p.setStyle(Paint.Style.STROKE);
                    p.setColor(0xFF141A3C);
                    p.setStrokeWidth(2.2f * d);
                    c.drawLine(x[i] - 4 * d, cy, x[i] - 1 * d, cy + 3.5f * d, p);
                    c.drawLine(x[i] - 1 * d, cy + 3.5f * d, x[i] + 4.5f * d, cy - 3.5f * d, p);
                } else if (now) {
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(x[i], cy, r * 0.45f, p);
                }
                p.setStyle(Paint.Style.FILL);
                p.setColor(done || now ? Ff6Menu.TEXT : Ff6Menu.DISABLED);
                c.drawText(Lang.t(NAMES[i]), x[i], cy + r + 18 * d, p);
            }
            if (s.running()) postInvalidateDelayed(50);
        }
    }
}
