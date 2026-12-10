package com.ff6recomp;

import android.content.Context;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/** Shows new local unlocks in the game process while the launcher submits them to Steam. */
final class SteamAchievementPopup implements AutoCloseable {
    private static final long DISPLAY_MS = 4200;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Context context;
    private final RelativeLayout parent;
    private final File folder;
    private final FileObserver observer;
    private final Runnable hideCard = this::hide;
    private final ArrayDeque<String> waiting = new ArrayDeque<>();
    private final Set<String> shown = new HashSet<>();
    private boolean visible, closed;
    private LinearLayout card;
    private String current;

    SteamAchievementPopup(Context context, RelativeLayout parent, File folder) {
        this.context = context;
        this.parent = parent;
        this.folder = folder;
        observer = new FileObserver(new File(folder, "pending"), FileObserver.CREATE | FileObserver.MOVED_TO) {
            @Override public void onEvent(int event, String name) {
                if (!SteamAchievements.validName(name)) return;
                ui.post(() -> {
                    if (closed || !shown.add(name)) return;
                    waiting.addLast(name);
                    showNext();
                });
            }
        };
        observer.startWatching();
    }

    void visible(boolean show) {
        visible = show;
        if (show) showNext();
        else if (card != null) {
            waiting.addFirst(current);
            removeCard();
        }
    }

    private void showNext() {
        if (closed || !visible || card != null || waiting.isEmpty()) return;
        current = waiting.removeFirst();
        String title = SteamAchievements.title(folder, current);
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ff6Menu.window(context, false, true));
        panel.setPadding(dp(16), dp(11), dp(16), dp(12));
        TextView label = Ff6Menu.text(context, title.isEmpty() ? Lang.t("Steam achievement unlocked") : Lang.t("Achievement unlocked"),
                13, Ff6Menu.GOLD, true);
        panel.addView(label);
        if (!title.isEmpty()) {
            TextView name = Ff6Menu.text(context, title, 18, Ff6Menu.TEXT, true);
            name.setMaxWidth(dp(240));
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setPadding(0, dp(3), 0, 0);
            panel.addView(name);
        }
        RelativeLayout.LayoutParams position = new RelativeLayout.LayoutParams(-2, -2);
        position.addRule(RelativeLayout.ALIGN_PARENT_END);
        position.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        position.setMarginEnd(dp(18));
        position.bottomMargin = dp(18);
        panel.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        panel.setAlpha(0);
        panel.setTranslationX(dp(24));
        card = panel;
        parent.addView(panel, position);
        panel.animate().alpha(1).translationX(0).setDuration(220).start();
        ui.postDelayed(hideCard, DISPLAY_MS);
    }

    private void hide() {
        card.animate().alpha(0).translationX(dp(24)).setDuration(180).withEndAction(() -> {
            removeCard();
            showNext();
        }).start();
    }

    private void removeCard() {
        ui.removeCallbacks(hideCard);
        LinearLayout panel = card;
        card = null;
        current = null;
        if (panel == null) return;
        panel.animate().withEndAction(null).cancel();
        parent.removeView(panel);
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    @Override public void close() {
        closed = true;
        observer.stopWatching();
        removeCard();
        ui.removeCallbacksAndMessages(null);
        waiting.clear();
    }
}
