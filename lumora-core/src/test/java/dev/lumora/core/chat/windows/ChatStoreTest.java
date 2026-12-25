package dev.lumora.core.chat.windows;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatStoreTest {
    private final ChatStore store = new ChatStore();

    private ChatEntry add(String text) {
        return store.add(text, text, null, null, 0, -1, 100);
    }

    private List<String> texts() {
        return store.all().stream().map(ChatEntry::clean).toList();
    }

    @Test
    void aRepeatedMessageMovesToTheEnd() {
        ChatEntry a = add("a");
        add("b");
        int structure = store.structure();
        ChatEntry again = store.add("a (2)", "a", null, null, 1, a.id(), 100);
        assertEquals(List.of("b", "a"), texts());
        assertTrue(again.id() > a.id());
        assertTrue(store.structure() != structure, "the views have to look at everything again");
        store.add("a (3)", "a", null, null, 2, a.id(), 100);
        assertEquals(3, store.size(), "an id that is gone replaces nothing");
    }

    @Test
    void theOldestGoWhenItIsFull() {
        for (int i = 0; i < 10; i++) {
            store.add("m" + i, "m" + i, null, null, 0, -1, 3);
        }
        assertEquals(List.of("m7", "m8", "m9"), texts());
    }

    @Test
    void restoredEntriesGoInFrontOfTheNewSession() {
        add("another server");
        long from = store.nextId();
        add("new");
        store.restore(List.of(ChatEntry.message(1, "x", "old 1", null, null, 0), ChatEntry.session(2, "s", "line", 0),
                ChatEntry.message(3, "x", "old 2", null, null, 0)), from, 100);
        assertEquals(List.of("old 1", "line", "old 2", "new"), texts());
        assertEquals(List.of("old 1", "line", "old 2"), store.older(from).stream().map(ChatEntry::clean).toList());
        assertTrue(store.hasOlder(from));
        assertEquals(List.of("old 2", "new"), store.recent(3).stream().map(ChatEntry::clean).toList(), "session lines are no messages");

        store.restore(store.older(from), from, 2);
        assertEquals(List.of("old 2", "new"), texts(), "never more than the limit");
        store.restore(List.of(), from, 100);
        assertEquals(List.of("new"), texts());
        assertFalse(store.hasOlder(from));
        assertFalse(new ChatStore().hasOlder(from));
    }

    @Test
    void idsStayInOrderOverTheNextStartOfTheGame() throws InterruptedException {
        long last = add("a").id();
        Thread.sleep(5);
        assertTrue(new ChatStore().nextId() > last);
        long id = store.takeId();
        assertEquals(id + 1, add("b").id(), "a taken id is never used again");
    }
}
