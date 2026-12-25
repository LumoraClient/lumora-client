package dev.lumora.core.chat.text;

import dev.lumora.core.chat.ChatPiece;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The small texts of the chat: counters, timestamps, empty messages, clicks and colors. */
class ChatTextTest {
    @Test
    void tenCounterFormats() {
        List<String> all = java.util.Arrays.stream(CounterFormat.ids()).map(id -> CounterFormat.byId(id).text(2)).toList();
        assertEquals(List.of("(2)", "(x2)", "[2]", "[x2]", "{2}", "<2>", "x2", "×2", "2x", "#2"), all);
        assertEquals("(12)", CounterFormat.byId("something else").text(12), "an unknown value is the default");
        assertEquals("(12)", CounterFormat.byId(null).text(12));
    }

    @Test
    void timesInTwelveAndTwentyFourHours() {
        LocalDateTime evening = LocalDateTime.of(2026, 3, 4, 18, 5, 9);
        assertEquals("18:05", Timestamps.time(evening, false, false));
        assertEquals("18:05:09", Timestamps.time(evening, false, true));
        assertEquals("6:05 PM", Timestamps.time(evening, true, false));
        assertEquals("6:05:09 PM", Timestamps.time(evening, true, true));
        LocalDateTime midnight = LocalDateTime.of(2026, 3, 4, 0, 7);
        assertEquals("00:07", Timestamps.time(midnight, false, false));
        assertEquals("12:07 AM", Timestamps.time(midnight, true, false));
    }

    @Test
    void theDateOnlyForOtherDays() {
        LocalDateTime t = LocalDateTime.of(2026, 3, 4, 18, 5);
        assertEquals("18:05", Timestamps.withDate(t, LocalDate.of(2026, 3, 4), false, false));
        assertEquals("04.03.2026 18:05", Timestamps.withDate(t, LocalDate.of(2026, 3, 5), false, false));
        assertEquals("04.03.2026 18:05", Timestamps.withDate(t, LocalDate.of(2027, 3, 4), false, false), "the same day of another year");
    }

    @Test
    void bracketsWithTheirOwnColor() {
        assertArrayEquals(new String[] {"[", "]"}, Timestamps.brackets("square", "x", "y"));
        assertArrayEquals(new String[] {"(", ")"}, Timestamps.brackets("round", "x", "y"));
        assertArrayEquals(new String[] {"<", ">"}, Timestamps.brackets("angle", "x", "y"));
        assertArrayEquals(new String[] {"{", "}"}, Timestamps.brackets("curly", "x", "y"));
        assertArrayEquals(new String[] {"", ""}, Timestamps.brackets("none", "x", "y"));
        assertArrayEquals(new String[] {">>", ""}, Timestamps.brackets("custom", ">>", null));
        assertEquals(List.of(new ChatPiece("[", 2), new ChatPiece("18:05", 1), new ChatPiece("] ", 2)),
                Timestamps.pieces("18:05", new String[] {"[", "]"}, 1, 2));
        assertEquals("18:05 ", ChatPiece.plain(Timestamps.pieces("18:05", new String[] {"", ""}, 1, 2)), "a space to the message");
    }

    @Test
    void messagesWithNothingToRead() {
        for (String blank : new String[] {null, "", "   ", "\t\n", "§r", "§a §l §r", "\u200B\u200B", "\u00A0", "\u2800\u2800", "\uFEFF", "§"}) {
            assertTrue(BlankMessages.isBlank(blank), "'" + blank + "'");
        }
        for (String text : new String[] {".", "§aHi", "-", "  x  ", "\uE000", "日本"}) {
            assertFalse(BlankMessages.isBlank(text), "'" + text + "'");
        }
    }

    @Test
    void clickKindsByMinecraftsNames() {
        assertEquals(ClickInfo.Kind.OPEN_URL, ClickInfo.Kind.of("open_url"));
        assertEquals(ClickInfo.Kind.RUN_COMMAND, ClickInfo.Kind.of("RUN_COMMAND"));
        assertEquals(ClickInfo.Kind.SUGGEST_COMMAND, ClickInfo.Kind.of("suggest_command"));
        assertEquals(ClickInfo.Kind.OPEN_FILE, ClickInfo.Kind.of("open_file"));
        assertEquals(ClickInfo.Kind.COPY, ClickInfo.Kind.of("copy_to_clipboard"));
        assertEquals(ClickInfo.Kind.OTHER, ClickInfo.Kind.of("change_page"));
        assertEquals(ClickInfo.Kind.OTHER, ClickInfo.Kind.of(null));
        assertEquals("", new ClickInfo(ClickInfo.Kind.COPY, null).value());
    }

    @Test
    void oldVersionsGetTheClosestOfTheSixteenColors() {
        assertEquals(0xF, new ChatPiece("", 0xFFFFFFFF).legacyColor(), "the alpha does not count");
        assertEquals(0x0, new ChatPiece("", 0x080808).legacyColor());
        assertEquals(0xC, new ChatPiece("", 0xFF5050).legacyColor(), "light red");
        assertEquals(0x2, new ChatPiece("", 0x00B000).legacyColor(), "dark green");
        assertEquals(0x7, new ChatPiece("", 0xAAAAAA).legacyColor(), "grey");
    }
}
