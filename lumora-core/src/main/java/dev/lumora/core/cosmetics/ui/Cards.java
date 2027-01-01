package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.render.HudGraphics;

/** What the cards of the cosmetics and of the emotes have in common: their size, the name at the bottom and the headings. */
final class Cards {
    /** A card is at least this wide and a little less high. */
    private static final int MIN_W = 84;
    static final int GAP = 6;
    /** Height of the line with the name and the switch or button. */
    static final int NAME_H = 16;
    /** Height of a heading between the cards. */
    static final int HEAD_H = 16;

    private Cards() {
    }

    /** How many stand beside each other in a list of this width. */
    static int columns(int w) {
        return Math.max(1, (w + GAP) / (MIN_W + GAP));
    }

    static int width(int w) {
        int cols = columns(w);
        return (w - (cols - 1) * GAP) / cols;
    }

    static int height(int cardW) {
        return Math.min(cardW * 9 / 10, 110);
    }

    static void heading(HudGraphics g, String text, int x, int y, int w) {
        String s = Ui.fit(g, text, w - 4);
        g.text(s, x + 2, y + 3, Ui.TEXT, false);
        int line = x + g.textWidth(s) + 8;
        g.fill(line, y + 7, Math.max(line, x + w), y + 8, Ui.BORDER);
    }

    /** The name at the bottom left; {@code false} if it had to be cut. */
    static boolean name(HudGraphics g, String name, int x, int y, int w, int h, boolean hot) {
        String shown = Ui.fit(g, name, w - Ui.SWITCH_W - 13);
        g.text(shown, x + 5, y + h - 12, hot ? Ui.TEXT : Ui.MUTED, false);
        return shown.equals(name);
    }

    /** A whole name beside the mouse. */
    static void tooltip(HudGraphics g, String name, int mx, int my, int width) {
        int w = Math.min(width, g.textWidth(name) + 10);
        int x = Math.max(0, Math.min(mx + 8, width - w));
        int y = Math.max(0, my - 18);
        g.card(x, y, w, 16, 4, Ui.FIELD, Ui.BORDER);
        g.text(name, x + 5, y + 4, Ui.TEXT, false);
    }
}
