package com.ff6recomp;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.Locale;

/**
 * The one bar for getting mods ready (ModInstall), in a row:
 * "Process 2 of 3: Extracting mods", the bar with the percentage at its end, and "Mod 4 / 9"
 * while mods are downloaded or extracted. The line below names the current file.
 */
final class InstallProgressView extends LinearLayout {
    private final TextView process, percent, mods, detail;
    private final ProgressBar bar;

    InstallProgressView(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setPadding(0, dp(6), 0, dp(6));
        setVisibility(GONE);

        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        process = label(c, 15, Ff6Menu.TEXT);
        process.setTypeface(Typeface.DEFAULT_BOLD);
        process.setSingleLine(true);
        row.addView(process);

        bar = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgressDrawable(track());
        bar.setIndeterminateTintList(ColorStateList.valueOf(Ff6Menu.GOLD));
        bar.setMinHeight(dp(10));
        bar.setMaxHeight(dp(10));
        LayoutParams barSize = new LayoutParams(0, dp(10), 1);
        barSize.setMargins(dp(14), 0, dp(10), 0);
        row.addView(bar, barSize);

        percent = label(c, 15, Ff6Menu.GOLD);
        percent.setTypeface(Typeface.DEFAULT_BOLD);
        percent.setMinEms(3);
        percent.setGravity(Gravity.END);
        row.addView(percent);

        mods = label(c, 15, Ff6Menu.TEXT);
        mods.setMinEms(6);
        mods.setGravity(Gravity.END);
        row.addView(mods);
        addView(row);

        detail = label(c, 12, Ff6Menu.LABEL);
        detail.setMaxLines(2);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        addView(detail);
    }

    /** Show where an install is: the process, the overall percentage and, per mod, mod n of the total. */
    void show(ModInstall.Update u) {
        setVisibility(VISIBLE);
        bar.setIndeterminate(false);
        bar.setProgress(u.percent(), true);
        process.setText(Lang.f("Process %1$d of %2$d: %3$s", u.process(), u.processes(), Lang.t(u.phase())));
        percent.setText(u.percent() + "%");
        percent.setVisibility(VISIBLE);
        // Kept in the row when hidden, so the bar does not change width.
        mods.setVisibility(u.mods() > 0 ? VISIBLE : INVISIBLE);
        if (u.mods() > 0) mods.setText(Lang.f("Mod %1$d / %2$d", Math.max(1, u.mod()), u.mods()));
        detail.setText(u.detail());
    }

    /** One step with a percentage and a line under it, such as an app update's download. */
    void show(String label, int pct, String line) {
        setVisibility(VISIBLE);
        bar.setIndeterminate(false);
        bar.setProgress(pct, true);
        process.setText(label);
        percent.setText(pct + "%");
        percent.setVisibility(VISIBLE);
        mods.setVisibility(GONE);
        detail.setText(line);
    }

    /** Work that has no percentage, such as checking the selected files or an import. */
    void busy(String label) {
        setVisibility(VISIBLE);
        process.setText(label);
        bar.setIndeterminate(true);
        percent.setVisibility(GONE);
        mods.setVisibility(GONE);
        detail.setText("");
    }

    void detail(String message) {
        detail.setText(message);
    }

    void hide() {
        setVisibility(GONE);
    }

    private Drawable track() {
        GradientDrawable back = new GradientDrawable();
        back.setColor(0xB0050A24);
        back.setStroke(Math.max(1, dp(1)), 0x40D8BC74);
        back.setCornerRadius(dp(5));
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {0xFFB8892E, Ff6Menu.GOLD, 0xFFFFF1C4});
        fill.setCornerRadius(dp(5));
        LayerDrawable layers = new LayerDrawable(new Drawable[] {back, new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL)});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        return layers;
    }

    private TextView label(Context c, int sp, int color) {
        return Ff6Menu.text(c, "", sp, color, false);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
