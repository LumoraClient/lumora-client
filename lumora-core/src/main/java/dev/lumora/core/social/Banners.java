package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;

/** The patterns behind the head of a profile, made of a few rectangles; the launcher draws the same ones. */
final class Banners {
    private static final int LIGHT = 0x30FFFFFF;
    private static final int DARK = 0x38000000;
    /** Heights of a wave, in eighths of the banner. */
    private static final int[] WAVE = {2, 3, 4, 5, 5, 4, 3, 2};

    private Banners() {
    }

    static void draw(HudGraphics g, String banner, int color, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, 0xD0000000 | color);
        switch (banner) {
            case "gradient" -> {
                for (int i = 1; i < 12; i++) {
                    g.fill(x + w * i / 12, y, x + w * (i + 1) / 12, y + h, i * 9 << 24);
                }
            }
            case "waves" -> {
                for (int i = 0; i * 5 < w; i++) {
                    int x2 = Math.min(x + w, x + i * 5 + 5);
                    g.fill(x + i * 5, y + h - WAVE[i % 8] * h / 8, x2, y + h, DARK);
                    g.fill(x + i * 5, y, x2, y + WAVE[(i + 3) % 8] * h / 14, LIGHT);
                }
            }
            case "blocks" -> {
                int size = Math.max(4, h / 3);
                for (int i = 0; i * size < w; i++) {
                    for (int j = 0; j * size < h; j++) {
                        int kind = (i * 7 + j * 5 + i * j) % 4;
                        if (kind < 2) {
                            g.fill(x + i * size, y + j * size, Math.min(x + w, x + i * size + size), Math.min(y + h, y + j * size + size),
                                    kind == 0 ? LIGHT : DARK);
                        }
                    }
                }
            }
            case "stars" -> {
                int seed = 7;
                for (int i = 0; i < 18; i++) {
                    seed = seed * 1103515245 + 12345;
                    int sx = x + Math.floorMod(seed >> 8, Math.max(1, w - 1));
                    int sy = y + Math.floorMod(seed >> 3, Math.max(1, h - 1));
                    g.fill(sx, sy, sx + 1, sy + 1, i % 3 == 0 ? 0xE0FFFFFF : 0x90FFFFFF);
                }
            }
            case "stripes" -> {
                int step = Math.max(3, h / 5);
                for (int i = -h; i < w; i += 16) {
                    for (int j = 0; j < h; j += step) {
                        int from = Math.max(x, x + i + j);
                        int to = Math.min(x + w, x + i + j + 8);
                        if (from < to) {
                            g.fill(from, y + j, to, Math.min(y + h, y + j + step), LIGHT);
                        }
                    }
                }
            }
            default -> {
            }
        }
    }
}
