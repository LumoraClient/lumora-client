package dev.lumora.core.extras;

import dev.lumora.api.input.Keys;
import dev.lumora.core.FakeGraphics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Typing in the open chat: long commands and Shift + Enter. */
class ChatInputTest {
    @TempDir
    Path dir;
    private ChatFixture f;

    @BeforeEach
    void start() {
        f = new ChatFixture(dir);
        f.game.commandLength = 1000;
        f.join("a");
    }

    @AfterEach
    void stop() {
        f.close();
    }

    /** What Minecraft sends for a text: spaces tidied up, 256 characters. */
    private static String minecraft(String typed) {
        String s = typed.strip().replaceAll("\\s+", " ");
        return s.substring(0, Math.min(256, s.length()));
    }

    private static String sent(String typed) {
        return ChatModule.sentText(typed, minecraft(typed));
    }

    @Test
    void onlyCommandsMayBeLonger() {
        assertEquals(1000, ChatModule.sendLimit("/give @s", 256));
        assertEquals(1000, ChatModule.sendLimit("  /give @s", 256), "Minecraft drops the spaces in front");
        assertEquals(256, ChatModule.sendLimit("hello /give", 256));
        assertEquals(256, ChatModule.sendLimit("", 256));
        assertEquals(256, ChatModule.sendLimit(null, 256));
        f.game.commandLength = 100;
        assertEquals(256, ChatModule.sendLimit("/give", 256), "never less than Minecraft");

        f.leave();
        f.joinWorld("World");
        assertEquals(32500, ChatModule.sendLimit("/give @s", 256));
        assertEquals(256, ChatModule.sendLimit("hello", 256));
        f.chat.longCommands.set(false);
        assertEquals(256, ChatModule.sendLimit("/give @s", 256));
    }

    @Test
    void whatIsSent() {
        String command = "/tellraw @a " + "x".repeat(600);
        assertEquals(command, sent(command));
        assertEquals(command, sent("  " + command + "  "));
        assertEquals("/say a b", sent("/say   a    b"), "short ones as Minecraft sends them");
        assertEquals(1000, sent("/give " + "x".repeat(2000)).length(), "a longer one would disconnect the player");
        String text = "x".repeat(600);
        assertEquals(minecraft(text), sent(text), "ordinary messages keep Minecraft's limit");
        f.chat.longCommands.set(false);
        assertEquals(minecraft(command), sent(command));
        f.chat.longCommands.set(true);
        f.core.addonManager().setWanted("lumora-chat", false);
        assertEquals(minecraft(command), sent(command), "module off");
        assertEquals(256, ChatModule.sendLimit(command, 256));
    }

    @Test
    void messagesToOtherPlayersStayShort() {
        for (String c : new String[] {"/say hi", "/msg Steve hi", "/minecraft:tell Steve hi", "/W Steve", "/execute as @a run say hi", "/tm hi"}) {
            assertEquals(256, ChatModule.sendLimit(c, 256), c);
        }
        for (String c : new String[] {"/sayings", "/message Steve", "/give @s stone say", "/tellraw @a \"hi\""}) {
            assertEquals(1000, ChatModule.sendLimit(c, 256), c);
        }
        assertEquals(1000, ChatModule.fieldLimit(256));
    }

    @Test
    void theTextFieldFollowsWhatIsTyped() {
        f.game.open = new GameExtras.ChatInput("/give", 5);
        ChatModule.renderChatScreen(new FakeGraphics(), 0, 0);
        assertEquals(1000, f.game.inputLimit);
        f.game.open = new GameExtras.ChatInput("hello", 5);
        ChatModule.renderChatScreen(new FakeGraphics(), 0, 0);
        assertEquals(1000, f.game.inputLimit, "room for a long command from the list of sent ones");
        f.game.open = new GameExtras.ChatInput("h".repeat(256), 5);
        ChatModule.renderChatScreen(new FakeGraphics(), 0, 0);
        assertEquals(256, f.game.inputLimit, "but a message ends where Minecraft ends it");
        f.game.open = new GameExtras.ChatInput("", 0);
        ChatModule.renderChatScreen(new FakeGraphics(), 0, 0);
        assertEquals(1000, f.game.inputLimit, "room for a long command from the clipboard");
    }

    @Test
    void shiftAndEnterSendsAndStays() {
        assertFalse(ChatModule.screenKey(Keys.ENTER), "Enter alone is Minecraft's");
        f.platform.down.add(Keys.LEFT_SHIFT);
        assertFalse(ChatModule.screenKey(Keys.ENTER), "no open chat");
        f.game.open = new GameExtras.ChatInput("hi", 2);
        assertTrue(ChatModule.screenKey(Keys.ENTER));
        assertEquals(1, f.game.submitted);
        f.platform.down.clear();
        f.platform.down.add(Keys.RIGHT_SHIFT);
        assertTrue(ChatModule.screenKey(335), "the Enter key of the number pad");
        assertFalse(ChatModule.screenKey(Keys.TAB));
        f.chat.shiftEnter.set(false);
        assertFalse(ChatModule.screenKey(Keys.ENTER));
        assertEquals(2, f.game.submitted);
    }

    @Test
    void fuzzyCommandsHaveASwitch() {
        assertTrue(ChatModule.fuzzyCommands());
        f.chat.fuzzy.set(false);
        assertFalse(ChatModule.fuzzyCommands());
        f.chat.fuzzy.set(true);
        f.core.addonManager().setWanted("lumora-chat", false);
        assertFalse(ChatModule.fuzzyCommands());
    }
}
