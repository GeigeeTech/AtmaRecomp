package com.ff6recomp;

import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Preset choices and a representative original-versus-preset comparison. */
final class PresetPicker {
    static final String OWN = "Create your own", KEEP = "Keep current choices";
    private static final String SPRITES = "spriteset";
    private static final String TERRA_OVERRIDE = "sprsinterra";

    private final MainActivity activity;
    private final Executor io;
    private final AtmaPreviews previews;
    private final AtmaPresets presets;
    private final Consumer<String> highlight;
    private final LinearLayout root;
    private final ImageView original, changed;
    private final TextView changedTitle, pictureStatus;
    private int revision;

    PresetPicker(MainActivity activity, Executor io, LinearLayout parent, String current,
                 boolean showKeep, Consumer<String> highlight, Runnable importPictures) {
        this.activity = activity;
        this.io = io;
        this.highlight = highlight;
        previews = new AtmaPreviews(activity);
        presets = AtmaPresets.get(activity);

        root = new LinearLayout(activity);
        root.setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10));
        android.graphics.drawable.GradientDrawable card = new android.graphics.drawable.GradientDrawable();
        card.setColor(0x6608103A);
        card.setStroke(Math.max(1, activity.dp(1)), 0x40D8BC74);
        card.setCornerRadius(activity.dp(10));
        root.setBackground(card);
        parent.addView(root, new LinearLayout.LayoutParams(-1, -2));
        RadioGroup choices = new RadioGroup(activity);
        choices.setPadding(0, 0, activity.dp(12), 0);
        root.addView(choices, new LinearLayout.LayoutParams(0, -2, 0.36f));

        LinearLayout preview = column();
        root.addView(preview, new LinearLayout.LayoutParams(0, -2, 0.64f));
        TextView title = activity.text("Terra sprite preview", 17, MainActivity.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        preview.addView(title);
        LinearLayout comparison = new LinearLayout(activity);
        preview.addView(comparison);
        LinearLayout before = comparisonColumn(comparison);
        before.addView(activity.text("Original (Steam)", 13, MainActivity.DIM));
        original = image(before);
        LinearLayout after = comparisonColumn(comparison);
        changedTitle = activity.text("", 13, MainActivity.DIM);
        after.addView(changedTitle);
        changed = image(after);
        pictureStatus = activity.text("", 13, MainActivity.DIM);
        preview.addView(pictureStatus);
        if (!previews.ready()) {
            original.setVisibility(View.GONE);
            changed.setVisibility(View.GONE);
            Button importButton = activity.button("Import preview images");
            importButton.setOnClickListener(v -> importPictures.run());
            preview.addView(importButton);
        }

        for (String name : presets.presets.keySet()) addChoice(choices, name, current);
        addChoice(choices, OWN, current);
        if (showKeep) addChoice(choices, KEEP, current);
        refresh(current);
    }

    private void addChoice(RadioGroup choices, String name, String current) {
        RadioButton choice = new RadioButton(activity);
        choice.setId(View.generateViewId());
        choice.setText(name);
        choice.setTextColor(MainActivity.TEXT);
        choice.setButtonTintList(android.content.res.ColorStateList.valueOf(Ff6Menu.GOLD));
        choice.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
        choice.setMinHeight(activity.dp(47));
        choices.addView(choice, new RadioGroup.LayoutParams(-1, -2));
        if (name.equals(current)) choices.check(choice.getId());
        choice.setOnClickListener(v -> {
            highlight.accept(name);
            refresh(name);
        });
    }

    private void refresh(String name) {
        changedTitle.setText(name);
        int request = ++revision;
        if (!previews.ready()) {
            pictureStatus.setText("Import the Atma Weapon 2026.2.2 release ZIP or installer to see pictures.");
            return;
        }
        original.setImageDrawable(null);
        changed.setImageDrawable(null);
        if (KEEP.equals(name)) {
            pictureStatus.setText("Your current choices can be previewed individually in Customize mods.");
            return;
        }
        Map<String, String> options = presets.presets.getOrDefault(name, Collections.emptyMap());
        String before = first(previews.pictures(SPRITES, "NO"));
        String selected = first(previews.pictures(TERRA_OVERRIDE, options.getOrDefault(TERRA_OVERRIDE, "NO")));
        String after = options.containsKey(TERRA_OVERRIDE) && selected != null ? selected
                : first(previews.pictures(SPRITES, options.getOrDefault(SPRITES, "NO")));
        pictureStatus.setText("Loading preview…");
        io.execute(() -> {
            Bitmap vanilla = decode(before);
            Bitmap modded = before != null && before.equals(after) ? vanilla : decode(after);
            activity.runOnUiThread(() -> {
                if (request != revision || !root.isAttachedToWindow() || activity.isDestroyed()) return;
                showImage(original, vanilla);
                showImage(changed, modded);
                pictureStatus.setText(vanilla == null || modded == null ? "A preview image is unavailable." : "");
            });
        });
    }

    private static String first(List<String> pictures) {
        return pictures.isEmpty() ? null : pictures.get(0);
    }

    private Bitmap decode(String picture) {
        if (picture == null) return null;
        try {
            return previews.bitmap(picture);
        } catch (IOException e) {
            return null;
        }
    }

    private void showImage(ImageView view, Bitmap bitmap) {
        if (bitmap == null) return;
        BitmapDrawable drawable = new BitmapDrawable(activity.getResources(), bitmap);
        drawable.setFilterBitmap(bitmap.getWidth() > 240);
        view.setImageDrawable(drawable);
        view.setOnClickListener(v -> Ff6Menu.fullscreen(activity, bitmap,
                view.getContentDescription() == null ? "Preview" : view.getContentDescription().toString()));
    }

    private LinearLayout comparisonColumn(LinearLayout parent) {
        LinearLayout column = column();
        column.setPadding(0, 0, activity.dp(8), 0);
        parent.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
        return column;
    }

    private LinearLayout column() {
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        return col;
    }

    private ImageView image(LinearLayout col) {
        ImageView image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setBackgroundColor(0xFF0C1028);
        col.addView(image, new LinearLayout.LayoutParams(-1, activity.dp(230)));
        return image;
    }
}
