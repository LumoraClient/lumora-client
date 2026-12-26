package dev.lumora.core.chat.history;

import dev.lumora.core.chat.windows.ChatEntry;
import dev.lumora.core.chat.windows.ChatStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Leaving, coming back and what is in the chat then; the client thread is a queue the test empties itself. */
class ChatSessionsTest {
    private static final long MINUTE = 60_000;

    @TempDir
    Path dir;
    private Client client;

    @BeforeEach
    void start() {
        client = new Client();
    }

    /** One run of the game. */
    private final class Client implements ChatSessions.Host {
        final ChatStore store = new ChatStore();
        final Queue<Runnable> thread = new ConcurrentLinkedQueue<>();
        final ChatHistory history = new ChatHistory(dir.resolve("chat-history"), m -> { });
        final ChatSessions sessions;
        boolean save = true;
        boolean restore = true;
        boolean line = true;
        int limit = 100;
        String account = "me";

        Client() {
            sessions = new ChatSessions(this, history);
        }

        @Override public boolean save() { return save; }
        @Override public boolean restore() { return restore; }
        @Override public boolean sessionLine() { return line; }
        @Override public int limit() { return limit; }
        @Override public ChatStore store() { return store; }
        @Override public String account() { return account; }
        @Override public String json(Object message) { return null; }
        @Override public Function<HistoryFile.Line, Object> rebuild() { return HistoryFile.Line::plain; }
        @Override public Object sessionComponent(long time) { return "session"; }
        @Override public String sessionText(long time) { return "session " + time; }
        @Override public void onClientThread(Runnable task) { thread.add(task); }
        @Override public void changed() { }

        ChatEntry say(String text, long now) {
            return say(text, now, -1, 1);
        }

        ChatEntry say(String text, long now, long replaces, int count) {
            ChatEntry e = store.add(text, text, null, null, now, replaces, limit);
            sessions.received(e, text, replaces, count);
            return e;
        }

        /** The background work is done and the client thread has run what came of it. */
        void settle() {
            history.flush(10_000);
            Runnable r;
            while ((r = thread.poll()) != null) {
                r.run();
            }
        }

        void join(String server, long now) {
            sessions.joined(server, now);
            settle();
        }

        /** F3 + D. */
        void clear(long now) {
            store.clear();
            sessions.clearedByPlayer(now);
        }

        List<String> chat() {
            return store.all().stream().map(e -> e.session() ? e.clean() : (String) e.component()).toList();
        }
    }

    private Client restart() {
        client.sessions.left(0);
        client.sessions.close();
        // ids start at the clock: two game starts are never in the same millisecond, two of a fast test can be
        long started = System.currentTimeMillis();
        while (System.currentTimeMillis() == started) {
            Thread.onSpinWait();
        }
        client = new Client();
        return client;
    }

    @Test
    void savedMessagesComeBackInFrontOfTheNewOnes() {
        client.join("a", 0);
        client.say("one", 1);
        client.say("two", 2);
        restart();
        client.say("before the server is known", 9 * MINUTE);
        client.sessions.joined("a", 10 * MINUTE);
        client.say("already new", 10 * MINUTE + 1);
        client.settle();
        assertEquals(List.of("one", "two", "session " + 10 * MINUTE, "before the server is known", "already new"), client.chat());

        restart();
        client.join("a", 20 * MINUTE);
        assertEquals(List.of("one", "two", "session " + 10 * MINUTE, "before the server is known", "already new", "session " + 20 * MINUTE),
                client.chat(), "every visit has its line; the messages from before the join are saved too");
    }

    @Test
    void messagesFromBeforeTheClockWasSetBackStillComeBackInFront() {
        long late = Long.MAX_VALUE / 2; // ids follow the clock
        ChatHistory.Target a = client.history.target("me", "a");
        for (int i = 0; i < 2; i++) {
            HistoryFile.Line l = new HistoryFile.Line(HistoryFile.Kind.MESSAGE, late + i, 0, i, null, "old " + i, null, 1);
            client.history.append(a, 100, () -> l);
        }
        client.history.flush(10_000);
        client.sessions.joined("a", MINUTE);
        client.say("new", MINUTE + 1);
        client.settle();
        assertEquals(List.of("old 0", "old 1", "session " + MINUTE, "new"), client.chat());
        long last = 0;
        for (ChatEntry e : client.store.all()) {
            assertTrue(e.id() > last, "ids go up");
            last = e.id();
        }
    }

