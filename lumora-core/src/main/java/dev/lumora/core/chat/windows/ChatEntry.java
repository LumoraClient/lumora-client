package dev.lumora.core.chat.windows;

/**
 * One received chat message as the Lumora chat windows keep it, or the line that starts a new session.
 *
 * @param id        increasing number
 * @param component Minecraft's message as Minecraft draws it (with Lumora's timestamp), opaque for the core
 * @param clean     plain text without Lumora's timestamp and "(3)"; the date and time for a session line
 * @param sender    who wrote it, null for messages without a player
 * @param prefix    the first word or bracket of the message ("[Baublase]", "Baublase |"), null if there is none
 * @param rank      the word right before the sender ("Spieler", "[VIP]"), null if there is none
 * @param head      the sender's skin for the head in front of the message (opaque), null without one
 * @param time      when it came in (milliseconds)
 * @param session   a line between two sessions, not a message
 */
public record ChatEntry(long id, Object component, String clean, String sender, String prefix, String rank, Object head,
                        long time, boolean session) {
    public ChatEntry(long id, Object component, String clean, String sender, String prefix, String rank, Object head, long time) {
        this(id, component, clean, sender, prefix, rank, head, time, false);
    }

    public static ChatEntry message(long id, Object component, String clean, String sender, Object head, long time) {
        String c = clean == null ? "" : clean;
        return new ChatEntry(id, component, c, sender, ChatAnalysis.prefix(c, sender), ChatAnalysis.rank(c, sender), head, time, false);
    }

    public static ChatEntry session(long id, Object component, String text, long time) {
        return new ChatEntry(id, component, text, null, null, null, null, time, true);
    }
}
