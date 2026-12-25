package dev.lumora.core.chat.autotext;

import dev.lumora.api.chat.ChatPanel;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;

import java.util.ArrayList;
import java.util.List;

/**
 * The list of AutoTexts at the chat input: a click on one edits it, or sends it while "Send" is on; its key and a bin
 * at the right, "Add" for a new one. Scrolls by whole rows like the emoji picker.
 */
final class AutoTextPanel implements ChatPanel {
    /** What the list needs from the module. */
    interface Host {
        String tr(String key, Object... args);

        /** The keys as text, e.g. "Left Control + G". */
        String keys(AutoText text);

        String server();

        /** Opens the window for a new one (null) or an existing one. */
        void edit(AutoText text);

        void clickSound();
    }

    static final int W = 210;
    static final int HEADER = 20;
    static final int FOOTER = 12;
    static final int ROW = 26;
    static final int PAD = 4;
    private static final int BUTTON_H = 14;
    private static final int BIN = 12;
    private static final long CONFIRM_MS = 3000;

    private record Region(int x, int y, int w, int h, Runnable action) {
        boolean contains(int mx, int my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private final AutoTexts texts;
    private final Host host;
    private final List<Region> regions = new ArrayList<>();
    private boolean sending;
    private int row;
    private int maxRow;
    private int h = height();
    private int w = W;
    /** The AutoText whose bin was clicked once. */
    private String delete;
    private long deleteUntil;

    AutoTextPanel(AutoTexts texts, Host host) {
        this.texts = texts;
        this.host = host;
    }

    @Override
    public int width() {
        return W;
    }

    @Override
    public int height() {
        return HEADER + 6 * ROW + FOOTER + 2;
    }

    @Override
    public void resized(int width, int height) {
        w = width;
        h = height;
    }

    @Override
    public void render(HudGraphics g, int mx, int my) {
        regions.clear();
        g.text(host.tr("title"), PAD + 1, 7, AutoTextEditor.TEXT, false);
        int right = button(g, w - PAD, "+ " + host.tr("add"), !texts.full(), true, mx, my, () -> host.edit(null));
        button(g, right - 3, host.tr("send"), !texts.all().isEmpty(), sending, mx, my, () -> sending = !sending);
        g.fill(PAD, HEADER - 1, w - PAD, HEADER, 0x30FFFFFF);

        List<AutoText> list = texts.all();
        int rows = Math.max(1, (h - HEADER - FOOTER - 2) / ROW);
        maxRow = Math.max(0, list.size() - rows);
        row = Math.max(0, Math.min(maxRow, row));
        for (int i = row; i < Math.min(list.size(), row + rows); i++) {
            entry(g, list.get(i), HEADER + 2 + (i - row) * ROW, mx, my);
        }
        if (list.isEmpty()) {
            int y = HEADER + 8;
            for (String line : AutoTextEditor.wrap(g, host.tr("empty"), w - 2 * PAD - 2)) {
                g.text(line, PAD + 1, y, AutoTextEditor.MUTED, false);
                y += 11;
            }
        }
        if (maxRow > 0) {
            int track = rows * ROW - 2;
            int bar = Math.max(10, track * rows / list.size());
            int y = HEADER + 2 + (track - bar) * row / maxRow;
            g.fill(w - 3, HEADER + 2, w - 1, HEADER + 2 + track, 0x30FFFFFF);
            g.fill(w - 3, y, w - 1, y + bar, LumoraTheme.alpha(LumoraTheme.accent(), 0xE0));
        }
        if (!list.isEmpty()) {
            AutoTextEditor.small(g, host.tr(sending ? "hint.send" : "hint.edit"), PAD + 1, h - FOOTER + 3, w - 2 * PAD, AutoTextEditor.MUTED);
        }
    }

    private void entry(HudGraphics g, AutoText a, int y, int mx, int my) {
        int x = PAD;
        int rw = w - 2 * PAD - (maxRow > 0 ? 2 : 0);
        int rh = ROW - 2;
        boolean here = a.worksOn(host.server());
        boolean over = mx >= x && mx < x + rw && my >= y && my < y + rh;
        g.card(x, y, rw, rh, 4, over ? AutoTextEditor.ROW_HOVER : AutoTextEditor.ROW,
                over ? LumoraTheme.alpha(LumoraTheme.accent(), 0xA0) : AutoTextEditor.BORDER);
        regions.add(new Region(x, y, rw, rh, () -> {
            if (!sending) {
                host.edit(a);
            } else if (here) {
                texts.run(a, null);
            }
        }));

        boolean asked = a.id().equals(delete) && System.currentTimeMillis() < deleteUntil;
        int bx = x + rw - BIN - 4;
        int by = y + (rh - BIN) / 2;
        boolean overBin = mx >= bx && mx < bx + BIN && my >= by && my < by + BIN;
        if (asked || overBin) {
            g.roundedRect(bx, by, BIN, BIN, 2, asked ? AutoTextEditor.DANGER : 0x40FFFFFF);
        }
        bin(g, bx + 3, by + 2, asked || overBin ? AutoTextEditor.TEXT : AutoTextEditor.DIM);
        regions.add(new Region(bx, by, BIN, BIN, () -> {
            if (asked) {
                delete = null;
                texts.remove(a.id());
            } else {
                delete = a.id();
                deleteUntil = System.currentTimeMillis() + CONFIRM_MS;
            }
        }));

        int kr = bx - 4;
        String keys = asked ? host.tr("delete.confirm") : a.menu() ? host.tr("menu.badge") : host.keys(a);
        String shown = AutoTextEditor.fit(g, keys, rw * 11 / 20);
        int kw = Math.max(13, g.textWidth(shown) + 8);
        g.card(kr - kw, y + (rh - 13) / 2, kw, 13, 3, AutoTextEditor.FIELD, asked ? AutoTextEditor.DANGER : AutoTextEditor.BORDER);
        g.text(shown, kr - kw + (kw - g.textWidth(shown)) / 2 + 1, y + (rh - 13) / 2 + 3, here ? AutoTextEditor.TEXT : AutoTextEditor.DIM, false);

        int room = kr - kw - x - 10;
        g.text(AutoTextEditor.fit(g, a.title(), room), x + 6, y + 4, here ? AutoTextEditor.TEXT : AutoTextEditor.DIM, false);
        AutoTextEditor.small(g, here ? a.message() : host.tr("only_on", a.server()), x + 6, y + 15, room, here ? AutoTextEditor.MUTED : AutoTextEditor.DIM);
    }

    private static void bin(HudGraphics g, int x, int y, int color) {
        g.fill(x + 2, y, x + 4, y + 1, color);
        g.fill(x, y + 1, x + 6, y + 2, color);
        g.fill(x + 1, y + 3, x + 2, y + 8, color);
        g.fill(x + 4, y + 3, x + 5, y + 8, color);
        g.fill(x + 1, y + 7, x + 5, y + 8, color);
    }

    /** A button ending at {@code right}; returns its left edge. */
    private int button(HudGraphics g, int right, String label, boolean enabled, boolean filled, int mx, int my, Runnable action) {
        int bw = g.textWidth(label) + 10;
        int x = right - bw;
        boolean over = enabled && mx >= x && mx < right && my >= 3 && my < 3 + BUTTON_H;
        if (enabled && filled) {
            g.roundedRect(x, 3, bw, BUTTON_H, 3, over ? LumoraTheme.accentHover() : LumoraTheme.accent());
        } else {
            g.card(x, 3, bw, BUTTON_H, 3, over ? AutoTextEditor.ROW_HOVER : AutoTextEditor.ROW, AutoTextEditor.BORDER);
        }
        g.text(label, x + 5, 6, enabled ? AutoTextEditor.TEXT : AutoTextEditor.DIM, false);
        if (enabled) {
            regions.add(new Region(x, 3, bw, BUTTON_H, action));
        }
        return x;
    }

    @Override
    public boolean mouseClicked(int mx, int my, int button) {
        if (button != 0) {
            return false;
        }
        for (int i = regions.size() - 1; i >= 0; i--) {
            if (regions.get(i).contains(mx, my)) {
                host.clickSound();
                regions.get(i).action().run();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(int mx, int my, double amount) {
        row = Math.max(0, Math.min(maxRow, row - (int) Math.signum(amount)));
        return true;
    }
}
