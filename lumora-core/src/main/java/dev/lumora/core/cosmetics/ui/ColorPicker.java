package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.Colors;
import dev.lumora.api.render.HudGraphics;

import java.util.function.IntConsumer;

/**
 * The colour picker of the cosmetics menu, drawn on top of everything while it is open: brightness and saturation in a
 * square, a hue bar, some ready colours, a hex field and a button back to the cosmetic's own colours. Every change is
 * passed on at once, so the preview shows it while dragging.
 */
final class ColorPicker {
    static final int W = 150;
    static final int H = 112;
    private static final int SV_W = 92;
    private static final int SV_H = 64;
    private static final int HUE_W = 12;
    static final int[] PRESETS = {0xFFFFFF, 0x9AA6B8, 0x202020, 0xFF3B3B, 0xFF8A1E, 0xFFD23B, 0x3DD65C, 0x1FC7C9, 0x3B82F6, 0x8B5CF6,
            0xFF5BC0, 0x8A5A3C};

    private final UiHost host;
    private final Ui.TextBox hex = new Ui.TextBox(7);
    private boolean open;
    private IntConsumer change;
    private Runnable clear;
    private float hue;
    private float sat;
    private float val;
    /** 0 nothing, 1 the square, 2 the hue bar. */
    private int drag;
    int x;
    int y;

    ColorPicker(UiHost host) {
        this.host = host;
    }

    boolean open() {
        return open;
    }

    /** @param rgb the colour now, 0 if none is chosen */
    void show(int rgb, IntConsumer change, Runnable clear) {
        this.change = change;
        this.clear = clear;
        open = true;
        drag = 0;
        take(rgb == 0 ? 0x3B82F6 : rgb);
        hex.text.setLength(0);
        hex.append(rgb == 0 ? "#" : hex(rgb));
    }

    void close() {
        open = false;
        drag = 0;
    }

    private void take(int rgb) {
        float[] hsb = java.awt.Color.RGBtoHSB(rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255, null);
        hue = hsb[0];
        sat = hsb[1];
        val = hsb[2];
    }

    static String hex(int rgb) {
        return String.format("#%06X", rgb & 0xFFFFFF);
    }

    private int color() {
        return java.awt.Color.HSBtoRGB(hue, sat, val) & 0xFFFFFF;
    }

    /** Draws it inside the area (moved so that it fits); {@code chosen}: the colour of the cosmetic now, 0 for none. */
    void draw(HudGraphics g, int ax, int ay, int aw, int ah, int chosen, int mx, int my) {
        x = ax + Math.max(0, (aw - W) / 2);
        y = ay + Math.max(0, (ah - H) / 2);
        g.card(x, y, W, H, 6, Ui.CARD, Ui.ACCENT);
        int sx = x + 6;
        int sy = y + 6;
        for (int cy = 0; cy < SV_H; cy += 4) {
            for (int cx = 0; cx < SV_W; cx += 4) {
                g.fill(sx + cx, sy + cy, sx + cx + 4, sy + cy + 4,
                        java.awt.Color.HSBtoRGB(hue, (cx + 2f) / SV_W, 1 - (cy + 2f) / SV_H));
            }
        }
        int kx = sx + Math.round(sat * (SV_W - 1));
        int ky = sy + Math.round((1 - val) * (SV_H - 1));
        g.outline(kx - 3, ky - 3, 7, 7, 0xFF000000);
        g.outline(kx - 2, ky - 2, 5, 5, 0xFFFFFFFF);
        int hx = hueX();
        for (int cy = 0; cy < SV_H; cy += 2) {
            g.fill(hx, sy + cy, hx + HUE_W, sy + cy + 2, java.awt.Color.HSBtoRGB(cy / (float) SV_H, 1, 1));
        }
        int hy = sy + Math.round(hue * (SV_H - 1));
        g.fill(hx - 2, hy - 1, hx + HUE_W + 2, hy + 2, 0xFF000000);
        g.fill(hx - 1, hy, hx + HUE_W + 1, hy + 1, 0xFFFFFFFF);
        // the colour now
        int px = hx + HUE_W + 6;
        g.roundedRect(px, sy, x + W - 6 - px, SV_H, 3, Ui.BORDER);
        if (chosen != 0) {
            g.fill(px + 1, sy + 1, x + W - 7, sy + SV_H - 1, chosen | 0xFF000000);
        }
        int py = presetY();
        for (int i = 0; i < PRESETS.length; i++) {
            int bx = presetX(i);
            boolean hot = Ui.hover(mx, my, bx, py, 10, 10);
            g.fill(bx, py, bx + 10, py + 10, hot || chosen != 0 && (chosen & 0xFFFFFF) == PRESETS[i] ? 0xFFFFFFFF : Ui.BORDER);
            g.fill(bx + 1, py + 1, bx + 9, py + 9, PRESETS[i] | 0xFF000000);
        }
        int fy = fieldY();
        hex.draw(g, x + 6, fy, 60, 14, "#RRGGBB", true);
        boolean hot = Ui.hover(mx, my, x + 70, fy, W - 76, 14);
        g.card(x + 70, fy, W - 76, 14, 4, hot ? Ui.ROW_HOVER : Ui.ROW, chosen == 0 ? Ui.ACCENT : Ui.BORDER);
        g.centeredText(Ui.fit(g, host.tr("lumora.cosmetics.option.original"), W - 82), x + 70 + (W - 76) / 2, fy + 3, Ui.TEXT, false);
    }

