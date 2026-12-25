package dev.lumora.core.chat.text;

/** Messages without anything to read: only spaces, formatting codes and invisible characters. */
public final class BlankMessages {
    private BlankMessages() {
    }

    public static boolean isBlank(String plain) {
        if (plain == null) {
            return true;
        }
        for (int i = 0; i < plain.length(); i++) {
            char c = plain.charAt(i);
            if (c == '§') {
                i++; // the code after it is not shown either
                continue;
            }
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c) && !invisible(c)) {
                return false;
            }
        }
        return true;
    }

    private static boolean invisible(char c) {
        return c < ' ' || c >= '\u200B' && c <= '\u200F' || c >= '\u2060' && c <= '\u2064' || c == '\uFEFF' || c == '\u00AD'
                || c == '\u2800' || c >= '\u202A' && c <= '\u202E';
    }
}
