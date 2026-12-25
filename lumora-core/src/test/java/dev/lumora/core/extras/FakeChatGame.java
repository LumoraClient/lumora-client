package dev.lumora.core.extras;

import dev.lumora.core.chat.windows.ChatText;

import java.util.ArrayList;
import java.util.List;

/** The chat as a version adapter reports it: 30 one-line messages, 320 x 180 px, bottom at y 230. */
final class FakeChatGame implements GameExtras {
    ChatView view = new ChatView(0, 332, 230, 9.0, 20, 0, 30, 320, 180, 1.0, 480, 270);
    final List<ChatMessage> messages = new ArrayList<>();
    boolean leftDown;
    int refreshed;
    String input = "";
    /** What is typed in the open chat, null: the chat is closed. */
    ChatInput open;
    int inputLimit = -1;
    int submitted;
    /** Null: a version without chat text for Lumora's windows. */
    ChatText text;
    String world = "";
    int commandLength = 256;
    /** Sounds played. */
    final List<String> sounds = new ArrayList<>();
    /** What Minecraft's own list was replaced by, null before the first time. */
    List<Object> setChat;
    int[] setAges;
    /** Messages and commands (with their slash) sent without the chat. */
    final List<String> sent = new ArrayList<>();

    @Override public ChatView chatView() { return view; }
    @Override public ChatMessage chatMessage(int line) { return line < messages.size() ? messages.get(line) : null; }
    @Override public void refreshChat() { refreshed++; }
    @Override public ChatInput chatInput() { return open; }
    @Override public void setChatInput(String t) { input = t; }
    @Override public void setChatInputLimit(int max) { inputLimit = max; }
    @Override public int commandLength() { return commandLength; }
    @Override public boolean submitChat() {
        if (open == null) {
            return false;
        }
        submitted++;
        return true;
    }
    @Override public ChatText chatText() { return text; }
    @Override public String worldId() { return world; }
    @Override public void setChat(List<Object> all, int[] ages) { setChat = List.copyOf(all); setAges = ages; }
    @Override public boolean sendChat(String message) { sent.add(message); return true; }
    @Override public boolean sendCommand(String command) { sent.add("/" + command); return true; }
    @Override public void openChat(String t) { open = new ChatInput(t, t.length()); }
    @Override public void playSound(String kind, float volume) { sounds.add(kind); }
    @Override public boolean mouseLeftDown() { return leftDown; }
    @Override public List<Effect> effects() { return List.of(); }
    @Override public int count(String itemId) { return 0; }
    @Override public String heldItemId() { return ""; }
    @Override public String heldItemName() { return ""; }
    @Override public long dayTime() { return 0; }
    @Override public List<String> resourcePacks() { return List.of(); }
    @Override public int targetEntityId() { return -1; }
    @Override public int hurtTime(int entityId) { return -1; }
    @Override public int ownHurtTime() { return 0; }
    @Override public double gamma() { return 0.5; }
    @Override public void setGamma(double value) { }
    @Override public int sprintKey() { return -1; }
    @Override public int sneakKey() { return -1; }
    @Override public void holdSprint(boolean down) { }
    @Override public void holdSneak(boolean down) { }
}
