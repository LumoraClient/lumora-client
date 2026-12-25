package dev.lumora.client.diagnostics;

import dev.lumora.core.extras.ChatModule;
import dev.lumora.core.extras.GameExtras;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Smoke test of the chat module: a few messages (the newest from "Steve" with a link), the open chat, the message menu
 * by right-click, then a smaller chat without background and text shadow.
 */
final class ChatSmoke {
    private ChatSmoke() {
    }

    static void fill(Minecraft mc) {
        ChatComponent chat = mc.gui.hud.getChat();
        for (int i = 1; i <= 6; i++) {
            chat.addClientSystemMessage(Component.literal("Lumora Chat-Test, Zeile " + i));
        }
        chat.addClientSystemMessage(Component.literal("Eine lange Nachricht, damit sie umbricht: " + "abc ".repeat(30)));
        String own = mc.player == null ? "Steve" : mc.player.getGameProfile().name();
        windows(own);
        chat.addClientSystemMessage(Component.literal("[Lumora] Server-Ansage: Neustart in 5 Minuten"));
        chat.addClientSystemMessage(Component.literal("[Lumora] Abstimmung: /vote fuer Belohnungen"));
        chat.addClientSystemMessage(Component.literal("Spieler " + own + ": Hallo zusammen!"));
        chat.addClientSystemMessage(Component.literal("<").append(Component.literal("Steve").withStyle(s -> s.withInsertion("Steve")))
                .append(Component.literal("> Schau mal: https://lumora.dev/chat")));
        mc.gui.openChatScreen(ChatComponent.ChatMethod.MESSAGE);
    }

    /** Lumora chat windows: a player tab in the main chat and a window of its own for the "[Lumora]" messages. */
    private static void windows(String own) {
        dev.lumora.core.chat.windows.ChatWindows w = ChatModule.windows();
        if (w == null) {
            return;
        }
        dev.lumora.core.chat.windows.ChatLayout l = w.layout();
        l.reset();
        l.add(new dev.lumora.core.chat.windows.ChatTab(l.newTabId(), own,
                new dev.lumora.core.chat.windows.ChatRule(dev.lumora.core.chat.windows.ChatRule.Kind.PLAYER, own)), l.main(), 0, 0, 0, 0);
        dev.lumora.core.chat.windows.ChatTab server = new dev.lumora.core.chat.windows.ChatTab(l.newTabId(), "Lumora",
                new dev.lumora.core.chat.windows.ChatRule(dev.lumora.core.chat.windows.ChatRule.Kind.PREFIX, "[Lumora]"));
        server.keepInMain = false;
        server.highlight = true;
        l.add(server, null, 340, 40, 200, 70);
        l.main().select(l.mainTab());
    }

    /** The window for a new tab, with the suggestions of the newest message that has a sender. */
    static void wizard() {
        dev.lumora.core.chat.windows.ChatWindows w = ChatModule.windows();
        if (w == null) {
            return;
        }
        dev.lumora.core.chat.windows.ChatEntry from = null;
        for (dev.lumora.core.chat.windows.ChatEntry e : w.store().all()) {
            if (e.sender() != null) {
                from = e;
            }
        }
        w.newTab(from);
    }

    /** The chat windows draw the chat: two windows, the "[Lumora]" messages only in their own window. */
    static void windowsCheck(List<String> problems) {
        dev.lumora.core.chat.windows.ChatWindows w = ChatModule.windows();
        boolean draws = ChatModule.drawsChat();
        int windows = w == null ? 0 : w.layout().windows.size();
        long inMain = w == null ? 0 : w.store().all().stream().filter(e -> e.clean().startsWith("[Lumora]"))
                .filter(e -> w.layout().inMain(e, "")).count();
        long heads = w == null ? 0 : w.store().all().stream().filter(e -> e.head() != null).count();
        dev.lumora.client.LumoraClient.LOG.info("LUMORA_CHAT_WINDOWS draws={} windows={} messages={} lumoraInMain={} heads={}", draws, windows,
                w == null ? 0 : w.store().size(), inMain, heads);
        if (!draws || windows != 2) {
            problems.add("chat windows: not drawn by Lumora or the window is missing (" + draws + ", " + windows + ")");
        } else if (inMain != 0) {
            problems.add("chat windows: [Lumora] messages still in the main chat");
        } else if (heads == 0) {
            problems.add("chat windows: no head for the own message");
        }
    }

