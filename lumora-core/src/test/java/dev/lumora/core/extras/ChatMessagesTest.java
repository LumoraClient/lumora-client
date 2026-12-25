package dev.lumora.core.extras;

import dev.lumora.core.chat.ChatPiece;
import dev.lumora.core.chat.windows.ChatEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What happens to a message on its way into the chat: counter, timestamp, empty messages. It is 18:05:09. */
class ChatMessagesTest {
    @TempDir
    Path dir;
    private ChatFixture f;

    @BeforeEach
    void start() {
        f = new ChatFixture(dir);
    }

    @AfterEach
    void stop() {
        f.close();
    }

    private void plain() {
        f.chat.timestamps.set(false);
    }

    @Test
    void repeatsBecomeOneLineWithACounter() {
        assertEquals("[18:05] Hello", f.say("Hello"));
        assertEquals("[18:05] Hello (2)", f.say("Hello"));
        assertEquals("[18:05] Hello (3)", f.say("Hello"));
        assertEquals(List.of("[18:05] Hello (3)"), f.lines());
        assertEquals(f.lines(), f.stored(), "the same in Lumora's windows");
        assertEquals("Hello", f.chat.windows.store().all().get(0).clean(), "copied without time and counter");
        assertFalse(f.redraw, "Lumora draws the chat: Minecraft does not have to wrap its lines again");
        f.chat.windowsOn.set(false);
        f.say("Hello");
        assertTrue(f.redraw);
    }

    @Test
    void onlyDirectRepeatsByDefault() {
        plain();
        f.say("Vote now");
        f.say("Hi");
        f.say("Vote now");
        assertEquals(List.of("Vote now", "Hi", "Vote now"), f.lines());
        f.chat.stackConsecutive.set(false);
        f.say("Hi");
        assertEquals(List.of("Vote now", "Vote now", "Hi (2)"), f.lines(), "the newest place, with others in between");
        f.say("Vote now");
        assertEquals(List.of("Vote now", "Hi (2)", "Vote now (2)"), f.lines());
        assertEquals(f.lines(), f.stored());
    }

    @Test
    void theTimeSpanCanBeUpToTwoMinutes() {
        plain();
        f.say("tick");
        f.later(61);
        assertEquals("tick", f.say("tick"), "a minute by default");
        f.chat.stackSeconds.set(120);
        f.later(120);
        assertEquals("tick (2)", f.say("tick"));
        f.later(121);
        assertEquals("tick", f.say("tick"));
        f.chat.stackSeconds.set(500);
        assertEquals(120, f.chat.stackSeconds.get());
        f.chat.stackSeconds.set(5);
        f.later(6);
        assertEquals("tick", f.say("tick"));
    }

    @Test
    void formatAndColorOfTheCounter() {
        plain();
        f.chat.stackFormat.set("square_x");
        f.chat.stackColor.set(0xFF123456);
        f.say("GG");
        assertEquals("GG [x2]", f.say("GG"));
        assertEquals(List.of(new ChatPiece(" [x2]", 0x123456)), f.minecraft.get(0).after);
        assertEquals(10, f.chat.stackFormat.options().size());
    }

    @Test
    void countingCanBeSwitchedOff() {
        plain();
        f.chat.stack.set(false);
        f.say("GG");
        f.say("GG");
        assertEquals(List.of("GG", "GG"), f.lines());
        f.chat.stack.set(true);
        assertEquals("GG", f.say("GG"), "starts with the next message");
        assertEquals("GG (2)", f.say("GG"));
    }

    @Test
    void emptyMessagesAreLeftOut() {
        plain();
        for (String empty : List.of("", "   ", "§r", "\u200B")) {
            f.say(empty);
        }
        f.say("text");
        assertEquals(List.of("text"), f.lines());
        assertEquals(List.of("text"), f.stored());
        f.chat.hideBlank.set(false);
        f.say("");
        f.say("");
        assertEquals(List.of("text", "", ""), f.lines(), "never counted");
    }

    @Test
    void timestampsInAllForms() {
        assertEquals("[18:05] a", f.say("a"));
        f.chat.seconds.set(true);
        assertEquals("[18:05:09] b", f.say("b"));
        f.chat.format.set("12h");
        assertEquals("[6:05:09 PM] c", f.say("c"));
        f.chat.seconds.set(false);
        f.chat.brackets.set("round");
        assertEquals("(6:05 PM) d", f.say("d"));
        f.chat.brackets.set("none");
        assertEquals("6:05 PM e", f.say("e"));
        f.chat.brackets.set("custom");
        f.chat.bracketOpen.set("»");
        f.chat.bracketClose.set(" |");
        f.chat.timestampColor.set(0xFF111111);
        f.chat.bracketColor.set(0xFF222222);
        assertEquals("»6:05 PM | f", f.say("f"));
        assertEquals(List.of(new ChatPiece("»", 0x222222), new ChatPiece("6:05 PM", 0x111111), new ChatPiece(" | ", 0x222222)),
                f.minecraft.get(5).before);
        f.chat.timestamps.set(false);
        assertEquals("g", f.say("g"));
    }

