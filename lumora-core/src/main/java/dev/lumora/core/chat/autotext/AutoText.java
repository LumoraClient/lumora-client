package dev.lumora.core.chat.autotext;

import dev.lumora.api.input.Keys;
import dev.lumora.core.chat.history.ChatHistory;

import java.util.Comparator;
import java.util.List;

/**
 * A message or command that is sent with a hotkey or from the player menu.
 *
 * @param id      file-wide unique, lower case letters and digits
 * @param name    shown in the list instead of the message, "" for none
 * @param message what is sent; {@link #PLAYER} becomes the player's name
 * @param menu    an entry of the player menu instead of a hotkey
 * @param keys    the hotkey: keys pressed at the same time (GLFW codes), empty with {@code menu}
 * @param sendNow false: the text only goes into the chat input
 * @param server  works only on this server, "" for everywhere
 */
public record AutoText(String id, String name, String message, boolean menu, List<Integer> keys, boolean sendNow, String server) {
    /** Placeholder for the name of the player in front of you or of the opened player menu. */
    public static final String PLAYER = "{name}";
    public static final int MAX_NAME = 32;
    /** Commands may be longer than a chat message (see "long commands"). */
    public static final int MAX_MESSAGE = 1000;
    public static final int MAX_KEYS = 3;

    public AutoText {
        name = name == null ? "" : name.strip();
        message = message == null ? "" : message.strip();
        keys = keys == null || menu ? List.of() : keys.stream().filter(Keys::isBindable).filter(k -> k != Keys.UNBOUND).distinct()
                .sorted(Comparator.comparingInt(AutoText::order).thenComparingInt(k -> k)).limit(MAX_KEYS).toList();
        server = server == null ? "" : server.strip();
    }

    /** Ctrl, Shift, Alt, then the others. */
    private static int order(int key) {
        return switch (key) {
            case Keys.LEFT_CONTROL, Keys.RIGHT_CONTROL -> 0;
            case Keys.LEFT_SHIFT, Keys.RIGHT_SHIFT -> 1;
            case Keys.LEFT_ALT, Keys.RIGHT_ALT -> 2;
            default -> 3;
        };
    }

    public String title() {
        return name.isEmpty() ? message : name;
    }

    public boolean needsPlayer() {
        return message.contains(PLAYER);
    }

    /** Something to send and a way to send it. */
    public boolean complete() {
        return !message.isEmpty() && !message.equals("/") && (menu || !keys.isEmpty());
    }

    /** Whether it works on {@code address} ("" in singleplayer); subdomains and any port count as the same server. */
    public boolean worksOn(String address) {
        String wanted = ChatHistory.serverKey(server);
        if (wanted.isEmpty()) {
            return true;
        }
        String actual = ChatHistory.serverKey(address);
        if (wanted.indexOf(':') < 0 && actual.indexOf(':') == actual.lastIndexOf(':') && actual.indexOf(':') > 0) {
            actual = actual.substring(0, actual.indexOf(':'));
        }
        return actual.equals(wanted) || actual.endsWith("." + wanted);
    }
}
