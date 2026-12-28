package dev.lumora.core.social;

import dev.lumora.api.input.Keys;

/** Minimal single-line text field. The cursor never stands inside a character of two UTF-16 units (emoji). */
final class TextInput {
    final StringBuilder text = new StringBuilder();
    int cursor;
    /** Longest text in characters (code points), like the limits of {@link dev.lumora.social.Rules}. */
    int max;
    /** Enter was pressed. */
    Runnable enter = () -> { };
    /** The field lost the keyboard (also when the view closes). */
    Runnable leave = () -> { };

    TextInput(int max) {
        this.max = max;
    }

    void insert(String s) {
        int room = max - text.codePointCount(0, text.length());
        for (int i = 0; i < s.length() && room > 0; ) {
            int c = s.codePointAt(i);
            i += Character.charCount(c);
            if (insertable(c)) {
                text.insert(cursor, Character.toChars(c));
                cursor += Character.charCount(c);
                room--;
            }
        }
    }

    /** No control characters, no formatting codes, no half of a surrogate pair. */
    private static boolean insertable(int c) {
        return c >= 32 && c != 127 && c != '§' && (c < Character.MIN_SURROGATE || c > Character.MAX_SURROGATE);
    }

    void left() {
        if (cursor > 0) {
            cursor -= Character.charCount(text.codePointBefore(cursor));
        }
    }

    void right() {
        if (cursor < text.length()) {
            cursor += Character.charCount(text.codePointAt(cursor));
        }
    }

    void backspace(boolean word) {
        int from = cursor;
        if (word) {
            while (from > 0 && text.charAt(from - 1) == ' ') {
                from--;
            }
            while (from > 0 && text.charAt(from - 1) != ' ') {
                from--;
            }
        } else if (from > 0) {
            from -= Character.charCount(text.codePointBefore(from));
        }
        text.delete(from, cursor);
        cursor = from;
    }

    void delete() {
        if (cursor < text.length()) {
            text.delete(cursor, cursor + Character.charCount(text.codePointAt(cursor)));
        }
    }

    void clear() {
        text.setLength(0);
        cursor = 0;
    }

    void set(String s) {
        clear();
        insert(s);
    }

    String value() {
        return text.toString();
    }

    /** Editing keys; false for a key the field has no use for. */
    boolean key(int key, boolean ctrl) {
        switch (key) {
            case Keys.BACKSPACE -> backspace(ctrl);
            case Keys.DELETE -> delete();
            case Keys.LEFT -> left();
            case Keys.RIGHT -> right();
            case Keys.HOME -> cursor = 0;
            case Keys.END -> cursor = text.length();
            default -> {
                return false;
            }
        }
        return true;
    }
}
