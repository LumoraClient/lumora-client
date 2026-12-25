package dev.lumora.core.chat.text;

import java.util.ArrayList;
import java.util.List;

/** How the counter of a repeated message looks: ten formats, chosen by their id in the chat module's settings. */
public enum CounterFormat {
    ROUND("(", ")"),
    ROUND_X("(x", ")"),
    SQUARE("[", "]"),
    SQUARE_X("[x", "]"),
    CURLY("{", "}"),
    ANGLE("<", ">"),
    X("x", ""),
    TIMES("×", ""),
    X_AFTER("", "x"),
    HASH("#", "");

    private final String before;
    private final String after;

    CounterFormat(String before, String after) {
        this.before = before;
        this.after = after;
    }

    public String id() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    /** The counter, e.g. "(2)". */
    public String text(int count) {
        return before + count + after;
    }

    public static CounterFormat byId(String id) {
        for (CounterFormat f : values()) {
            if (f.id().equals(id)) {
                return f;
            }
        }
        return ROUND;
    }

    public static String[] ids() {
        List<String> out = new ArrayList<>();
        for (CounterFormat f : values()) {
            out.add(f.id());
        }
        return out.toArray(new String[0]);
    }
}
