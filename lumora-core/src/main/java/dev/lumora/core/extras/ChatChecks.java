package dev.lumora.core.extras;

import dev.lumora.api.input.Keys;
import dev.lumora.core.chat.ChatApi;
import dev.lumora.core.chat.autotext.AutoText;
import dev.lumora.core.chat.autotext.AutoTexts;
import dev.lumora.core.chat.preview.LinkPreviews;
import dev.lumora.core.chat.windows.ChatEntry;
import dev.lumora.core.chat.windows.ChatText;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Smoke test of the chat module that is the same in every Minecraft version: counted repeats, empty messages, the saved
 * history after joining again, the cards for clicks and pictures, loose command suggestions, long commands, sending with
 * shift + enter, the chat drawn by Minecraft itself and AutoText. Needs an open singleplayer world.
 */
public final class ChatChecks {
    private static final String GREETING = "Hallo Freund";
    private static final String REPEATED = "Diese Nachricht kommt dreimal";
    private static final String COMMAND = "Klick mich: Befehl wird vorher angezeigt";
    private static final String PICTURE = "Bild ansehen: lumora-chat-check.png";
    private static File file;
    private static Runnable closeEditor;

    private ChatChecks() {
    }

    /**
     * One client tick of the check.
     *
     * @param tick     1, 2, 3, ...
     * @param add      adds a message object to Minecraft's chat like a message from the server
     * @param openFile a message with the text {@link #pictureText()} that opens the given file on a click
     * @return name of a screenshot to take now, "" for none, null when done (the caller closes the chat screen)
     */
    public static String tick(int tick, Consumer<Object> add, Function<File, Object> openFile, List<String> problems) {
        ChatModule m = ChatModule.active();
        GameExtras x = m == null ? null : m.extras();
        ChatText text = x == null ? null : x.chatText();
        if (text == null) {
            problems.add("chat checks: chat module off or no chat text");
            return null;
        }
        if (tick > 15 && tick < 45 && tick != 19) {
            // a message of the game may have moved the lines
            point(m, tick < 19 ? COMMAND : PICTURE, tick == 44 ? problems : new java.util.ArrayList<>());
        }
        switch (tick) {
            case 1 -> {
                m.chatWindows().clear();
                for (int i = 0; i < 3; i++) {
                    add.accept(plain(text, REPEATED));
                }
                add.accept(plain(text, ""));
                add.accept(plain(text, "   "));
                expect(problems, m.chatWindows().store().size() == 1, "repeats or empty messages: " + texts(m));
            }
            case 4 -> m.rejoin();
            case 12 -> {
                List<ChatEntry> all = m.chatWindows().store().all();
                expect(problems, all.stream().anyMatch(e -> e.clean().equals(REPEATED)), "saved history did not come back: " + texts(m));
                expect(problems, all.stream().anyMatch(ChatEntry::session), "no line for the new session: " + texts(m));
                Object command = text.fromJson("{\"text\":\"" + COMMAND + "\",\"color\":\"gold\","
                        + "\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/time query day\"},"
                        + "\"click_event\":{\"action\":\"run_command\",\"command\":\"/time query day\"}}");
                expect(problems, command != null, "message from JSON");
                expect(problems, command != null && text.toJson(command) != null, "message to JSON");
                if (command != null) {
                    add.accept(command);
                }
                file = picture(m, problems);
                if (file != null) {
                    add.accept(openFile.apply(file));
                }
                x.openChat("");
            }
            case 15 -> point(m, COMMAND, problems);
            case 18 -> {
                return "chat-action";
            }
            case 19 -> point(m, PICTURE, problems);
            case 45 -> {
                LinkPreviews.Preview p = file == null ? null : m.linkPreviews().screenshot(file.getPath());
                expect(problems, p != null && p.state() == LinkPreviews.State.READY, "no preview of the own screenshot: " + (p == null ? null : p.state()));
                return "chat-preview";
            }
            case 46 -> {
                ChatModule.pointAt(null);
                x.setChatInput("/triggre", 8); // a command every player may use
            }
            case 56 -> {
                return "chat-fuzzy";
            }
            case 57 -> x.setChatInput("/tellraw @s " + "x".repeat(400), 412);
            case 59 -> {
                GameExtras.ChatInput in = x.chatInput();
                expect(problems, in != null && in.text().length() == 412, "long command cut: " + (in == null ? null : in.text().length()));
                expect(problems, ChatModule.sentText("/tellraw @s " + "x".repeat(400), "/tellraw @s " + "x".repeat(88)).length() == 412, "long command not sent whole");
                x.setChatInput("Hallo", 5);
            }
            case 61 -> {
                boolean sent = x.submitChat();
                GameExtras.ChatInput in = x.chatInput();
                expect(problems, sent && in != null && in.text().isEmpty(), "shift + enter: " + sent + ", " + in);
            }
            case 70 -> {
                expect(problems, m.chatWindows().store().all().stream().anyMatch(e -> e.clean().endsWith("Hallo")), "sent message missing: " + texts(m));
                m.windowsOn.set(false);
            }
            case 73 -> {
                GameExtras.ChatView v = x.chatView();
                int line = -1;
                for (int i = 0; v != null && i < v.lines(); i++) {
                    GameExtras.ChatMessage c = x.chatMessage(i);
                    if (c != null && c.text().contains(COMMAND)) {
                        line = i;
                        break;
                    }
                }
                expect(problems, line >= 0, "Minecraft's own chat has no messages after switching the windows off");
                if (line >= 0) {
                    ChatModule.pointAt(new int[] {v.left() + (int) (80 * v.scale()), (int) (v.bottom() - (line - v.scroll() + 0.5) * v.rowHeight())});
                }
            }
            case 76 -> {
                return "chat-vanilla";
            }
            case 77 -> {
                ChatModule.pointAt(null);
                m.windowsOn.set(true);
                if (file != null && !file.delete()) {
                    file.deleteOnExit();
                }
                AutoTexts t = m.autoText().texts();
                t.put(new AutoText("spawn", "Spawn", "/spawn", false, List.of(Keys.G), true, ""));
                t.put(new AutoText("creative", "Kreativ", "/gamemode creative", false, List.of(Keys.LEFT_CONTROL, Keys.KP_0 + 1), true, ""));
                t.put(new AutoText("gg", "", GREETING, false, List.of(Keys.K), true, ""));
                t.put(new AutoText("party", "Party", "/party invite {name}", true, null, true, ""));
                t.put(new AutoText("hub", "Hub", "/hub", false, List.of(Keys.H), true, "play.example.net"));
                x.setChatInput("", 0);
                expect(problems, ChatApi.press("lumora-chat", "autotext") && ChatApi.panelOpen(), "AutoText list does not open");
            }
            case 81 -> {
                return "chat-autotext";
            }
            case 82 -> closeEditor = m.autoText().edit(m.autoText().texts().all().get(1));
            case 86 -> {
                return "chat-autotext-editor";
            }
            case 87 -> closeEditor.run();
            case 91 -> {
                expect(problems, x.chatInput() != null && ChatApi.panelOpen(), "AutoText list closed with its window");
                m.autoText().texts().run(m.autoText().texts().all().get(2), null);
            }
            case 101 -> {
                expect(problems, m.chatWindows().store().all().stream().anyMatch(e -> e.clean().endsWith(GREETING)), "AutoText not sent: " + texts(m));
                m.autoText().texts().all().forEach(a -> m.autoText().texts().remove(a.id()));
                return null;
            }
            default -> {
            }
        }
        return "";
    }