    @Test
    void theFirstVisitHasNoLine() {
        client.join("a", 0);
        assertEquals(List.of(), client.chat());
        client.say("hi", 1);
        assertEquals(List.of("hi"), client.chat());
    }

    @Test
    void comingBackSoonIsTheSameSession() {
        client.join("a", 0);
        client.say("one", 1);
        client.sessions.left(1000);
        client.join("a", 1000 + 9_999);
        client.say("two", 12_000);
        assertEquals(List.of("one", "two"), client.chat());

        client.sessions.left(20_000);
        client.join("a", 30_000);
        assertEquals(List.of("one", "two", "session 30000"), client.chat(), "after ten seconds it is a new one");

        client.sessions.left(31_000);
        client.join("a", MINUTE);
        assertEquals(List.of("one", "two", "session 60000"), client.chat(), "nothing was said: only the newest line");

        client.say("three", MINUTE);
        restart();
        client.join("a", 5 * MINUTE);
        assertEquals(List.of("one", "two", "session 60000", "three", "session 300000"), client.chat(), "the file says the same");
    }

    @Test
    void comingBackSoonAfterTheChatWasEmptiedOnLeaving() {
        client.join("a", 0);
        client.say("one", 1);
        client.sessions.left(1000);
        client.store.clear();
        client.sessions.clearedOnLeaving();
        client.join("a", 2000);
        assertEquals(List.of("one"), client.chat(), "read again, still the same session");
    }

    @Test
    void everyServerAndAccountHasItsOwnChat() {
        client.join("a", 0);
        client.say("on a", 1);
        client.sessions.left(2);
        client.join("b", MINUTE);
        assertEquals(List.of(), client.chat(), "nothing from the other server");
        client.say("on b", MINUTE + 1);
        client.sessions.left(MINUTE + 2);
        client.join("a", 2 * MINUTE);
        assertEquals(List.of("on a", "session " + 2 * MINUTE), client.chat());
        client.sessions.left(2 * MINUTE + 1);
        client.account = "another";
        client.join("a", 3 * MINUTE);
        assertEquals(List.of(), client.chat());
    }

    @Test
    void aSlowRestoreOfAServerAlreadyLeftDoesNotShowUp() {
        client.join("a", 0);
        client.say("on a", 1);
        restart();
        client.sessions.joined("a", MINUTE);
        client.history.flush(10_000); // read, but the client thread did not get to it yet
        client.sessions.left(MINUTE + 1);
        client.join("b", MINUTE + 2);
        assertEquals(List.of(), client.chat());
        client.say("on b", MINUTE + 3);
        client.settle();
        assertEquals(List.of("on b"), client.chat());
    }

    @Test
    void messagesOfAServerLeftBeforeItsRestoreDoNotMoveToTheNextOne() {
        client.join("a", 0);
        client.say("on a", 1);
        client.sessions.left(2);
        client.sessions.joined("b", MINUTE);
        client.say("on b", MINUTE + 1);
        client.sessions.left(MINUTE + 2); // the restore of b never came through
        client.join("a", 2 * MINUTE);
        assertEquals(List.of("on a", "session " + 2 * MINUTE), client.chat());
    }

    @Test
    void whatThePlayerClearedDoesNotComeBack() {
        client.join("a", 0);
        client.say("secret", 1);
        client.clear(2);
        client.say("after", 3);
        restart();
        client.join("a", MINUTE);
        assertEquals(List.of("after", "session " + MINUTE), client.chat());
        client.clear(MINUTE + 1);
        client.sessions.left(MINUTE + 2);
        client.join("a", 2 * MINUTE);
        assertEquals(List.of(), client.chat(), "also not in the same run of the game");
    }

    @Test
    void clearingWhileTheMessagesAreStillBeingRead() {
        client.join("a", 0);
        client.say("secret", 1);
        restart();
        client.sessions.joined("a", MINUTE);
        client.clear(MINUTE + 1);
        client.settle();
        assertEquals(List.of(), client.chat());
        client.say("after", MINUTE + 2);
        client.sessions.left(MINUTE + 3);
        client.join("a", 2 * MINUTE);
        assertEquals(List.of("after", "session " + 2 * MINUTE), client.chat());
    }

