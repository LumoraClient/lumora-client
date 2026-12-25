package dev.lumora.core.chat.history;

import dev.lumora.core.chat.history.HistoryFile.Kind;
import dev.lumora.core.chat.history.HistoryFile.Line;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatHistoryTest {
    @TempDir
    Path dir;
    private Path root;
    private final List<String> warnings = new CopyOnWriteArrayList<>();
    private ChatHistory history;

    @BeforeEach
    void create() {
        root = dir.resolve("chat-history");
        history = new ChatHistory(root, warnings::add);
    }

    private static Line message(long id, String text) {
        return new Line(Kind.MESSAGE, id, 0, id, null, text, null, 1);
    }

    private List<String> load(ChatHistory from, ChatHistory.Target t) throws Exception {
        CompletableFuture<List<Line>> done = new CompletableFuture<>();
        from.load(t, 100, done::complete);
        return done.get(10, TimeUnit.SECONDS).stream().map(Line::plain).toList();
    }

    @Test
    void theSameServerWrittenDifferently() {
        assertEquals("play.example.net", ChatHistory.serverKey(" Play.Example.net:25565 "));
        assertEquals("play.example.net", ChatHistory.serverKey("play.example.net."));
        assertEquals("play.example.net:25566", ChatHistory.serverKey("play.example.net:25566"), "another port is another server");
        assertEquals("", ChatHistory.serverKey(null));
    }

    @Test
    void everyAccountAndServerHasItsOwnFile() {
        Path a = history.target("0a-1b", "play.example.net").file();
        assertEquals(root.resolve("0a1b").resolve("play.example.net.jsonl"), a, "a name one can read");
        assertNotEquals(a, history.target("0a-1c", "play.example.net").file());
        assertNotEquals(a, history.target("0a-1b", "play.example.org").file());
        assertNotEquals(history.target("x", "world:A B").file(), history.target("x", "world:A_B").file(),
                "names that only differ in left out characters");
        assertNotEquals(history.target("x", "world:a").file(), history.target("x", "world:A").file());
        assertEquals(history.target(null, "s").file(), history.target(" ", "s").file(), "no account known");
    }

    @Test
    void noNameLeavesTheFolder() {
        for (String evil : List.of("..", ".", "../../secret", "..\\..\\secret", "/etc/passwd", "C:\\Windows\\win.ini", "a/../../b", "con",
                "nul.txt", "com1", "a:b", "a\u0000b", "...", "x".repeat(500), "\u202Eevil", "a.", "server/", "*?|<>\"")) {
            for (Path f : List.of(history.target("acc", evil).file(), history.target(evil, "server").file())) {
                assertEquals(root, f.normalize().getParent().getParent(), evil);
                assertEquals(f, f.normalize(), evil);
                String account = f.getParent().getFileName().toString();
                String name = f.getFileName().toString();
                assertTrue(name.matches("[a-z0-9._-]{1,90}\\.jsonl"), name);
                assertTrue(account.matches("[a-z0-9_-][a-z0-9._-]{0,90}"), account);
                assertFalse(name.matches("(con|nul|com1)\\..*"), "reserved in Windows: " + name);
                assertFalse(account.matches("(con|nul|com1)(\\..*)?"), "reserved in Windows: " + account);
            }
        }
    }

    @Test
    void messagesAreWrittenAndReadAgain() throws Exception {
        ChatHistory.Target t = history.target("acc", "server");
        history.append(t, 100, () -> message(1, "one"));
        history.append(t, 100, () -> null);
        history.append(t, 100, () -> message(2, "two"));
        assertEquals(List.of("one", "two"), load(history, t), "also what is not written yet");
        history.append(t, 100, () -> message(3, "three"));
        history.flush(5000);
        assertTrue(Files.isRegularFile(t.file()));
        assertEquals(List.of("one", "two", "three"), load(new ChatHistory(root, warnings::add), t), "after a restart");
        assertEquals(List.of(), warnings);
    }

    @Test
    void aBrokenMessageDoesNotStopTheOthers() throws Exception {
        ChatHistory.Target t = history.target("acc", "server");
        history.append(t, 100, () -> {
            throw new IllegalStateException("cannot be read");
        });
        history.append(t, 100, () -> message(2, "two"));
        assertEquals(List.of("two"), load(history, t));
        assertEquals(1, warnings.size());
    }

    @Test
    void theFileDoesNotGrowForever() throws Exception {
        ChatHistory.Target t = history.target("acc", "server");
        for (int i = 1; i <= 2000; i++) {
            int n = i;
            history.append(t, 10, () -> message(n, "message " + n));
            if (i % 100 == 0) {
                history.flush(5000);
            }
        }
        history.flush(5000);
        long lines;
        try (var s = Files.lines(t.file())) {
            lines = s.count();
        }
        assertTrue(lines <= 2 * 10 + 200 + 100, "lines: " + lines);
        List<String> kept = load(history, t);
        assertTrue(kept.size() >= 10);
        assertEquals("message 2000", kept.get(kept.size() - 1));
    }

    @Test
    void deletingOneServerOrEverything() throws Exception {
        ChatHistory.Target a = history.target("acc", "a");
        ChatHistory.Target b = history.target("acc", "b");
        ChatHistory.Target other = history.target("other", "a");
        for (ChatHistory.Target t : List.of(a, b, other)) {
            history.append(t, 100, () -> message(1, "hi"));
        }
        history.flush(5000);
        history.append(a, 100, () -> message(2, "not written yet"));
        history.delete(a);
        history.flush(5000);
        assertFalse(Files.exists(a.file()));
        assertTrue(Files.exists(b.file()));
        assertTrue(Files.exists(other.file()));

        Path foreign = Files.writeString(b.file().resolveSibling("notes.txt"), "mine");
        history.append(b, 100, () -> message(3, "not written yet"));
        history.deleteAll();
        history.flush(5000);
        assertFalse(Files.exists(b.file()));
        assertFalse(Files.exists(other.file().getParent()), "an empty folder goes too");
        assertTrue(Files.exists(foreign), "only Lumora's own files");
        assertEquals(List.of(), load(history, b));
    }

    @Test
    void anUnusableFolderOnlyWarns() throws IOException {
        Files.writeString(root, "a file where the folder should be");
        history.append(history.target("acc", "a"), 100, () -> message(1, "hi"));
        history.flush(5000);
        assertEquals(1, warnings.size());
        assertEquals("a file where the folder should be", Files.readString(root));
    }

    @Test
    void aCutEmojiAndAHalfLineCostNothing() throws Exception {
        ChatHistory.Target t = history.target("a", "s");
        history.append(t, 100, () -> message(1, "eins"));
        history.flush(5000);
        Files.writeString(t.file(), "{\"i\":2,\"t\":", java.nio.file.StandardOpenOption.APPEND); // a crash in the middle
        ChatHistory again = new ChatHistory(root, warnings::add);
        again.append(t, 100, () -> message(3, "drei"));
        again.append(t, 100, () -> message(4, "halb \uD83D"));
        again.append(t, 100, () -> message(5, "fünf"));
        assertEquals(List.of("eins", "drei", "halb ?", "fünf"), load(again, t));
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void whatCouldNotBeWrittenIsTriedAgain() throws Exception {
        ChatHistory.Target t = history.target("a", "s");
        Files.createDirectories(root);
        Files.writeString(root.resolve("a"), "a file where the folder should be");
        history.append(t, 100, () -> message(1, "eins"));
        history.flush(5000);
        history.flush(5000);
        assertEquals(1, warnings.size(), "one warning, not one every time");
        Files.delete(root.resolve("a"));
        history.append(t, 100, () -> message(2, "zwei"));
        assertEquals(List.of("eins", "zwei"), load(history, t));
    }

    @Test
    void deletingAlsoTakesWhatACrashLeft() throws Exception {
        ChatHistory.Target t = history.target("a", "s");
        history.append(t, 100, () -> message(1, "eins"));
        history.flush(5000);
        Path left = t.file().resolveSibling("s.jsonl.tmp");
        Files.writeString(left, "secret");
        history.delete(t);
        history.flush(5000);
        assertFalse(Files.exists(left));
        Files.writeString(left, "secret");
        history.deleteAll();
        history.flush(5000);
        assertFalse(Files.exists(left));
    }
}
