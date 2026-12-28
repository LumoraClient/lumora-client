package dev.lumora.core.ui;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.chat.windows.ChatIcons;
import dev.lumora.core.theme.LumoraTheme;

import java.util.ArrayList;
import java.util.List;

/**
 * A small menu at the mouse (message and tab menus of the chat, friends in Lumora Social): entries, headers, separators,
 * a dot or a color in front and an optional pencil at the right end of an entry. What does not fit on the screen can be
 * reached with the mouse wheel.
 */
public final class PopupMenu {
    static final int ITEM_H = 12;
    static final int HEADER_H = 11;
    static final int SEP_H = 5;
    static final int EDIT_W = 12;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int MUTED = 0xFF8D9BB8;
    public static final int BG = 0xF0121A20;

    public enum Kind { ITEM, HEADER, SEPARATOR }

    /**
     * @param edit   action of the pencil at the right end, null without one
     * @param marked a dot in front (the active tab, the chosen entry)
     * @param color  RGB of a small square before the label, 0 without one
     */
    public record Item(Kind kind, String label, Runnable action, Runnable edit, boolean marked, int badge, int color) {
        public Item(Kind kind, String label, Runnable action, Runnable edit, boolean marked, int badge) {
            this(kind, label, action, edit, marked, badge, 0);
        }

        /** One of several to choose from. */
        public static Item choice(String label, boolean chosen, int color, Runnable action) {
            return new Item(Kind.ITEM, label, action, null, chosen, 0, color);
        }

        public static Item of(String label, Runnable action) {
            return new Item(Kind.ITEM, label, action, null, false, 0);
        }

        public static Item header(String label) {
            return new Item(Kind.HEADER, label, null, null, false, 0);
        }

        public static Item separator() {
            return new Item(Kind.SEPARATOR, "", null, null, false, 0);
        }

        int height() {
            return kind == Kind.ITEM ? ITEM_H : kind == Kind.HEADER ? HEADER_H : SEP_H;
        }
    }

    public final List<Item> items = new ArrayList<>();
    public int x;
    public int y;
    public int w;
    public int h;
    private boolean laidOut;
    /** Height of all entries; more than {@link #h} if they do not fit on the screen. */
    private int content;
    private int scroll;
    private boolean marks;

    public PopupMenu(int x, int y) {
        this.x = x;
        this.y = y;
    }

    public PopupMenu add(Item item) {
        items.add(item);
        laidOut = false;
        return this;
    }

    public boolean isEmpty() {
        return items.isEmpty();
    }

    private void layout(HudGraphics g, int screenW, int screenH) {
        if (laidOut) {
            return;
        }
        int width = 40;
        int height = 4;
        marks = items.stream().anyMatch(Item::marked);
        for (Item i : items) {
            int iw = g.textWidth(i.label()) + 12 + (marks ? 8 : 0) + (i.color() != 0 ? 10 : 0) + (i.edit() != null ? EDIT_W + 2 : 0)
                    + (i.badge() > 0 ? g.textWidth(String.valueOf(i.badge())) + 8 : 0);
            width = Math.max(width, iw);
            height += i.height();
        }
        w = width;
        content = height;
        h = Math.min(height, Math.max(HEADER_H + 2 * ITEM_H, screenH - 4));
        scroll = Math.max(0, Math.min(content - h, scroll));
        x = Math.max(2, Math.min(x, screenW - w - 2));
        if (y + h > screenH - 16) {
            y = Math.max(2, y - h);
        }
        laidOut = true;
    }

    /** Index of the entry at the mouse, -1 if none (headers and separators never count). */
    public int itemAt(double mx, double my) {
        if (!contains(mx, my)) {
            return -1;
        }
        int iy = y + 2 - scroll;
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (my >= iy && my < iy + it.height()) {
                return it.kind() == Kind.ITEM ? i : -1;
            }
            iy += it.height();
        }
        return -1;
    }

    public boolean onEdit(int index, double mx) {
        return index >= 0 && items.get(index).edit() != null && mx >= x + w - EDIT_W - 3;
    }

    public boolean contains(double mx, double my) {
        return laidOut && mx >= x && mx < x + w && my >= y && my < y + h;
    }

    /** The mouse wheel; false if the mouse is not on the menu. */
    public boolean scrolled(double mx, double my, double delta) {
        if (!contains(mx, my)) {
            return false;
        }
        scroll = (int) Math.max(0, Math.min(content - h, scroll - delta * 2 * ITEM_H));
        return true;
    }

    public void render(HudGraphics g, int screenW, int screenH, int mx, int my) {
        layout(g, screenW, screenH);
        int accent = LumoraTheme.accent();
        g.card(x, y, w, h, 4, BG, LumoraTheme.alpha(accent, 0x90));
        int hover = itemAt(mx, my);
        int iy = y + 2 - scroll;
        boolean cut = content > h;
        if (cut) {
            g.enableScissor(x, y + 1, x + w, y + h - 1);
        }
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (cut && (iy + it.height() < y || iy > y + h)) {
                iy += it.height();
                continue;
            }
            switch (it.kind()) {
                case HEADER -> g.text(it.label(), x + 6, iy + 2, MUTED, false);
                case SEPARATOR -> g.fill(x + 4, iy + 2, x + w - 4, iy + 3, 0x40FFFFFF);
                case ITEM -> {
                    boolean onEdit = i == hover && onEdit(i, mx);
                    if (i == hover && !onEdit) {
                        g.roundedRect(x + 2, iy, w - 4, ITEM_H, 3, LumoraTheme.alpha(accent, 0x70));
                    }
                    int tx = x + 6;
                    if (marks) {
                        if (it.marked()) {
                            g.roundedRect(tx, iy + 4, 4, 4, 2, accent);
                        }
                        tx += 8;
                    }
                    if (it.color() != 0) {
                        g.roundedRect(tx, iy + 2, 7, 7, 2, 0xFF000000 | it.color());
                        tx += 10;
                    }
                    g.text(it.label(), tx, iy + (ITEM_H - g.lineHeight()) / 2 + 1, TEXT, false);
                    int right = x + w - 4;
                    if (it.edit() != null) {
                        int ex = x + w - EDIT_W - 3;
                        if (onEdit) {
                            g.roundedRect(ex, iy, EDIT_W, ITEM_H, 3, LumoraTheme.alpha(accent, 0x70));
                        }
                        ChatIcons.pencil(g, ex + 3, iy + 3, TEXT);
                        right = ex - 2;
                    }
                    if (it.badge() > 0) {
                        String b = String.valueOf(it.badge());
                        int bw = g.textWidth(b) + 6;
                        g.roundedRect(right - bw, iy + 1, bw, ITEM_H - 2, 4, accent);
                        g.text(b, right - bw + 3, iy + 3, TEXT, false);
                    }
                }
            }
            iy += it.height();
        }
        if (cut) {
            g.disableScissor();
            int bar = Math.max(8, h * h / content);
            int by = y + (h - bar) * scroll / (content - h);
            g.fill(x + w - 2, by, x + w - 1, by + bar, 0x80FFFFFF);
        }
    }
}
