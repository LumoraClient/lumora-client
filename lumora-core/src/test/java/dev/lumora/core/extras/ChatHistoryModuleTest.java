package dev.lumora.core.extras;

import dev.lumora.api.config.ButtonSetting;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The saved chat history in the whole client: files on the disk and what is back after a restart. */
class ChatHistoryModuleTest {
    @TempDir
    Path dir;
    private ChatFixture f;

    @BeforeEach
    void start() {
        f = new ChatFixture(dir);
        f.chat.timestamps.set(false);
    }

    @AfterEach
    void stop() {
        f.close();
    }

    private void restart() {
        f.close();
        f = new ChatFixture(dir);
        f.chat.timestamps.set(true);
    }

    private List<Path> files() throws IOException {
        Path root = dir.resolve("lumora/chat-history");
        if (!Files.exists(root)) {
            return List.of();
        }
        try (var s = Files.walk(root)) {
            return s.filter(Files::isRegularFile).toList();
        }
    }

    @Test
    void theChatIsBackAfterARestart() throws IOException {
        f.join("Play.Example.net:25565");
        f.say("<Steve> hi");
        f.say("vote");
        f.say("vote");
        restart();
        assertEquals(1, files().size());
        assertEquals("play.example.net.jsonl", files().get(0).getFileName().toString());

        f.chat.brackets.set("round");
        f.later(3600);
        f.join("play.example.net");
        f.await(() -> f.stored().size() == 3);
        assertEquals(List.of("(18:05) <Steve> hi", "(18:05) vote (2)", "---"), f.stored(), "looks like the settings are now");
        assertEquals("04.03.2026 19:05", f.chat.windows.store().all().get(2).clean(), "date and time of the new session");
        assertEquals("Steve", f.chat.windows.store().all().get(0).sender());
        assertEquals("(19:05) vote", f.say("vote"), "a new session counts from one");
        assertEquals(4, f.stored().size());
    }

    @Test
    void messagesOfAnotherVersionComeBackAsPlainText() {
        f.join("a");
        f.say("hello");
        restart();
        f.text.readsJson = false;
        f.join("a");
        f.await(() -> f.stored().size() == 2);
        assertEquals("[18:05] hello", f.stored().get(0));
    }

    @Test
    void worldsAreKeptApart() throws IOException {
        f.joinWorld("New World");
        f.say("in the first");
        f.leave();
        f.later(60);
        f.joinWorld("New World (1)");
        f.await(() -> f.stored().isEmpty());
        f.say("in the second");
        f.leave();
        f.later(60);
        f.joinWorld("New World");
        f.await(() -> f.stored().equals(List.of("in the first", "---")));
        assertEquals(2, files().size());
    }

    @Test
    void reconnectingAtOnceIsTheSameSession() {
        f.join("a");
        f.say("one");
        f.leave();
        assertEquals(1, f.minecraft.size(), "the chat stays when leaving");
        f.later(5);
        f.join("a");
        f.await(() -> true);
        f.say("two");
        assertEquals(List.of("one", "two"), f.stored());
    }

    @Test
    void emptiedOnLeavingAndBackOnTheNextVisit() {
        f.chat.keepOnLeave.set(false);
        f.join("a");
        f.say("one");
        f.leave();
        assertEquals(List.of(), f.lines());
        assertEquals(List.of(), f.stored());
        f.later(60);
        f.join("a");
        f.await(() -> f.stored().equals(List.of("one", "---")));
    }

    @Test
    void clearedWithF3AndD() {
        f.join("a");
        f.say("one");
        assertFalse(ChatModule.chatCleared(false), "Minecraft clears its list too");
        f.minecraft.clear();
        assertEquals(List.of(), f.stored());
        assertEquals("one", f.say("one"), "not (2): the line is gone");
        restart();
        f.join("a");
        f.await(() -> f.stored().size() == 2);
        assertEquals("[18:05] one", f.stored().get(0), "only what came after it");
    }

    @Test
    void savingOffWritesNothing() throws IOException {
        f.chat.saveHistory.set(false);
        f.join("a");
        f.say("one");
        f.close();
        assertEquals(List.of(), files());
    }

    @Test
    void deletingNeedsASecondClick() throws IOException {
        ButtonSetting delete = f.button("history_delete");
        delete.press();
        assertEquals("lumora.extras.chat.history_delete.confirm", delete.labelKey());
        delete.press();
        assertEquals("lumora.extras.chat.history_delete.none", delete.labelKey(), "not on a server");

        f.join("b");
        f.say("on b");
        f.leave();
        f.later(60);
        f.join("a");
        f.say("on a");
        f.await(() -> filesNow() == 2);
        for (int i = 0; i < 41; i++) {
            f.core.tick();
        }
        assertEquals("lumora.extras.chat.history_delete.button", delete.labelKey(), "the button asks again");
        delete.press();
        assertEquals(2, files().size(), "the first click deletes nothing");
        delete.press();
        assertEquals("lumora.extras.chat.history_delete.done", delete.labelKey());
        f.await(() -> filesNow() == 1);
        assertTrue(files().get(0).getFileName().toString().startsWith("b"), "only this server");

        ButtonSetting all = f.button("history_delete_all");
        all.press();
        assertEquals("lumora.extras.chat.history_delete.confirm", all.labelKey());
        f.button("history_delete").press();
        assertEquals(1, files().size(), "a click on the other button confirms nothing");
        all.press();
        f.await(() -> filesNow() == 0);
        assertEquals(List.of("on a"), f.stored(), "what was just written stays on the screen");
    }

    private int filesNow() {
        try {
            return files().size();
        } catch (IOException | java.io.UncheckedIOException e) {
            return -1; // changed while looking
        }
    }

    @Test
    void theModuleSwitchedOnWhilePlaying() {
        f.join("a");
        f.say("one");
        assertTrue(f.core.addonManager().setWanted("lumora-chat", false).isEmpty());
        f.say("while off");
        f.later(60);
        assertTrue(f.core.addonManager().setWanted("lumora-chat", true).isEmpty());
        f.await(() -> f.stored().equals(List.of("one", "---")));
        f.say("two");
        assertEquals(List.of("one", "---", "two"), f.stored());
    }
}