    private int hueX() {
        return x + 6 + SV_W + 6;
    }

    private int presetX(int i) {
        return x + 6 + i * (W - 12 + 1) / PRESETS.length;
    }

    private int presetY() {
        return y + 6 + SV_H + 6;
    }

    private int fieldY() {
        return presetY() + 10 + 6;
    }

    /** A click while it is open; one beside it only closes it. */
    void press(double mx, double my) {
        if (mx < x || mx >= x + W || my < y || my >= y + H) {
            close();
            return;
        }
        int sy = y + 6;
        if (my >= sy - 2 && my < sy + SV_H + 2) {
            drag = mx < x + 6 + SV_W + 3 ? 1 : mx < hueX() + HUE_W + 3 ? 2 : 0;
            drag(mx, my);
            return;
        }
        for (int i = 0; i < PRESETS.length; i++) {
            if (mx >= presetX(i) && mx < presetX(i) + 10 && my >= presetY() && my < presetY() + 10) {
                set(PRESETS[i]);
                return;
            }
        }
        if (mx >= x + 70 && my >= fieldY() && my < fieldY() + 14 && mx < x + W - 6) {
            hex.text.setLength(0);
            hex.append("#");
            clear.run();
        }
    }

    private void set(int rgb) {
        take(rgb);
        hex.text.setLength(0);
        hex.append(hex(rgb));
        change.accept(rgb);
    }

    boolean drag(double mx, double my) {
        if (drag == 0) {
            return false;
        }
        double v = Math.max(0, Math.min(1, (my - y - 6) / (SV_H - 1)));
        if (drag == 1) {
            sat = (float) Math.max(0, Math.min(1, (mx - x - 6) / (SV_W - 1)));
            val = (float) (1 - v);
        } else {
            hue = (float) Math.min(0.999, v);
        }
        hex.text.setLength(0);
        hex.append(hex(color()));
        change.accept(color());
        return true;
    }

    boolean release() {
        boolean was = drag != 0;
        drag = 0;
        return was;
    }

    void key(int key, boolean ctrl) {
        if (key == Keys.ENTER) {
            close();
        } else if (ctrl && key == Keys.V) {
            String c = host.clipboard();
            Integer rgb = c == null ? null : Colors.parseHex(c.trim());
            if (rgb != null) {
                set(rgb & 0xFFFFFF);
            }
        } else if (hex.key(key, ctrl, "")) {
            typed();
        }
    }

    void type(char ch) {
        if (ch == '#' && hex.text.isEmpty() || Character.digit(ch, 16) >= 0 && ch < 128) {
            if (hex.text.isEmpty() && ch != '#') {
                hex.append("#");
            }
            hex.append(String.valueOf(Character.toUpperCase(ch)));
            typed();
        }
    }

    /** A complete hex value counts at once. */
    private void typed() {
        Integer rgb = hex.text.length() == 7 ? Colors.parseHex(hex.get()) : null;
        if (rgb != null) {
            take(rgb);
            change.accept(rgb & 0xFFFFFF);
        }
    }
}
