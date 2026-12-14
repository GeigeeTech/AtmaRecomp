package com.ff6recomp;

/** Split geometry in window pixels. The launcher and the game use the same fit test. */
final class AdaptiveSplit {
    private AdaptiveSplit() {}

    private static final int PANEL_WIDTH = 260, COLUMN_WIDTH = 144;
    private static final int PANEL_HEIGHT = 200, COLUMN_HEIGHT = 222;
    private static final int STACKED_PANEL = 160, STACKED_PAD = 200;

    private static int columnSpace(int width, float density) {
        int room = (width - Math.round(PANEL_WIDTH * density)) / 2;
        return room >= Math.round(COLUMN_WIDTH * density) ? room : 0;
    }

    /** A zero result leaves the game in the full window. Never reduce an aspect-fitted
     *  picture to make room for a panel. Fill keeps its half-screen split on tall phones. */
    static int gameHeight(int width, int height, float density, int pictureHeight,
                          boolean fill, boolean companion, boolean touch) {
        if ((!companion && !touch) || pictureHeight <= 0) return 0;
        int minimum = PANEL_HEIGHT;
        if (touch && companion) {
            minimum = columnSpace(width, density) > 0 ? COLUMN_HEIGHT : STACKED_PANEL + STACKED_PAD;
        }
        int reserve = Math.max(Math.round(minimum * density), height / 4);
        int available = height - reserve;
        if (pictureHeight > available) return 0;
        return fill ? Math.min(height / 2, available) : pictureHeight;
    }

    /** Match the width of the two columns to the actual size of the thumb controls.
     *  Short windows limit their size even at the largest user setting. */
    static int inset(int width, int height, float density, float size) {
        if (height < Math.round(COLUMN_HEIGHT * density)) return 0;
        int room = columnSpace(width, density);
        float scale = controlScale(height, density, size);
        int desired = Math.round(Math.max(COLUMN_WIDTH, 24 + 170 * scale) * density);
        return Math.min(room, desired);
    }

    static float controlScale(int height, float density, float size) {
        return Math.min(size, (height / density - 12) / 268);
    }

    static int padHeight(int free, float density, int preferred) {
        return Math.min(preferred, Math.max(0, free - Math.round(STACKED_PANEL * density)));
    }
}
