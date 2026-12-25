package dev.lumora.core.chat;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.lumora.core.CoreLogger;
import dev.lumora.core.chat.emoji.EmojiChat;
import dev.lumora.core.io.AtomicFiles;
import dev.lumora.core.io.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Runs once before the modules are loaded: the emoji chat was a module of its own until 0.4.4 and is part of the chat
 * module now, so its settings move there. Its old file stays (going back to an older build keeps working).
 */
public final class ChatMigration {
    static final String CHAT = "lumora-chat";
    static final String DONE = "emoji_migrated";
    /** Everything of the chat module that changes the chat, for players who only had the emoji module on. */
    private static final String[] CHAT_PARTS = {"timestamps", "stack", "hide_blank", "windows", "menu", "resize", "click_info",
            "link_preview", "shift_enter", "long_commands", "fuzzy_commands", "save_history", "session_line", "keep_on_leave",
            "mention_sound", "custom_size", "autotext"};
    /** What looks like Minecraft's own chat, for the same players. */
    private static final Map<String, String> MINECRAFT_LOOK = Map.of("background", "true", "background_opacity", "50", "text_shadow", "true",
            "fade", "true", "fade_seconds", "10", "history", "128");

    private ChatMigration() {
    }

    /**
     * @param states   {@code addons.json}: which modules are switched off
     * @param settings folder with one settings file per module
     */
    public static void run(Path states, Path settings, CoreLogger log) {
        Path chatFile = settings.resolve(CHAT + ".json");
        try {
            JsonObject chat = read(chatFile);
            if (chat == null && Files.exists(chatFile)) {
                return; // broken: the module makes a backup and starts with the defaults
            }
            if (chat == null) {
                chat = new JsonObject();
            }
            if (chat.has(DONE)) {
                return;
            }
            JsonObject emoji = read(settings.resolve(EmojiChat.OLD_ID + ".json"));
            if (emoji != null) {
                for (Map.Entry<String, JsonElement> e : emoji.entrySet()) {
                    if (e.getValue() instanceof JsonPrimitive && !chat.has("emoji_" + e.getKey())) {
                        chat.add("emoji_" + e.getKey(), e.getValue());
                    }
                }
            }
            // the seconds are a switch of their own now
            if (chat.get("format") instanceof JsonPrimitive f && f.getAsString().equals("24h_seconds")) {
                chat.addProperty("format", "24h");
                chat.addProperty("seconds", "true");
            }
            JsonObject state = read(states);
            boolean enable = false;
            if (state != null && state.get("disabled") instanceof JsonArray disabled) {
                boolean chatOff = contains(disabled, CHAT);
                boolean emojiOff = contains(disabled, EmojiChat.OLD_ID);
                if (emojiOff) {
                    chat.addProperty("emoji", "false");
                } else if (chatOff) {
                    // only the emojis were on: the chat module goes on with nothing but them
                    for (String part : CHAT_PARTS) {
                        chat.addProperty(part, "false");
                    }
                    MINECRAFT_LOOK.forEach(chat::addProperty);
                    JsonArray rest = new JsonArray();
                    for (JsonElement e : disabled) {
                        if (!CHAT.equals(e.getAsString())) {
                            rest.add(e);
                        }
                    }
                    state.add("disabled", rest);
                    enable = true;
                }
            }
            chat.addProperty(DONE, "1");
            AtomicFiles.write(chatFile, new GsonBuilder().setPrettyPrinting().create().toJson(chat));
            if (enable) {
                AtomicFiles.write(states, state.toString()); // last: never the chat module on without the settings above
            }
        } catch (IOException | RuntimeException e) {
            log.warn("The settings of the emoji chat could not be moved to the chat module", e);
        }
    }

    private static boolean contains(JsonArray a, String id) {
        for (JsonElement e : a) {
            if (id.equals(e.getAsString())) {
                return true;
            }
        }
        return false;
    }

    /** The object in the file, or null if there is none or it is broken. */
    private static JsonObject read(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            return Json.parse(Files.readString(file, StandardCharsets.UTF_8)) instanceof JsonObject o ? o : null;
        } catch (RuntimeException broken) {
            return null;
        }
    }
}
