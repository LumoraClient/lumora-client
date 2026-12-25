package dev.lumora.core.chat;

import com.google.gson.JsonObject;
import dev.lumora.api.addon.AddonState;
import dev.lumora.core.CoreLogger;
import dev.lumora.core.FakePlatform;
import dev.lumora.core.LumoraCore;
import dev.lumora.core.extras.ChatModule;
import dev.lumora.core.io.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The settings of the old module "Emoji Chat" move into the chat module. */
class ChatMigrationTest {
    @TempDir
    Path dir;
    private Path states;
    private Path settings;
    private Path chat;
    private Path emoji;
    private CoreLogger log;

    @BeforeEach
    void folders() throws IOException {
        Path lumora = dir.resolve("lumora");
        states = lumora.resolve("addons.json");
        settings = lumora.resolve("addons");
        chat = settings.resolve("lumora-chat.json");
        emoji = settings.resolve("lumora-emojichat.json");
        Files.createDirectories(settings);
        log = new FakePlatform(dir).logger();
    }

    private void run() {
        ChatMigration.run(states, settings, log);
    }

    private static JsonObject read(Path file) throws IOException {
        return (JsonObject) Json.parse(Files.readString(file));
    }

    private String value(String key) throws IOException {
        JsonObject o = read(chat);
        return o.has(key) ? o.get(key).getAsString() : null;
    }

    @Test
    void oldSettingsAreCopiedOnce() throws IOException {
        String old = "{\"columns\": \"12\", \"inline\": \"false\", \"recent\": \"joy,smile\"}";
        Files.writeString(emoji, old);
        Files.writeString(chat, "{\"width\": \"400\", \"emoji_inline\": \"true\"}");
        run();
        assertEquals("12", value("emoji_columns"));
        assertEquals("joy,smile", value("emoji_recent"));
        assertEquals("true", value("emoji_inline"), "a setting the chat already has is not overwritten");
        assertEquals("400", value("width"), "the chat's own settings stay");
        assertEquals(old, Files.readString(emoji), "the old file stays for an older build");

        Files.writeString(emoji, "{\"columns\": \"6\", \"button\": \"false\"}");
        String after = Files.readString(chat);
        run();
        assertEquals(after, Files.readString(chat), "only once");
    }

    @Test
    void secondsAreASettingOfTheirOwnNow() throws IOException {
        Files.writeString(chat, "{\"format\": \"24h_seconds\"}");
        run();
        assertEquals("24h", value("format"));
        assertEquals("true", value("seconds"));

        Files.writeString(chat, "{\"format\": \"12h\"}");
        run();
        assertEquals("12h", value("format"));
        assertNull(value("seconds"));
    }

    @Test
    void anEmojiModuleThatWasOffStaysOff() throws IOException {
        Files.writeString(states, "{\"disabled\": [\"lumora-emojichat\"], \"seen\": []}");
        run();
        assertEquals("false", value("emoji"));
        assertNull(value("windows"), "the rest of the chat is not touched");
    }

    @Test
    void bothOffLeavesTheChatModuleOff() throws IOException {
        String off = "{\"disabled\":[\"lumora-chat\",\"lumora-emojichat\"],\"seen\":[]}";
        Files.writeString(states, off);
        run();
        assertEquals(off, Files.readString(states));
        assertEquals("false", value("emoji"));
    }

    @Test
    void onlyTheEmojisWereOnSoNothingElseOfTheChatStarts() throws IOException {
        Files.writeString(states, "{\"disabled\": [\"lumora-chat\", \"lumora-crosshair\"], \"seen\": [\"lumora-crosshair\"]}");
        FakePlatform p = new FakePlatform(dir);
        LumoraCore core = new LumoraCore(p);
        core.loadAddons(List.of());
        try {
            assertEquals(AddonState.ENABLED, core.addonManager().record("lumora-chat").orElseThrow().state());
            assertTrue(core.addonManager().record("lumora-crosshair").orElseThrow().state() != AddonState.ENABLED, "the others stay off");
            var s = core.addonManager().record("lumora-chat").orElseThrow().configuration().settings();
            assertEquals(true, s.get("emoji").orElseThrow().get());
            for (String part : List.of("timestamps", "stack", "hide_blank", "windows", "menu", "save_history", "link_preview", "shift_enter",
                    "long_commands", "fuzzy_commands", "mention_sound", "session_line", "click_info", "resize", "custom_size", "autotext")) {
                assertEquals(false, s.get(part).orElseThrow().get(), part);
            }
            assertFalse(ChatModule.hidden(""), "empty messages stay");
            assertFalse(ChatModule.drawsChat(), "Minecraft draws its chat as before");
            assertEquals(-1, ChatModule.width());
        } finally {
            core.stopping();
        }
        assertFalse(Files.readString(states).contains("lumora-chat"));
        assertTrue(Files.readString(states).contains("lumora-crosshair"));
    }

    @Test
    void aNewInstallationStartsWithTheDefaults() throws IOException {
        run();
        assertEquals(1, read(chat).entrySet().size(), "only the note that it is done");
        assertNull(value("emoji"));
    }

    @Test
    void brokenFilesDoNoHarm() throws IOException {
        Files.writeString(chat, "{\"width\": ");
        Files.writeString(emoji, "{\"columns\": \"12\"}");
        run();
        assertEquals("{\"width\": ", Files.readString(chat), "left for the module, which makes a backup");

        Files.delete(chat);
        Files.writeString(emoji, "not json {{{");
        Files.writeString(states, "[1, 2");
        run();
        assertNull(value("emoji_columns"));
        assertNull(value("emoji"));
    }
}
