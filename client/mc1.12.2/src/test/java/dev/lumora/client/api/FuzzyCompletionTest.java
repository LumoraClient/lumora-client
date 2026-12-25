package dev.lumora.client.api;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FuzzyCompletionTest {
    private static final String[] NONE = {};
    private final FuzzyCompletion f = new FuzzyCompletion();

    @Test
    void mistypedCommandNameAsksOnceMore() {
        f.asked("/gamemdoe", 0);
        FuzzyCompletion.Answer a = f.answered(NONE, "/gamemdoe", true, 1);
        assertEquals("/", a.ask());
        assertTrue(f.waiting("/gamemdoe", 2));
        a = f.answered(new String[] {"/gamemode", "/give", "/help"}, "/gamemdoe", true, 3);
        assertNull(a.ask());
        assertEquals(List.of("/gamemode"), a.results());
        assertFalse(f.waiting("/gamemdoe", 4));
    }

    @Test
    void lastWordOfACommand() {
        f.asked("/give @p dsword", 0);
        assertEquals("/give @p ", f.answered(NONE, "/give @p dsword", true, 1).ask());
        assertEquals("minecraft:diamond_sword", f.answered(new String[] {"minecraft:dirt", "minecraft:diamond_sword"},
                "/give @p dsword", true, 2).results().get(0));
    }

    @Test
    void neverAsksTwiceAndNothingFoundIsNothing() {
        f.asked("/zzzzz", 0);
        assertEquals("/", f.answered(NONE, "/zzzzz", true, 1).ask());
        FuzzyCompletion.Answer a = f.answered(NONE, "/zzzzz", true, 2);
        assertNull(a.ask());
        assertTrue(a.results().isEmpty());
        assertNull(f.answered(NONE, "/zzzzz", true, 3));
    }

    @Test
    void otherTextDropsTheAnswer() {
        f.asked("/hlep", 0);
        assertEquals("/", f.answered(NONE, "/hlep", true, 1).ask());
        f.asked("/helpx", 2);
        assertFalse(f.waiting("/helpx", 2));
        assertTrue(f.answered(new String[] {"/help"}, "/helpx", true, 3).results().isEmpty());
        assertEquals("/", f.answered(NONE, "/helpx", true, 4).ask());
    }

    @Test
    void minecraftHandlesTheRest() {
        f.asked("/ga", 0);
        assertNull(f.answered(new String[] {"/gamemode"}, "/ga", true, 1));
        f.asked("hallo", 2);
        assertNull(f.answered(NONE, "hallo", true, 3)); // chat text
        f.asked("/gamemdoe", 4);
        assertNull(f.answered(NONE, "/gamemdoe", false, 5)); // switched off
        for (String t : new String[] {"/", "/g", "/give @e[r=1 x", "/say \"ab", "/give "}) {
            assertNull(FuzzyCompletion.word(t));
        }
    }

    @Test
    void serverThatNeverAnswers() {
        f.asked("/hlep", 0);
        f.answered(NONE, "/hlep", true, 1);
        assertFalse(f.waiting("/hlep", 20_000));
    }
}
