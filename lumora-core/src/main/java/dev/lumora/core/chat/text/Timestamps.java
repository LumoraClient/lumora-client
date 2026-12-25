package dev.lumora.core.chat.text;

import dev.lumora.core.chat.ChatPiece;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** Texts of the chat's timestamps and session lines. */
public final class Timestamps {
    private static final String[][] BRACKETS = {{"square", "[", "]"}, {"round", "(", ")"}, {"angle", "<", ">"},
            {"curly", "{", "}"}, {"none", "", ""}};

    private Timestamps() {
    }

    /** "18:05", "18:05:09", "6:05 PM" or "6:05:09 PM". */
    public static String time(LocalDateTime t, boolean twelveHours, boolean seconds) {
        String pattern = twelveHours ? seconds ? "h:mm:ss a" : "h:mm a" : seconds ? "HH:mm:ss" : "HH:mm";
        return t.format(DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH));
    }

    /** The time, with the date in front when it is not from today (restored messages). */
    public static String withDate(LocalDateTime t, LocalDate today, boolean twelveHours, boolean seconds) {
        String time = time(t, twelveHours, seconds);
        return t.toLocalDate().equals(today) ? time : date(t) + " " + time;
    }

    public static String date(LocalDateTime t) {
        return t.format(DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ENGLISH));
    }

    public static LocalDateTime local(long millis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault());
    }

    /** Opening and closing bracket of a style; "custom" takes the two given texts. */
    public static String[] brackets(String style, String open, String close) {
        if ("custom".equals(style)) {
            return new String[] {open == null ? "" : open, close == null ? "" : close};
        }
        for (String[] b : BRACKETS) {
            if (b[0].equals(style)) {
                return new String[] {b[1], b[2]};
            }
        }
        return new String[] {"[", "]"};
    }

    /** The timestamp in front of a message, with the space after it. */
    public static List<ChatPiece> pieces(String time, String[] brackets, int timeRgb, int bracketRgb) {
        List<ChatPiece> out = new java.util.ArrayList<>(3);
        if (!brackets[0].isEmpty()) {
            out.add(new ChatPiece(brackets[0], bracketRgb));
        }
        out.add(new ChatPiece(time, timeRgb));
        out.add(new ChatPiece(brackets[1] + " ", bracketRgb));
        return out;
    }
}
