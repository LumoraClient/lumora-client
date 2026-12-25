package dev.lumora.core.chat;

import java.util.List;

/**
 * Text Lumora adds to a chat message (timestamp, counter, session line) with its color. The version adapters turn it into
 * Minecraft text; versions before 1.16 have no free colors and take the closest of the 16 chat colors
 * ({@link #legacyColor()}).
 *
 * @param rgb 0xRRGGBB
 */
public record ChatPiece(String text, int rgb) {
    /** Minecraft's 16 chat colors in the order of their codes 0..f. */
    private static final int[] LEGACY = {0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};

    public ChatPiece {
        text = text == null ? "" : text;
        rgb &= 0xFFFFFF;
    }

    /** Index (0..15) of the chat color closest to {@link #rgb}, the same order as the color codes 0..f. */
    public int legacyColor() {
        int best = 15;
        long bestDistance = Long.MAX_VALUE;
        for (int i = 0; i < LEGACY.length; i++) {
            int dr = (LEGACY[i] >> 16 & 0xFF) - (rgb >> 16 & 0xFF);
            int dg = (LEGACY[i] >> 8 & 0xFF) - (rgb >> 8 & 0xFF);
            int db = (LEGACY[i] & 0xFF) - (rgb & 0xFF);
            long d = 3L * dr * dr + 6L * dg * dg + db * db; // the eye sees green best, blue least
            if (d < bestDistance) {
                bestDistance = d;
                best = i;
            }
        }
        return best;
    }

    /** The texts of {@code pieces} in a row. */
    public static String plain(List<ChatPiece> pieces) {
        StringBuilder b = new StringBuilder();
        for (ChatPiece p : pieces) {
            b.append(p.text());
        }
        return b.toString();
    }
}
