package dev.lumora.core.chat.text;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageStackerTest {
    private static final long SPAN = 60_000;
    private final MessageStacker s = new MessageStacker();

    private int add(String text, long at, boolean consecutive) {
        return s.add(text, at, SPAN, consecutive).count();
    }

    @Test
    void theSameMessageRightAfterItselfCountsUp() {
        assertEquals(1, add("Hello", 0, true));
        assertEquals(2, add("Hello", 10, true));
        assertEquals(3, add(" Hello ", 20, true), "spaces around it do not matter");
        assertEquals(1, add("Bye", 30, true));
        assertEquals(1, add("Hello", 40, true), "another message came in between");
        assertEquals(1, add("hello", 50, true), "another text");
    }

    @Test
    void otherMessagesInBetweenOnlyWhenAllowed() {
        MessageStacker.Seen first = s.add("Vote now", 0, SPAN, false);
        add("Hi", 10, false);
        add("How are you?", 20, false);
        MessageStacker.Seen again = s.add("Vote now", 30, SPAN, false);
        assertSame(first, again, "what the chat module noted for its line is still there");
        assertEquals(2, again.count());
        assertEquals(2, add("Hi", 40, false), "every text has a counter of its own");
    }

    @Test
    void theTimeSpanStartsAgainWithEveryRepeat() {
        assertEquals(1, add("tick", 0, true));
        assertEquals(2, add("tick", SPAN, true), "just in time");
        assertEquals(3, add("tick", 2 * SPAN, true), "counted from the last one, not the first");
        assertEquals(1, add("tick", 3 * SPAN + 1, true), "too late");
        assertEquals(1, add("tick", 0, true), "the clock was set back");
    }

    @Test
    void emptyMessagesNeverStack() {
        assertEquals(1, add("", 0, true));
        assertEquals(1, add("", 1, true));
        assertEquals(1, add("  ", 2, false));
        assertEquals(1, add(null, 3, false));
    }

    @Test
    void knowsTheNewestAndForgetsOnReset() {
        assertFalse(s.isNewest("a"));
        MessageStacker.Seen a = s.add("a", 0, SPAN, true);
        assertTrue(s.isNewest(" a "));
        add("b", 1, true);
        assertFalse(s.isNewest("a"));
        s.reset();
        assertFalse(s.isNewest("b"));
        assertNotSame(a, s.add("a", 2, SPAN, false));
    }

    @Test
    void remembersOnlyTheLastTexts() {
        for (int i = 0; i <= MessageStacker.MAX_REMEMBERED; i++) {
            add("message " + i, i, false);
        }
        assertEquals(2, add("message 1", 500, false), "still known");
        assertEquals(1, add("message 0", 501, false), "the oldest one was dropped");
    }
}