    @Test
    void repeatedMessagesComeBackAsOne() {
        client.join("a", 0);
        ChatEntry first = client.say("vote", 1);
        client.say("hi", 2);
        client.say("vote (2)", 3, first.id(), 2);
        restart();
        client.join("a", MINUTE);
        assertEquals(List.of("hi", "vote (2)", "session " + MINUTE), client.chat());
    }

    @Test
    void deletingThisServer() {
        client.join("b", 0);
        client.say("on b", 1);
        client.sessions.left(2);
        client.join("a", MINUTE);
        client.say("old", MINUTE + 1);
        client.sessions.left(MINUTE + 2);
        client.join("a", 2 * MINUTE);
        client.say("new", 2 * MINUTE + 1);
        assertTrue(client.sessions.deleteCurrent());
        assertEquals(List.of("new"), client.chat(), "restored messages go from the screen too, the ones just read stay");
        restart();
        client.join("a", 3 * MINUTE);
        assertEquals(List.of(), client.chat());
        client.sessions.left(3 * MINUTE);
        assertFalse(client.sessions.deleteCurrent(), "not on a server");
        client.join("b", 4 * MINUTE);
        assertEquals(List.of("on b", "session " + 4 * MINUTE), client.chat(), "the other server stays");
    }

    @Test
    void deletingEverythingAlsoStopsARunningRestore() {
        client.join("a", 0);
        client.say("old", 1);
        restart();
        client.sessions.joined("a", MINUTE);
        client.sessions.deleteAll();
        client.settle();
        assertEquals(List.of(), client.chat());
        client.say("new", MINUTE + 1);
        restart();
        client.join("a", 2 * MINUTE);
        assertEquals(List.of("new", "session " + 2 * MINUTE), client.chat(), "what comes afterwards is saved again");
    }

    @Test
    void savingOffWritesNothing() {
        client.save = false;
        client.say("early", 0);
        client.join("a", 1);
        client.say("one", 2);
        client.clear(3);
        client.say("two", 4);
        client.sessions.left(5);
        client.join("a", MINUTE);
        assertEquals(List.of("two", "session " + MINUTE), client.chat(), "the line still parts what stayed on the screen");
        client.sessions.close();
        assertFalse(Files.exists(dir.resolve("chat-history")));
    }

    @Test
    void restoringOffKeepsSaving() {
        client.join("a", 0);
        client.say("one", 1);
        restart();
        client.restore = false;
        client.join("a", MINUTE);
        assertEquals(List.of(), client.chat());
        client.say("two", MINUTE + 1);
        restart();
        client.join("a", 2 * MINUTE);
        assertEquals(List.of("one", "session " + MINUTE, "two", "session " + 2 * MINUTE), client.chat());
    }

    @Test
    void theLineCanBeSwitchedOff() {
        client.line = false;
        client.join("a", 0);
        client.say("one", 1);
        client.sessions.left(2);
        client.join("a", MINUTE);
        client.say("two", MINUTE + 1);
        assertEquals(List.of("one", "two"), client.chat());
        restart();
        client.line = false;
        client.join("a", 2 * MINUTE);
        assertEquals(List.of("one", "two"), client.chat());
    }

    @Test
    void noServerNothingToDo() {
        client.join("", 0);
        client.join(null, 0);
        client.say("menu", 1);
        client.sessions.close();
        assertFalse(Files.exists(dir.resolve("chat-history")));
        assertEquals(List.of("menu"), client.chat());
    }

    @Test
    void sixteenThousandMessagesComeBack() {
        client.limit = 16384;
        client.join("a", 0);
        for (int i = 0; i < 16500; i++) {
            client.say("message " + i, i);
        }
        restart();
        client.limit = 16384;
        client.join("a", 100 * MINUTE);
        List<String> chat = client.chat();
        assertEquals(16384, chat.size());
        assertEquals("message 16499", chat.get(chat.size() - 2), "the newest ones, then the line");
    }
}