    @Test
    void timesOnlyUnderTheMouse() {
        f.chat.timestampMode.set("hover");
        assertEquals("a", f.say("a"));
        ChatEntry a = f.chat.windows.store().all().get(0);
        f.later(120);
        assertEquals("18:05", f.chat.hoverTime(a), "when it came in, not now");
        f.later(24 * 3600);
        assertEquals("04.03.2026 18:05", f.chat.hoverTime(a), "with the date when it was another day");
        f.chat.timestampMode.set("always");
        assertNull(f.chat.hoverTime(a), "the message shows it itself");
        f.chat.onlyChange.set(true);
        assertTrue(f.chat.hoverTime(a) != null, "may be missing in the message");
        f.chat.timestamps.set(false);
        assertNull(f.chat.hoverTime(a));
        f.chat.timestamps.set(true);
        assertNull(f.chat.hoverTime(ChatEntry.session(1, null, "x", 0)));
    }

    @Test
    void timesOnlyWhenTheyChange() {
        f.chat.onlyChange.set(true);
        assertEquals("[18:05] a", f.say("a"));
        assertEquals("b", f.say("b"));
        f.later(60);
        assertEquals("[18:06] c", f.say("c"));
        assertEquals("d", f.say("d"));
    }

    @Test
    void aRepeatTakesOverTheTimeOfItsLine() {
        f.chat.onlyChange.set(true);
        f.say("a");
        assertEquals("[18:05] a (2)", f.say("a"), "the line with the time was replaced");
        assertEquals("b", f.say("b"));
        assertEquals("b (2)", f.say("b"), "the time is still above it");
        f.later(51);
        assertEquals("[18:06] b (3)", f.say("b"));
        assertEquals("c", f.say("c"));
        assertEquals(List.of("[18:05] a (2)", "[18:06] b (3)", "c"), f.lines());
    }

    @Test
    void aRepeatFromFurtherUpKnowsTheTimeAboveItsNewPlace() {
        f.chat.onlyChange.set(true);
        f.chat.stackConsecutive.set(false);
        f.say("vote");
        f.later(51);
        assertEquals("[18:06] hi", f.say("hi"));
        assertEquals("vote (2)", f.say("vote"), "18:06 is right above it");
        assertEquals("vote (3)", f.say("vote"), "and still is");
        assertEquals(List.of("[18:06] hi", "vote (3)"), f.lines());
    }

    @Test
    void theOwnNameSoundsOncePerLine() {
        f.say("<Steve> hey Alex");
        assertEquals(List.of("mention"), f.game.sounds);
        f.say("<Steve> hey Alex");
        assertEquals(1, f.game.sounds.size(), "a repeat is no new mention");
    }

    @Test
    void moduleOffLeavesMessagesAlone() {
        assertTrue(f.core.addonManager().setWanted("lumora-chat", false).isEmpty());
        assertEquals("a", f.say("a"));
        assertEquals("a", f.say("a"));
        assertEquals("", f.say(""));
        assertEquals(3, f.minecraft.size(), "empty ones too");
        assertNull(ChatModule.incoming(null, null, null));
        Object raw = new Object();
        f.game.text = null;
        assertSame(raw, ChatModule.incoming(raw, "x", null), "a version without chat text");
    }

    @Test
    void theWholeListGoesToMinecraftWhenItDrawsTheChat() {
        plain();
        f.say("a");
        f.say("b");
        assertNull(f.game.setChat);
        assertEquals(100, ChatModule.history(100), "Lumora has the long list");
        f.chat.windowsOn.set(false);
        assertEquals(List.copyOf(f.minecraft), f.game.setChat, "the same objects, so later repeats still find their line");
        assertEquals(2048, ChatModule.history(100));
        assertEquals("b (2)", f.say("b"));
        assertEquals(List.of("a", "b (2)"), f.lines());
    }

    @Test
    void minecraftsOwnChatHasTimeAndMenuToo() {
        f.chat.windowsOn.set(false);
        f.chat.brackets.set("round");
        f.say("<Steve> hi");
        var shown = f.minecraft.get(0);
        assertEquals("(18:05) <Steve> hi", shown.toString());
        var line = new GameExtras.ChatMessage(shown.toString(), List.of(), List.of(), List.of(), 0, 0, shown);
        List<ChatOverlay.Item> items = f.chat.overlay.items(f.game, line);
        assertEquals(3, items.size(), "copy, name and reply, whatever the timestamp looks like");
        items.get(0).action().run();
        assertEquals("<Steve> hi", f.platform.clipboard);
        items.get(1).action().run();
        assertEquals("Steve", f.platform.clipboard);
    }
}