    private static Object plain(ChatText text, String s) {
        return text.join(List.of(new dev.lumora.core.chat.ChatPiece(s, 0xFFFFFF)), null, List.of());
    }

    /** Puts the mouse on the message with this text. */
    private static void point(ChatModule m, String text, List<String> problems) {
        int[] at = m.chatWindows().where(text);
        expect(problems, at != null, "message not on screen: " + text);
        ChatModule.pointAt(at);
    }

    private static File picture(ChatModule m, List<String> problems) {
        BufferedImage img = new BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 180; y++) {
            for (int px = 0; px < 320; px++) {
                img.setRGB(px, y, (px / 40 + y / 30) % 2 == 0 ? 0x2D7DD2 : 0xF2A541);
            }
        }
        try {
            Path dir = m.gameDir().resolve("screenshots");
            Files.createDirectories(dir);
            File f = dir.resolve("lumora-chat-check.png").toFile();
            ImageIO.write(img, "png", f);
            return f.getAbsoluteFile();
        } catch (IOException e) {
            problems.add("chat checks: picture not written: " + e);
            return null;
        }
    }

    /** Text for the message that opens the picture. */
    public static String pictureText() {
        return PICTURE;
    }

    private static List<String> texts(ChatModule m) {
        return m.chatWindows().store().all().stream().map(e -> (e.session() ? "--- " : "") + e.clean()).toList();
    }

    private static void expect(List<String> problems, boolean ok, String message) {
        if (!ok) {
            problems.add("chat checks: " + message);
        }
    }
}
