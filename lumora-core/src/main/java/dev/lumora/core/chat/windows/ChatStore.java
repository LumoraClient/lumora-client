package dev.lumora.core.chat.windows;

import java.util.ArrayList;
import java.util.List;

/** The received messages the chat windows show, oldest first, at most {@code limit} (the chat history setting). */
public final class ChatStore {
    private final List<ChatEntry> entries = new ArrayList<>();
    /** Starts at the current time, so ids of later game starts are always higher (the saved history keeps them). */
    private long nextId = System.currentTimeMillis() * 1000;
    private int version;
    private int structure;

    public ChatEntry add(Object component, String clean, String sender, Object head, long time, boolean replaceNewest, int limit) {
        long replaces = replaceNewest && !entries.isEmpty() ? entries.get(entries.size() - 1).id() : -1;
        return add(component, clean, sender, head, time, replaces, limit);
    }

    /** @param replaces id of the entry this one takes the place of ("(2)"), -1 for none */
    public ChatEntry add(Object component, String clean, String sender, Object head, long time, long replaces, int limit) {
        if (replaces >= 0) {
            for (int i = entries.size() - 1; i >= 0; i--) {
                if (entries.get(i).id() == replaces) {
                    entries.remove(i);
                    structure++;
                    break;
                }
            }
        }
        ChatEntry e = ChatEntry.message(nextId++, component, clean, sender, head, time);
        entries.add(e);
        trim(limit);
        version++;
        return e;
    }

    private void trim(int limit) {
        int over = entries.size() - Math.max(1, limit);
        if (over > 0) {
            entries.subList(0, over).clear();
        }
    }

    /**
     * Puts restored entries in front of the entries from {@code from} on; everything older than that goes (it belongs to
     * another server).
     */
    public void restore(List<ChatEntry> older, long from, int limit) {
        List<ChatEntry> keep = new ArrayList<>();
        for (ChatEntry e : entries) {
            if (e.id() >= from) {
                keep.add(e);
            }
        }
        entries.clear();
        for (ChatEntry e : older) {
            if (e.id() < from) {
                entries.add(e);
            }
        }
        entries.addAll(keep);
        trim(limit);
        structure++;
        version++;
    }

    /** Whether there are entries from before {@code from}. */
    public boolean hasOlder(long from) {
        return !entries.isEmpty() && entries.get(0).id() < from;
    }

    /** A new list with the entries from before {@code from}. */
    public List<ChatEntry> older(long from) {
        List<ChatEntry> out = new ArrayList<>();
        for (ChatEntry e : entries) {
            if (e.id() < from) {
                out.add(e);
            }
        }
        return out;
    }

    public void clear() {
        entries.clear();
        structure++;
        version++;
    }

    /** The id the next entry gets. */
    public long nextId() {
        return nextId;
    }

    /** Uses up an id (lines of the saved history that are no entries). */
    public long takeId() {
        return nextId++;
    }

    /** Changes with every change. */
    public int version() {
        return version;
    }

    /** Changes when entries went or came anywhere but at the end or the start. */
    int structure() {
        return structure;
    }

    public int size() {
        return entries.size();
    }

    /** All messages, oldest first (do not change the list). */
    public List<ChatEntry> all() {
        return entries;
    }

    /** The newest {@code n} entries, oldest first, without session lines. */
    public List<ChatEntry> recent(int n) {
        List<ChatEntry> out = new ArrayList<>(entries.subList(Math.max(0, entries.size() - n), entries.size()));
        out.removeIf(ChatEntry::session);
        return out;
    }
}
