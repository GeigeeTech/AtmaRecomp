package com.ff6recomp;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The in-game settings: a sheet in the launcher's look that slides in from the right over the
 * paused game. A swipe in from either side of the screen opens it (Android's back gesture), and so
 * do the Back button and the controller's free button (L3 as the game ships); the same, B, Start,
 * Resume or a tap beside the sheet close it. GameActivity pauses the game while it is open.
 *
 * It holds the settings that can change while playing. Each applies at once and is kept for the
 * next start (Host.set). Resolution and aspect ratio stay in the launcher.
 * Touch: a row's arrows step its value, a tap on the row takes the next one. Controller
 * (GameActivity routes it here): up and down move, left and right step, A takes the next value
 * or presses a button.
 */
final class GameMenu extends FrameLayout {
    interface Host {
        int value(String key);

        void set(String key, int value);

        void controllerButtons();
        void cheats();
        boolean cheatsEnabled();

        String controllerLayout();

        void resume();

        void leave(boolean withoutSaving);

        /** Under "Leave the game?": what happens to the progress. */
        String leaveNote();
    }

    /** A setting the sheet shows: its key (GameSettings'), its name, its values and their names
     *  (English, looked up when shown: Lang). */
    static final class Item {
        final String key, title;
        final int[] values;
        final String[] labels;

        Item(String key, String title, int[] values, String[] labels) {
            this.key = key;
            this.title = title;
            this.values = values;
            this.labels = labels;
        }

        static Item of(GameSettings.Choice c, String title) {
            return new Item(c.key, title, c.values, c.labels);
        }

        static Item toggle(String key, String title) {
            return new Item(key, title, new int[] {0, 1}, new String[] {Lang.mark("Off"), Lang.mark("On")});
        }

        int index(int value) {
            for (int i = 0; i < values.length; i++) if (values[i] == value) return i;
            return 0;
        }
    }

    private static final int DIM_ARROW = 0x38F2CF6E, SCRIM = 0xA0000000;

    /** Keep one focusable row when a narrow window needs the value below its label. */
    private final class Fields extends LinearLayout {
        final Ff6Menu.Row row;
        final LinearLayout buttons;

        Fields(Ff6Menu.Row row) {
            super(row.getContext());
            this.row = row;
            setGravity(Gravity.CENTER_VERTICAL);
            row.removeView(row.label);
            LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(0, -2, 1);
            fill.leftMargin = dp(6);
            row.addView(this, fill);
            addView(row.label, new LinearLayout.LayoutParams(0, -2, 1));
            buttons = new LinearLayout(getContext());
            buttons.setGravity(Gravity.CENTER_VERTICAL);
            addView(buttons, new LinearLayout.LayoutParams(-2, -2));
        }

        void arrange(boolean stacked) {
            int orientation = stacked ? VERTICAL : HORIZONTAL;
            if (getOrientation() == orientation) return;
            setOrientation(orientation);
            row.getChildAt(0).getLayoutParams().width = dp(stacked ? 20 : 40);
            LinearLayout.LayoutParams label = (LinearLayout.LayoutParams) row.label.getLayoutParams();
            label.width = stacked ? -1 : 0;
            label.weight = stacked ? 0 : 1;
            buttons.getLayoutParams().width = stacked ? -1 : -2;
        }
    }

    private final class Line {
        final Item item;
        final Ff6Menu.Row row;
        final Fields fields;
        final TextView value, less, more;

        Line(Item item) {
            this.item = item;
            row = new Ff6Menu.Row(getContext(), Lang.t(item.title), 16, Ff6Menu.TEXT);
            row.label.setSingleLine(true);
            row.label.setEllipsize(TextUtils.TruncateAt.END);
            less = arrow("‹");
            more = arrow("›");
            value = Ff6Menu.text(getContext(), "", 15, Ff6Menu.LABEL, true);
            value.setGravity(Gravity.CENTER);
            if (item.key.equals(GameSettings.LAYOUT.key)) value.setMaxLines(2);
            else value.setSingleLine(true);
            value.setEllipsize(TextUtils.TruncateAt.END);
            fields = new Fields(row);
            fields.buttons.addView(less, new LinearLayout.LayoutParams(dp(36), dp(40)));
            fields.buttons.addView(value, new LinearLayout.LayoutParams(dp(150), -2));
            fields.buttons.addView(more, new LinearLayout.LayoutParams(dp(36), dp(40)));
            row.setPadding(0, dp(3), dp(2), dp(3));
            row.setMinimumHeight(dp(46));
            less.setOnClickListener(v -> step(-1, false));
            more.setOnClickListener(v -> step(1, false));
            row.setOnClickListener(v -> step(1, true));
        }

        private TextView arrow(String glyph) {
            TextView t = Ff6Menu.text(getContext(), glyph, 22, Ff6Menu.GOLD, true);
            t.setGravity(Gravity.CENTER);
            t.setFocusable(false);
            return t;
        }

        void refresh() {
            int i = item.index(host.value(item.key)), last = item.values.length - 1;
            row.label.setText(Lang.t(item.title));
            value.setText(Lang.t(item.labels[i]));
            less.setEnabled(i > 0);
            more.setEnabled(i < last);
            less.setTextColor(i > 0 ? Ff6Menu.GOLD : DIM_ARROW);
            more.setTextColor(i < last ? Ff6Menu.GOLD : DIM_ARROW);
        }

        /** The value before or after; wrap: after the last comes the first (a tap, or A). */
        void step(int by, boolean wrap) {
            if (!row.isEnabled()) return;
            int n = item.values.length, i = item.index(host.value(item.key));
            int next = wrap ? ((i + by) % n + n) % n : Math.max(0, Math.min(n - 1, i + by));
            if (next == i) return;
            host.set(item.key, item.values[next]);
            refresh();
            if (item.key.equals(GameSettings.ROTATION.key)) requestLayout();
        }
    }

    private final Host host;
    private final float density;
    private final ScrollView scroll;
    private final List<Line> lines = new ArrayList<>();
    private final View scrim;
    private final LinearLayout sheet, buttons, confirm;
    private final TextView confirmNote, controllerValue, title, paused, help, more, question;
    private final Ff6Menu.Row controller;
    private final Ff6Menu.Row cheats;
    private final TextView cheatsValue;
    private final Fields controllerFields;
    private TextView keys;                          /* the controller's keys, with a controller */
    private final Button resume, leave, stay, confirmLeave;
    private boolean open, leaveWithoutSaving;
    private boolean compact;

    GameMenu(Context context, Host host, List<Item> items, boolean gamepad) {
        super(context);
        this.host = host;
        density = context.getResources().getDisplayMetrics().density;
        setClickable(true);                         // the game under it gets no touches
        setVisibility(GONE);

        scrim = new View(context);
        scrim.setBackgroundColor(SCRIM);
        scrim.setOnClickListener(v -> host.resume());
        addView(scrim, new LayoutParams(-1, -1));

        sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(Ff6Menu.window(context, false, true));
        sheet.setPadding(dp(18), dp(14), dp(18), dp(14));
        sheet.setClickable(true);
        LayoutParams sp = new LayoutParams(-1, -1, Gravity.END);
        sp.setMargins(dp(12), dp(12), dp(12), dp(12));
        addView(sheet, sp);

        // the title, and that the game waits
        LinearLayout head = new LinearLayout(context);
        head.setGravity(Gravity.CENTER_VERTICAL);
        title = Ff6Menu.title(context, "", 22);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        paused = Ff6Menu.text(context, "", 11, Ff6Menu.GOLD, true);
        paused.setLetterSpacing(0.16f);
        paused.setShadowLayer(0, 0, 0, 0);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(0x30F2CF6E);
        pill.setStroke(Math.max(1, dp(1)), 0xA0F2CF6E);
        pill.setCornerRadius(dp(10));
        paused.setBackground(pill);
        paused.setPadding(dp(10), dp(2), dp(10), dp(2));
        head.addView(paused);
        sheet.addView(head);
        View line = new View(context);
        line.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] {0xC0D8BC74, 0x00D8BC74}));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(4);
        sheet.addView(line, lp);
        help = Ff6Menu.text(context, "", 13, Ff6Menu.LABEL, false);
        help.setPadding(0, 0, 0, dp(4));
        sheet.addView(help);

        // the settings
        scroll = new ScrollView(context);
        // A pending smooth scroll can finish at the old row coordinates after a resize.
        scroll.setSmoothScrollingEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(24));
        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        sheet.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        for (Item item : items) {
            Line l = new Line(item);
            lines.add(l);
            list.addView(l.row, new LinearLayout.LayoutParams(-1, -2));
        }
        cheats = new Ff6Menu.Row(context, "", 16, Ff6Menu.TEXT);
        cheatsValue = Ff6Menu.text(context, "", 15, Ff6Menu.LABEL, true);
        cheats.addView(cheatsValue);
        cheats.setOnClickListener(v -> host.cheats());
        list.addView(cheats, new LinearLayout.LayoutParams(-1, -2));
        controller = new Ff6Menu.Row(context, "", 16, Ff6Menu.TEXT);
        controllerValue = Ff6Menu.text(context, "", 15, Ff6Menu.LABEL, true);
        controllerValue.setSingleLine(true);
        controllerValue.setEllipsize(TextUtils.TruncateAt.END);
        controllerValue.setGravity(Gravity.END);
        controllerFields = new Fields(controller);
        controllerFields.buttons.addView(controllerValue, new LinearLayout.LayoutParams(dp(156), -2));
        controller.setOnClickListener(v -> host.controllerButtons());
        list.addView(controller, new LinearLayout.LayoutParams(-1, -2));

        more = Ff6Menu.text(context, "", 12, Ff6Menu.DISABLED, false);
        more.setPadding(dp(8), dp(10), dp(8), dp(4));
        list.addView(more);

        // Resume and Leave game, or the question before leaving
        if (gamepad) {
            keys = Ff6Menu.text(context, "", 12, Ff6Menu.LABEL, false);
            keys.setGravity(Gravity.CENTER);
            keys.setPadding(0, dp(6), 0, 0);
            sheet.addView(keys, new LinearLayout.LayoutParams(-1, -2));
        }
        buttons = new LinearLayout(context);
        resume = Ff6Menu.accent(Ff6Menu.button(context, "", v -> host.resume()));
        leave = Ff6Menu.button(context, "", v -> askLeave());
        buttons.addView(resume, new LinearLayout.LayoutParams(0, -2, 1));
        buttons.addView(leave, beside());
        sheet.addView(buttons, below());

        confirm = new LinearLayout(context);
        confirm.setOrientation(LinearLayout.VERTICAL);
        confirm.setVisibility(GONE);
        question = Ff6Menu.text(context, "", 16, Ff6Menu.TEXT, true);
        confirm.addView(question);
        confirmNote = Ff6Menu.text(context, "", 13, Ff6Menu.LABEL, false);
        confirmNote.setPadding(0, dp(2), 0, dp(6));
        confirm.addView(confirmNote);
        LinearLayout answers = new LinearLayout(context);
        // the safe answer is the bright one, and has the cursor
        confirmLeave = Ff6Menu.button(context, "", v -> host.leave(leaveWithoutSaving));
        stay = Ff6Menu.accent(Ff6Menu.button(context, "", v -> showButtons(true)));
        answers.addView(stay, new LinearLayout.LayoutParams(0, -2, 1));
        answers.addView(confirmLeave, beside());
        confirm.addView(answers);
        sheet.addView(confirm, below());
        words();
    }

    /** Every word on the sheet in the current language: at the start, and when Language changes
     *  while it is open (the rows keep the cursor). */
    void words() {
        title.setText(Lang.t("Settings"));
        paused.setText(Lang.t("PAUSED"));
        help.setText(Lang.t("Changes apply now, and next time you play."));
        controller.label.setText(Lang.t("Controller buttons"));
        cheats.label.setText(Lang.t("Cheats"));
        refreshCheats();
        more.setText(Lang.t("Resolution and aspect ratio are in the launcher's Settings."));
        if (keys != null) keys.setText(Lang.t("◀ ▶  change      A  next      B  resume"));
        resume.setText(Lang.t("Resume"));
        leave.setText(Lang.t("Leave game"));
        question.setText(Lang.t("Leave the game?"));
        stay.setText(Lang.t("Stay"));
        confirmLeave.setText(Lang.t(leaveWithoutSaving ? "Leave anyway" : "Leave"));
        for (Line l : lines) l.refresh();
        refreshControllerLayout();
    }

    private LinearLayout.LayoutParams beside() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        p.leftMargin = dp(10);
        return p;
    }

    private LinearLayout.LayoutParams below() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(8);
        return p;
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        String hint = GameSettings.rotationHint(host.value(GameSettings.ROTATION.key), width, MeasureSpec.getSize(heightMeasureSpec));
        String message = hint.isEmpty() ? Lang.t("Changes apply now, and next time you play.") : hint;
        if (!message.contentEquals(help.getText())) help.setText(message);
        LayoutParams params = (LayoutParams) sheet.getLayoutParams();
        int available = Math.max(0, width - params.leftMargin - params.rightMargin);
        boolean tall = width <= MeasureSpec.getSize(heightMeasureSpec);
        int target = tall ? available : Math.max(dp(420), Math.round(width * 0.62f));
        params.width = Math.min(dp(540), Math.min(available, target));
        boolean narrow = tall || params.width < dp(430);
        boolean stacked = params.width < dp(360);
        int inset = dp(stacked ? 7 : 18);
        sheet.setPadding(inset, dp(14), inset, dp(14));
        int padding = dp(stacked ? 4 : 20);
        resume.setPadding(padding, dp(8), padding, dp(8));
        leave.setPadding(padding, dp(8), padding, dp(8));
        controllerFields.arrange(stacked);
        controllerValue.getLayoutParams().width = stacked ? -1 : dp(156);
        int valueWidth = narrow ? Math.min(dp(150), Math.round(params.width * 0.25f)) : dp(150);
        for (Line line : lines) {
            line.fields.arrange(stacked);
            LinearLayout.LayoutParams value = (LinearLayout.LayoutParams) line.value.getLayoutParams();
            value.width = stacked ? 0 : valueWidth;
            value.weight = stacked ? 1 : 0;
            if (compact != narrow) {
                line.row.label.setSingleLine(!narrow);
                line.row.label.setMaxLines(narrow ? 2 : 1);
                boolean wrap = narrow || line.item.key.equals(GameSettings.LAYOUT.key);
                line.value.setSingleLine(!wrap);
                line.value.setMaxLines(wrap ? 2 : 1);
            }
        }
        compact = narrow;
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        // The same setting can move far down the list once labels stack above values.
        if (!open) return;
        scroll.post(() -> {
            View row = scroll.findFocus();
            if (!open || !(row instanceof Ff6Menu.Row)) return;
            int gap = dp(24);
            if (row.getTop() < scroll.getScrollY() + gap
                    || row.getBottom() > scroll.getScrollY() + scroll.getHeight() - gap) {
                scroll.scrollTo(0, row.getTop() - (scroll.getHeight() - row.getHeight()) / 2);
            }
        });
    }

    boolean isOpen() {
        return open;
    }

    /** Slides in, values as they are now; with a controller the first setting has the cursor. */
    void show(boolean controller) {
        refreshCheats();
        open = true;
        showButtons(false);
        for (Line l : lines) l.refresh();
        refreshControllerLayout();
        setVisibility(VISIBLE);
        scrim.setAlpha(0);
        scrim.animate().alpha(1).setDuration(180).start();
        sheet.setTranslationX(sheet.getWidth() > 0 ? sheet.getWidth() + dp(12) : dp(560));
        sheet.animate().translationX(0).setDuration(240).setInterpolator(new DecelerateInterpolator(2f)).start();
        if (controller) focusFirst();
    }

    void refreshCheats() {
        cheatsValue.setText(Lang.t(host.cheatsEnabled() ? "On" : "Off") + "   ›");
    }

    void refreshControllerLayout() {
        controllerValue.setText(host.controllerLayout() + "   ›");
    }

    /** Slides out; then gone. */
    void hide(boolean animate) {
        if (!open) return;
        open = false;
        sheet.animate().cancel();
        scrim.animate().cancel();
        if (!animate) {
            setVisibility(GONE);
            return;
        }
        scrim.animate().alpha(0).setDuration(160).start();
        sheet.animate().translationX(sheet.getWidth() + dp(12)).setDuration(180)
                .withEndAction(() -> {
                    if (!open) setVisibility(GONE);
                }).start();
    }

    private void askLeave() {
        showLeaveConfirmation(host.leaveNote(), false);
    }

    void showLeaveFailure(String message) {
        showLeaveConfirmation(message, true);
    }

    private void showLeaveConfirmation(String message, boolean withoutSaving) {
        leaveWithoutSaving = withoutSaving;
        confirmNote.setText(message);
        confirmLeave.setText(Lang.t(withoutSaving ? "Leave anyway" : "Leave"));
        buttons.setVisibility(GONE);
        if (keys != null) keys.setVisibility(GONE);
        confirm.setVisibility(VISIBLE);
        if (!isInTouchMode()) stay.requestFocus();
    }

    private void showButtons(boolean focus) {
        boolean asking = confirm.getVisibility() == VISIBLE;
        confirm.setVisibility(GONE);
        if (keys != null) keys.setVisibility(VISIBLE);
        buttons.setVisibility(VISIBLE);
        if (focus && asking && !isInTouchMode()) resume.requestFocus();
    }

    /** B while asking whether to leave: back to the buttons (true), else nothing to do here. */
    boolean back() {
        if (confirm.getVisibility() != VISIBLE) return false;
        showButtons(true);
        return true;
    }

    private void focusFirst() {
        for (Line l : lines) {
            if (l.row.isEnabled() && l.row.requestFocusFromTouch()) return;
        }
        resume.requestFocusFromTouch();
    }

    private Line lineFor(View v) {
        for (Line l : lines) if (l.row == v) return l;
        return null;
    }

    /** The controller's D-pad or stick: View.FOCUS_UP, FOCUS_DOWN, FOCUS_LEFT or FOCUS_RIGHT. */
    void move(int direction) {
        View focus = findFocus();
        if (focus == null) {
            focusFirst();
            return;
        }
        Line line = lineFor(focus);
        if (line != null && (direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT)) {
            line.step(direction == View.FOCUS_RIGHT ? 1 : -1, false);
            return;
        }
        View next = focus.focusSearch(direction);
        if (next != null && isInside(next)) next.requestFocus();
    }

    /** The controller's A: the next value of the focused setting, or the focused button. */
    void press() {
        View focus = findFocus();
        if (focus == null) {
            focusFirst();
            return;
        }
        Line line = lineFor(focus);
        if (line != null) line.step(1, true);
        else if (focus.isEnabled()) focus.performClick();
    }

    private boolean isInside(View v) {
        for (android.view.ViewParent p = v.getParent(); p != null; p = p.getParent()) {
            if (p == sheet) return true;
        }
        return false;
    }
}
