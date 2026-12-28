package dev.lumora.core.social;

import dev.lumora.api.input.Keys;

/** Minimal text field. The cursor never stands inside a character of two UTF-16 units (emoji). */
final class TextInput {
    private final StringBuilder text = new StringBuilder();
    int cursor;
    /** Whether line breaks are kept; shown as {@link #BREAK}, because the field itself has one line. */
    final boolean lines;
    /** Something was typed, pasted or deleted since {@link #set} or {@link #clear}. */
    boolean edited;
    // finished texts for drawing, null after a change
    private String value;
    private String shown;
    private String before;
    private int beforeAt;
    /** Longest text in characters (code points), like the limits of {@link dev.lumora.social.Rules}. */
    int max;
    /** Enter was pressed. */
    Runnable enter = () -> { };
    /** The field lost the keyboard (also when the view closes). */
    Runnable leave = () -> { };

    private static final char BREAK = '↵';

    TextInput(int max) {
        this(max, false);
    }

    TextInput(int max, boolean lines) {
        this.max = max;
        this.lines = lines;
    }

    boolean isEmpty() {
        return text.length() == 0;
    }

    int length() {
        return text.length();
    }

    private void changed() {
        edited = true;
        value = null;
        shown = null;
        before = null;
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
                changed();
            }
        }
    }

    /** No control characters, no formatting codes, no half of a surrogate pair. */
    private boolean insertable(int c) {
        return c == '\n' && lines || c >= 32 && c != 127 && c != '§' && (c < Character.MIN_SURROGATE || c > Character.MAX_SURROGATE);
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
            while (from > 0 && text.charAt(from - 1) <= ' ') {
                from--;
            }
            while (from > 0 && text.charAt(from - 1) > ' ') {
                from--;
            }
        } else if (from > 0) {
            from -= Character.charCount(text.codePointBefore(from));
        }
        if (from < cursor) {
            text.delete(from, cursor);
            cursor = from;
            changed();
        }
    }

    void delete() {
        if (cursor < text.length()) {
            text.delete(cursor, cursor + Character.charCount(text.codePointAt(cursor)));
            changed();
        }
    }

    void clear() {
        text.setLength(0);
        cursor = 0;
        changed();
        edited = false;
    }

    void set(String s) {
        clear();
        insert(s);
        edited = false;
    }

    /** The same string until something changes. */
    String value() {
        if (value == null) {
            value = text.toString();
        }
        return value;
    }

    /** The text as the field draws it. */
    String shown() {
        if (shown == null) {
            shown = lines ? value().replace('\n', BREAK) : value();
        }
        return shown;
    }

    /** What stands before the cursor, as the field draws it. */
    String before() {
        if (before == null || beforeAt != cursor) {
            beforeAt = cursor;
            before = shown().substring(0, cursor);
        }
        return before;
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
