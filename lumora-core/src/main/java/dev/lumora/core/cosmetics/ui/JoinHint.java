package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.render.HudGraphics;

/** "[B] Join High Five · Anna" below the crosshair while somebody close by performs an emote one can join. */
public final class JoinHint {
    private static final int H = 18;

    private JoinHint() {
    }

    /**
     * @param key  the key as the player knows it
     * @param text what it does
     * @param who  the player to join
     */
    public static void draw(HudGraphics g, String key, String text, String who, int width, int height) {
        int kw = Math.max(12, g.textWidth(key) + 6);
        int room = width - 20 - kw - 14;
        String line = Ui.fit(g, text, room);
        String with = " · " + who;
        if (g.textWidth(line) + g.textWidth(with) > room) {
            with = "";
        }
        int w = kw + g.textWidth(line) + g.textWidth(with) + 14;
        int x = (width - w) / 2;
        int y = height * 3 / 5; // below the attack indicator, above the action bar
        int ty = y + (H - g.lineHeight()) / 2 + 1;
        g.card(x, y, w, H, 5, 0xD0141922, Ui.BORDER);
        g.roundedRect(x + 3, y + 3, kw, H - 6, 3, Ui.ACCENT);
        g.centeredText(key, x + 3 + kw / 2, ty, Ui.TEXT, false);
        g.text(line, x + kw + 8, ty, Ui.TEXT, false);
        g.text(with, x + kw + 8 + g.textWidth(line), ty, Ui.MUTED, false);
    }
}
