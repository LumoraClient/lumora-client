package dev.lumora.core.cosmetics;

import dev.lumora.api.game.WorldAccess;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NameFinderTest {
    private static final UUID STEVE = new UUID(1, 1);
    private static final UUID ALEX = new UUID(2, 2);
    private static final UUID PLAIN = new UUID(3, 3);
    private static final UUID PROXY = new UUID(4, 4);
    private static final List<WorldAccess.TabEntry> ALL = List.of(new WorldAccess.TabEntry(STEVE, "Steve"),
            new WorldAccess.TabEntry(ALEX, "Alex_1"), new WorldAccess.TabEntry(PLAIN, "Plain"), new WorldAccess.TabEntry(PROXY, ".Pro"));

    private static int[] cps(String s) {
        return s.codePoints().toArray();
    }

    private static NameFinder<String> finder() {
        NameFinder<String> f = new NameFinder<>(true);
        assertTrue(f.update(0, true, () -> ALL, id -> !id.equals(PLAIN)));
        return f;
    }

    private static List<NameFinder.Match> find(String s) {
        return finder().find(cps(s));
    }

    @Test
    void findsWholeWordsOnly() {
        assertEquals(List.of(new NameFinder.Match(1, 6, STEVE)), find("<Steve> hi"));
        assertEquals(List.of(new NameFinder.Match(0, 5, STEVE)), find("Steve joined the game"));
        assertEquals(List.of(new NameFinder.Match(4, 9, STEVE)), find("bye Steve"));
        assertEquals(List.of(new NameFinder.Match(0, 5, STEVE), new NameFinder.Match(8, 14, ALEX), new NameFinder.Match(16, 21, STEVE)),
                find("Steve \u2694 Alex_1, Steve!"));
        assertTrue(find("Steves Steve_ xSteve Steve1 steve \u00e4Steve Alex").isEmpty());
        assertTrue(find("<Plain> hello").isEmpty());
        assertTrue(find("").isEmpty());
    }

    /** Positions count characters as Minecraft draws them, an emoji is one. */
    @Test
    void positionsAreCodePoints() {
        assertEquals(List.of(new NameFinder.Match(2, 7, STEVE)), find("\uD83D\uDE00 Steve"));
    }

    @Test
    void namesWithOtherCharacters() {
        assertEquals(List.of(new NameFinder.Match(1, 5, PROXY)), find("<.Pro> hi Pro"));
        assertTrue(find("a.Pro .Prox").stream().noneMatch(m -> m.from() == 6));
    }

    /** The names are collected at most twice a second, a line is prepared once while they stay the same. */
    @Test
    void remembersLinesUntilTheNamesChange() {
        NameFinder<String> f = new NameFinder<>(true);
        AtomicInteger asked = new AtomicInteger();
        AtomicInteger built = new AtomicInteger();
        List<WorldAccess.TabEntry> players = new java.util.ArrayList<>(ALL.subList(0, 1));
        java.util.function.Supplier<List<WorldAccess.TabEntry>> source = () -> {
            asked.incrementAndGet();
            return players;
        };
        Object line = new Object();
        Object other = new Object();
        for (int t = 0; t < 490; t += 10) {
            assertTrue(f.update(t, true, source, id -> true));
            assertEquals("made", f.line(line, () -> "made" + (built.incrementAndGet() > 1 ? "again" : "")));
            assertNull(f.line(other, () -> {
                built.addAndGet(100);
                return null;
            }));
        }
        assertEquals(1, asked.get());
        assertEquals(101, built.get());
        assertTrue(f.update(500, true, source, id -> true));
        assertEquals(2, asked.get());
        assertEquals("made", f.line(line, () -> "new"));
        players.add(ALL.get(1));
        assertTrue(f.update(1000, true, source, id -> true));
        assertEquals("new", f.line(line, () -> "new"));
    }

    @Test
    void nothingToDoWithoutEffectsOrSwitchedOff() {
        NameFinder<String> f = new NameFinder<>(true);
        assertFalse(f.update(0, true, () -> ALL, id -> false));
        assertFalse(f.update(500, false, () -> {
            throw new AssertionError("asked while switched off");
        }, id -> true));
        // at once when it is switched on again
        assertTrue(f.update(510, true, () -> ALL, id -> true));
        assertFalse(f.update(520, false, () -> ALL, id -> true));
    }

    @Test
    void equalLinesForTextsBuiltAnew() {
        NameFinder<String> f = new NameFinder<>(false);
        String made = f.line(new String("a"), () -> "x");
        assertSame(made, f.line(new String("a"), () -> "y"));
        for (int i = 0; i < NameFinder.MAX_LINES * 3; i++) {
            f.line("line " + i, () -> "z");
        }
        assertEquals("y", f.line("a", () -> "y"));
    }

    /** In the tab list only the name itself moves: not the rank before it, nor icons and notes around it. */
    @Test
    void nameInTheTabList() {
        int[] row = cps("* [Steve] Steve ~ Steve");
        assertEquals(new NameFinder.Match(10, 15, STEVE), NameFinder.in(row, 2, 15, "Steve", STEVE));
        // glued to a clan tag
        assertEquals(new NameFinder.Match(2, 7, STEVE), NameFinder.in(cps("ABSteve"), 0, 7, "Steve", STEVE));
        // a nickname: the part the server sent
        assertEquals(new NameFinder.Match(2, 6, STEVE), NameFinder.in(cps("* Nick ~"), 2, 6, "Steve", STEVE));
        assertEquals(new NameFinder.Match(2, 6, STEVE), NameFinder.in(cps("* Nick ~"), 2, 6, null, STEVE));
        assertEquals(new NameFinder.Match(0, 0, STEVE), NameFinder.in(new int[0], 0, 4, "Steve", STEVE));
    }
}
