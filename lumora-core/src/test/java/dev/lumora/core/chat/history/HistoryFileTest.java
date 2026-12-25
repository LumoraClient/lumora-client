package dev.lumora.core.chat.history;

import dev.lumora.core.chat.history.HistoryFile.Kind;
import dev.lumora.core.chat.history.HistoryFile.Line;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HistoryFileTest {
    @TempDir
    Path dir;

    private static Line message(long id, String text) {
        return new Line(Kind.MESSAGE, id, 0, 1000 + id, null, text, null, 1);
    }

    private Path file(Line... lines) throws IOException {
        Path f = dir.resolve("chat.jsonl");
        HistoryFile.write(f, "play.example.net", List.of(lines));
        return f;
    }

    private static List<String> texts(List<Line> lines) {
        return lines.stream().map(l -> l.kind() == Kind.SESSION ? "---" : l.plain()).toList();
    }

    @Test
    void everythingOfAMessageSurvives() {
        Line l = new Line(Kind.MESSAGE, 7, 5, 123456789012L, "Steve", "<Steve> \"quotes\" \\ §a ü 日本 \n \uD83D\uDE00", "{\"text\":\"x\"}", 3);
        String s = HistoryFile.encode(l);
        assertFalse(s.contains("\n"), "one line in the file");
        assertEquals(l, HistoryFile.decode(s));
        assertEquals(message(1, "hi"), HistoryFile.decode(HistoryFile.encode(message(1, "hi"))));
        assertEquals(Line.session(3, 9), HistoryFile.decode(HistoryFile.encode(Line.session(3, 9))));
        assertEquals(Line.clear(4, 9), HistoryFile.decode(HistoryFile.encode(Line.clear(4, 9))));
    }

    @Test
    void aGiantMessageIsSavedAsPlainText() {
        Line l = new Line(Kind.MESSAGE, 1, 0, 1, null, "short", "x".repeat(HistoryFile.MAX_JSON + 1), 1);
        Line back = HistoryFile.decode(HistoryFile.encode(l));
        assertNull(back.json());
        assertEquals("short", back.plain());
    }

    @Test
    void damagedLinesAreSkipped() throws IOException {
        Path f = dir.resolve("chat.jsonl");
        Files.writeString(f, HistoryFile.header("a") + "\n" + HistoryFile.encode(message(1, "one")) + "\n"
                + "{\"i\":2,\"t\":10,\"p\":\"cut o\n"
                + "\n   \nnull\n[1,2]\nnot json at all }{\n\u0000\u0000\u0000\n"
                + "{\"i\":\"x\",\"t\":1,\"p\":\"no number\"}\n{\"i\":3,\"p\":\"no time\"}\n{\"i\":4,\"t\":1,\"k\":\"future kind\"}\n"
                + "{\"i\":5,\"t\":1,\"p\":{\"a\":1}}\n"
                + HistoryFile.encode(message(6, "two")) + "\n");
        Files.write(f, new byte[] {(byte) 0xC3, (byte) 0x28, (byte) 0xFF, '\n'}, StandardOpenOption.APPEND);
        Files.writeString(f, HistoryFile.encode(message(7, "three")), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        assertEquals(List.of("one", "two", "three"), texts(HistoryFile.read(f, 100)));
    }

    @Test
    void aRepeatedMessageTakesThePlaceOfItsOldLine() throws IOException {
        Path f = file(message(1, "vote"), message(2, "hi"), new Line(Kind.MESSAGE, 3, 1, 5, null, "vote", null, 2),
                new Line(Kind.MESSAGE, 4, 99, 6, null, "bye", null, 2));
        List<Line> lines = HistoryFile.read(f, 100);
        assertEquals(List.of("hi", "vote", "bye"), texts(lines), "at the place of the newest one; an unknown id does not matter");
        assertEquals(2, lines.get(1).count());
    }

    @Test
    void onlyTheNewestMessagesAreRead() throws IOException {
        Path f = file(message(1, "a"), message(2, "b"), Line.session(3, 1), message(4, "c"), message(5, "d"));
        assertEquals(List.of("c", "d"), texts(HistoryFile.read(f, 2)));
        assertEquals(List.of("b", "---", "c", "d"), texts(HistoryFile.read(f, 3)), "session lines do not count as messages");
        assertEquals(List.of(), HistoryFile.read(f, 0));
    }

    @Test
    void whatWasClearedIsGone() throws IOException {
        Path f = file(message(1, "a"), Line.session(2, 1), message(3, "b"), Line.clear(4, 2), message(5, "c"));
        assertEquals(List.of("c"), texts(HistoryFile.read(f, 100)));
    }

    @Test
    void aSessionWithoutMessagesHasNoLine() throws IOException {
        Path f = file(message(1, "a"), Line.session(2, 1), Line.session(3, 2), Line.session(4, 3), message(5, "b"));
        List<Line> lines = HistoryFile.read(f, 100);
        assertEquals(List.of("a", "---", "b"), texts(lines));
        assertEquals(4, lines.get(1).id(), "the session the message belongs to");
    }

    @Test
    void noFileIsAnEmptyHistory() throws IOException {
        assertTrue(HistoryFile.read(dir.resolve("none.jsonl"), 10).isEmpty());
        assertTrue(HistoryFile.read(dir, 10).isEmpty(), "a folder");
    }
}
