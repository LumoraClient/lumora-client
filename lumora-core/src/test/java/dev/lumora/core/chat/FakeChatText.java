package dev.lumora.core.chat;

import com.google.gson.JsonObject;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.chat.text.ClickInfo;
import dev.lumora.core.chat.windows.ChatText;
import dev.lumora.core.io.Json;

import java.util.ArrayList;
import java.util.List;

/** Minecraft's chat text for tests: a {@link Message} is a string with the pieces Lumora put around it, 6 px per character. */
public final class FakeChatText implements ChatText {
    /** Like a Minecraft component: compared by identity, never changed. */
    public static final class Message {
        public final List<ChatPiece> before;
        public final Message inner;
        public final String own;
        public final List<ChatPiece> after;

        public Message(String own) {
            this(List.of(), null, own, List.of());
        }

        Message(List<ChatPiece> before, Message inner, String own, List<ChatPiece> after) {
            this.before = before;
            this.inner = inner;
            this.own = own;
            this.after = after;
        }

        @Override
        public String toString() {
            return ChatPiece.plain(before) + (inner == null ? own : inner.toString()) + ChatPiece.plain(after);
        }
    }

    /** False: this "version" cannot read the JSON of saved messages. */
    public volatile boolean readsJson = true;
    /** Calls of {@link #wrap}. */
    public int wraps;
    public final List<String> drawn = new ArrayList<>();
    /** The click of every text, null for none. */
    public ClickInfo click;

    @Override
    public List<Object> wrap(Object message, int width) {
        wraps++;
        String s = message.toString();
        int per = Math.max(1, width / 6);
        List<Object> out = new ArrayList<>();
        for (int i = 0; i < s.length(); i += per) {
            out.add(s.substring(i, Math.min(s.length(), i + per)));
        }
        return out;
    }

    @Override
    public void draw(HudGraphics g, Object line, int x, int y, int color, boolean shadow) {
        drawn.add(line.toString());
    }

    @Override
    public Object styleAt(Object line, int x) {
        return x >= 0 && x < line.toString().length() * 6 ? "style" : null;
    }

    @Override
    public void hover(HudGraphics g, Object style, int mouseX, int mouseY) {
    }

    @Override
    public boolean click(Object style, boolean shift) {
        return true;
    }

    @Override
    public ClickInfo clickInfo(Object style) {
        return click;
    }

    @Override
    public String plain(Object line) {
        return line.toString();
    }

    @Override
    public Object join(List<ChatPiece> before, Object message, List<ChatPiece> after) {
        return new Message(before, (Message) message, "", after);
    }

    @Override
    public Object decorate(Object message) {
        return message.toString().contains(":smile:") ? new Message(message.toString().replace(":smile:", "\uE000")) : message;
    }

    @Override
    public String toJson(Object message) {
        JsonObject o = new JsonObject();
        o.addProperty("text", message.toString());
        return o.toString();
    }

    @Override
    public Object fromJson(String json) {
        return readsJson ? new Message(((JsonObject) Json.parse(json)).get("text").getAsString()) : null;
    }

    @Override
    public Object head(String name) {
        return null;
    }

    @Override
    public void drawHead(HudGraphics g, Object head, int x, int y, int size) {
    }

    @Override
    public Options options() {
        return new Options(1, 0, 1, 0.5, 300, 90, 45, false);
    }

    @Override
    public Parts parts(Object message) {
        return new Parts(message.toString(), List.of(), List.of(), List.of());
    }
}
