package dev.lumora.core.cosmetics;

import java.util.Locale;

/**
 * What a cosmetic without a model does to the player's name: a symbol behind it, a title above it (in the tab list
 * behind it), or both.
 *
 * @param symbol symbol behind the name, {@code null} for none
 * @param title  whether it shows a title
 * @param text   the title; {@code null}: the cosmetic's (translated) name
 * @param color  colour if the cosmetic has no colour variants
 * @param effect how the name itself is animated, {@code null} for not at all
 */
public record NameStyle(String symbol, boolean title, String text, Color color, NameFx.Effect effect) {
    static final int MAX_SYMBOL = 2;
    static final int MAX_TITLE = 24;

    /** Minecraft's chat colours: lines above a name know only these, so the tab list and the menu use them too. */
    public enum Color {
        WHITE('f', 0xFFFFFF),
        GOLD('6', 0xFFAA00),
        YELLOW('e', 0xFFFF55),
        RED('c', 0xFF5555),
        GREEN('a', 0x55FF55),
        CYAN('b', 0x55FFFF),
        BLUE('9', 0x5555FF),
        PURPLE('5', 0xAA00AA),
        PINK('d', 0xFF55FF);

        public final char code;
        public final int rgb;

        Color(char code, int rgb) {
            this.code = code;
            this.rgb = rgb;
        }

        public static Color of(String name, Color fallback) {
            for (Color c : values()) {
                if (c.name().toLowerCase(Locale.ROOT).equals(name)) {
                    return c;
                }
            }
            return fallback;
        }
    }

    /** Text from an own file: no formatting codes or control characters, at most {@code max} characters. */
    static String clean(String s, int max) {
        if (s == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (int cp : s.trim().codePoints().toArray()) {
            if (cp != '\u00a7' && !Character.isISOControl(cp) && count < max) {
                out.appendCodePoint(cp);
                count++;
            }
        }
        return out.isEmpty() ? null : out.toString();
    }
}