    /** Checks the chat window and the newest message, then right-clicks it (opens the menu). */
    static void check(Minecraft mc, List<String> problems) {
        GameExtras x = ApiSmoke.core().platform().extras();
        GameExtras.ChatView v = x.chatView();
        // newest lines first; a server message may arrive after the test messages
        GameExtras.ChatMessage m = null;
        GameExtras.ChatMessage wrapped = null;
        int line = -1;
        for (int i = 0; v != null && i < Math.min(v.lines(), 20); i++) {
            GameExtras.ChatMessage c = x.chatMessage(i);
            if (c != null && m == null && c.text().contains("lumora.dev")) {
                m = c;
                line = i;
            }
            if (c != null && wrapped == null && c.text().contains("Eine lange")) {
                wrapped = c;
            }
        }
        dev.lumora.client.LumoraClient.LOG.info("LUMORA_CHAT view={} newest={} wrapped={}", v, m, wrapped);
        if (v == null || m == null) {
            problems.add("chat: no view or message (" + v + ", " + m + ")");
            return;
        }
        if (!m.text().contains("lumora.dev") || !m.insertions().contains("Steve")) {
            problems.add("chat: newest message wrong: " + m);
        }
        if (wrapped == null || wrapped.lastLine() <= wrapped.firstLine()) {
            problems.add("chat: the long message is not one message over several lines: " + wrapped);
        }
        int y = (int) (v.bottom() - (line - v.scroll() + 0.5) * v.rowHeight());
        if (!ChatModule.chatClick(v.left() + 20, y, 1)) {
            problems.add("chat: right-click did not open the menu");
        }
    }

    static void look() {
        setting("custom_size", "true");
        setting("width", "220");
        setting("height_open", "100");
        setting("background", "false");
        setting("text_shadow", "false");
    }

    /** Emoji Chat (Lumora API 1.9): a message with codes, ":jo" typed (suggestions) and the emoji picker open. */
    static void emoji(Minecraft mc) {
        setting("custom_size", "false");
        setting("background", "true");
        setting("text_shadow", "true");
        mc.gui.hud.getChat().addClientSystemMessage(net.minecraft.network.chat.Component.literal("Emoji-Test :smile: :+1: :heart: :joy: um 12:30"));
        ApiSmoke.core().platform().extras().setChatInput("gg :jo", 6);
        dev.lumora.core.chat.ChatApi.press("lumora-chat", "emojis");
    }

    /** The codes became emoji glyphs (versions with custom fonts) or stayed text (1.8.9, 1.12.2); the picker is open. */
    static void emojiCheck(List<String> problems) {
        GameExtras x = ApiSmoke.core().platform().extras();
        GameExtras.ChatView v = x.chatView();
        String text = null;
        for (int i = 0; v != null && i < Math.min(v.lines(), 20) && text == null; i++) {
            GameExtras.ChatMessage c = x.chatMessage(i);
            if (c != null && c.text().contains("Emoji-Test")) {
                text = c.text();
            }
        }
        boolean glyph = text != null && text.indexOf(0xE002) >= 0;
        dev.lumora.client.LumoraClient.LOG.info("LUMORA_EMOJI glyphs={} panel={} message={}", glyph,
                dev.lumora.core.chat.ChatApi.panelOpen(), text == null ? null : dev.lumora.core.chat.ChatApi.restore(text));
        if (text == null) {
            problems.add("emoji: test message missing");
        } else if (true && !glyph) {
            problems.add("emoji: :smile: was not replaced: " + text);
        } else if (!true && !text.contains(":smile:")) {
            problems.add("emoji: the text should stay without custom fonts: " + text);
        }
        if (!dev.lumora.core.chat.ChatApi.panelOpen()) {
            problems.add("emoji: the picker did not open");
        }
        // the emoji button sits inside the input line: the text field ends before it (like LabyMod)
        int[] gui = x.guiSize();
        int width = Minecraft.getInstance().gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen s
                ? ((dev.lumora.client.mixin.ChatScreenAccessor) s).lumora$input().getWidth() : -1;
        dev.lumora.client.LumoraClient.LOG.info("LUMORA_CHAT_INPUT width={} gui={}", width, gui == null ? -1 : gui[0]);
        if (gui == null || width <= 0 || width > gui[0] - 4 - 12) {
            problems.add("chat input: the text field is not shorter by the buttons: " + width);
        }
    }

    static void reset(Minecraft mc) {
        dev.lumora.core.chat.windows.ChatWindows w = ChatModule.windows();
        if (w != null) {
            w.layout().reset();
            w.layout().save();
        }
        setting("custom_size", "false");
        setting("background", "true");
        setting("text_shadow", "true");
        mc.gui.setScreen(null);
    }

    private static void setting(String key, String value) {
        ApiSmoke.core().addonManager().record("lumora-chat").filter(r -> r.configuration() != null)
                .flatMap(r -> r.configuration().settings().get(key)).ifPresent(s -> s.decode(value));
    }
}
