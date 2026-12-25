package dev.lumora.core.chat.text;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Decides which messages are one line with a counter: the same text again within a time span, either only right after
 * itself or also with other messages in between. Blank messages never stack.
 */
public final class MessageStacker {
    /** Different texts remembered at most (only the ones within the time span matter). */
    static final int MAX_REMEMBERED = 256;

    /** One text and what is known about its newest line in the chat. */
    public static final class Seen {
        private int count;
        private long last;
        /** Minecraft's message object on screen for it, set by the chat module. */
        public Object shown;
        /** Id of its entry in the chat windows, set by the chat module. */
        public long entry = -1;
        /** The timestamp shown before this message ("only when the time changes"), set by the chat module. */
        public String stampBefore;

        public int count() {
            return count;
        }
    }

    private final Map<String, Seen> seen = new LinkedHashMap<>();
    private String newest;

    /**
     * Counts a message.
     *
     * @param spanMs      the same text counts as repeated for this long after it came last
     * @param consecutive only a message right after the same one counts
     * @return its state; {@link Seen#count()} above 1 means the line on screen is to be replaced
     */
    public Seen add(String plain, long now, long spanMs, boolean consecutive) {
        String p = plain == null ? "" : plain.strip();
        Seen s = p.isEmpty() ? null : seen.remove(p);
        boolean again = s != null && now - s.last <= spanMs && now >= s.last && (!consecutive || p.equals(newest));
        if (!again) {
            s = new Seen();
        }
        s.count++;
        s.last = now;
        newest = p;
        if (!p.isEmpty()) {
            seen.put(p, s); // at the end: newest
            Iterator<Seen> i = seen.values().iterator();
            while (seen.size() > MAX_REMEMBERED && i.hasNext()) {
                i.next();
                i.remove();
            }
        }
        return s;
    }

    /** Whether {@code plain} is the text of the newest message. */
    public boolean isNewest(String plain) {
        return plain != null && plain.strip().equals(newest);
    }

    public void reset() {
        seen.clear();
        newest = null;
    }
}
