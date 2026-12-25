package dev.lumora.core.chat.autotext;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;

import java.util.function.IntSupplier;

/** A one-line text field: cursor by click, arrows, Home and End, Backspace, Delete, Ctrl+Backspace, Ctrl+V. */
final class LineEdit {
    static final int H = 16;
    private final IntSupplier max;
    private final StringBuilder text = new StringBuilder();
    private int cursor;
    /** First character on screen. */
    private int from;
    /** Screen x of the characters from {@link #from} on, as last drawn. */
    private int[] xs = {0};

    LineEdit(IntSupplier max) {
        this.max = max;
    }

    String get() {
        return text.toString();
    }

    void set(String s) {
        text.setLength(0);
        cursor = 0;
        insert(s);
    }

    void insert(String s) {
        for (char c : (s == null ? "" : s).toCharArray()) {
            // the limit depends on the text: room for a long command only after its slash
            if (c >= 32 && c != 127 && c != '§' && text.length() < max.getAsInt()) {
                text.insert(cursor++, c);
            }
        }
    }

    boolean key(int key, boolean ctrl, String clipboard) {
        switch (key) {
            case Keys.BACKSPACE -> {
                int start = ctrl ? wordStart() : Math.max(0, cursor - 1);
                text.delete(start, cursor);
                cursor = start;
            }
            case Keys.DELETE -> {
                if (cursor < text.length()) {
                    text.deleteCharAt(cursor);
                }
            }
            case Keys.LEFT -> cursor = ctrl ? wordStart() : Math.max(0, cursor - 1);
            case Keys.RIGHT -> cursor = Math.min(text.length(), cursor + 1);
            case Keys.HOME -> cursor = 0;
            case Keys.END -> cursor = text.length();
            case Keys.V -> {
                if (!ctrl) {
                    return false;
                }
                insert(clipboard == null ? "" : clipboard.replaceAll("[\\r\\n\\t]+", " "));
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private int wordStart() {
        int i = cursor;
        while (i > 0 && text.charAt(i - 1) == ' ') {
            i--;
        }
        while (i > 0 && text.charAt(i - 1) != ' ') {
            i--;
        }
        return i;
    }

    void click(double x) {
        int best = 0;
        for (int i = 1; i < xs.length; i++) {
            if (Math.abs(xs[i] - x) < Math.abs(xs[best] - x)) {
                best = i;
            }
        }
        cursor = Math.min(text.length(), from + best);
    }

    void render(HudGraphics g, int x, int y, int w, String hint, boolean focused) {
        g.card(x, y, w, H, 3, AutoTextEditor.FIELD, focused ? LumoraTheme.accent() : AutoTextEditor.BORDER);
        int room = w - 12;
        if (text.isEmpty() && !focused) {
            g.text(AutoTextEditor.fit(g, hint, room), x + 5, y + 4, AutoTextEditor.DIM, false);
        }
        from = Math.min(from, cursor);
        while (g.textWidth(text.substring(from, cursor)) > room) {
            from++;
        }
        int to = from;
        while (to < text.length() && g.textWidth(text.substring(from, to + 1)) <= room) {
            to++;
        }
        xs = new int[to - from + 1];
        for (int i = 0; i < xs.length; i++) {
            xs[i] = x + 5 + g.textWidth(text.substring(from, from + i));
        }
        if (to > from) {
            g.text(text.substring(from, to), x + 5, y + 4, AutoTextEditor.TEXT, false);
        }
        if (focused && (System.currentTimeMillis() / 500) % 2 == 0) {
            int cx = xs[Math.min(cursor - from, xs.length - 1)];
            g.fill(cx, y + 3, cx + 1, y + 13, AutoTextEditor.TEXT);
        }
    }
}
