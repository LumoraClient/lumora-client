package dev.lumora.core.chat.history;

import dev.lumora.core.chat.windows.ChatEntry;
import dev.lumora.core.chat.windows.ChatStore;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The chat over several visits: when a server or world is joined, its saved messages come back in front of the new
 * ones, with a line that shows when the new session started; new messages are saved. Client thread only.
 */
public final class ChatSessions {
    /** Coming back to the same server this fast (a proxy changing servers, a short reconnect) is the same session. */
    static final long SAME_SESSION_MS = 10_000;
    private static final int MAX_WAITING = 1000;

    /** Settings and texts of the chat module. */
    public interface Host {
        boolean save();

        boolean restore();

        boolean sessionLine();

        int limit();

        ChatStore store();

        /** The account's id, or its name. */
        String account();

        /** Minecraft's own JSON of a message, or null. Background thread. */
        String json(Object message);

        /** Turns saved lines (oldest first) into the messages on screen. Background thread, one function per restore. */
        Function<HistoryFile.Line, Object> rebuild();

        /** The line that starts a session: Minecraft's text and the plain text. */
        Object sessionComponent(long time);

        String sessionText(long time);

        void onClientThread(Runnable task);

        /** Entries came or went anywhere in the store. */
        void changed();
    }

    private final Host host;
    private final ChatHistory history;
    private ChatHistory.Target current;
    /** The chat whose saved messages the store holds; null after the chat was cleared. */
    private ChatHistory.Target inStore;
    private ChatHistory.Target last;
    private long leftAt = Long.MIN_VALUE;
    private long lineId;
    private long from;
    private int session;
    /** Messages before the server is known. */
    private final List<Supplier<HistoryFile.Line>> waiting = new ArrayList<>();

    public ChatSessions(Host host, ChatHistory history) {
        this.host = host;
        this.history = history;
        prepare();
    }

    /** Everything from here on belongs to the next session. */
    private void prepare() {
        lineId = host.store().takeId();
        from = host.store().nextId();
        waiting.clear();
    }

    /** @param server address of the server, or an id of the world */
    public void joined(String server, long now) {
        if (server == null || server.isBlank()) {
            return;
        }
        ChatHistory.Target t = history.target(host.account(), server);
        boolean same = t.equals(last) && leftAt != Long.MIN_VALUE && now - leftAt < SAME_SESSION_MS;
        current = t;
        last = t;
        int number = ++session;
        boolean load = host.save() && host.restore() && !t.equals(inStore);
        if (load) {
            inStore = null; // until the restore is through: a visit cut short leaves its messages in the store
            long line = lineId;
            long start = from;
            int limit = host.limit();
            history.load(t, limit, lines -> {
                List<ChatEntry> older = build(lines, line);
                host.onClientThread(() -> {
                    if (number != session) {
                        return; // already somewhere else
                    }
                    if (!older.isEmpty() && host.sessionLine() && !same) {
                        older.add(ChatEntry.session(line, host.sessionComponent(now), host.sessionText(now), now));
                    }
                    host.store().restore(older, start, host.limit());
                    inStore = t;
                    host.changed();
                });
            });
        } else if (!same && host.sessionLine() && host.store().hasOlder(from)) {
            List<ChatEntry> older = host.store().older(from);
            if (older.get(older.size() - 1).session()) {
                older.remove(older.size() - 1); // nothing was said in the last session
            }
            older.add(ChatEntry.session(lineId, host.sessionComponent(now), host.sessionText(now), now));
            host.store().restore(older, from, host.limit() + 1);
            host.changed();
        }
        if (host.save()) {
            if (!same) {
                HistoryFile.Line line = HistoryFile.Line.session(lineId, now);
                history.append(t, host.limit(), () -> line);
            }
            for (Supplier<HistoryFile.Line> l : waiting) {
                history.append(t, host.limit(), l);
            }
        }
        waiting.clear();
    }

    private List<ChatEntry> build(List<HistoryFile.Line> lines, long before) {
        Function<HistoryFile.Line, Object> rebuild = host.rebuild();
        List<ChatEntry> out = new ArrayList<>(lines.size() + 1);
        for (HistoryFile.Line l : lines) {
            if (l.kind() == HistoryFile.Kind.SESSION) {
                if (host.sessionLine() && !out.isEmpty()) {
                    out.add(ChatEntry.session(l.id(), host.sessionComponent(l.time()), host.sessionText(l.time()), l.time()));
                }
                continue;
            }
            Object component = rebuild.apply(l);
            if (component != null) {
                out.add(ChatEntry.message(l.id(), component, l.plain(), l.sender(), null, l.time()));
            }
        }
        if (!out.isEmpty() && out.get(out.size() - 1).session()) {
            out.remove(out.size() - 1);
        }
        if (!out.isEmpty() && out.get(out.size() - 1).id() >= before) {
            // the clock was set back since they were saved: they still belong in front of the new messages
            for (int i = 0; i < out.size(); i++) {
                ChatEntry e = out.get(i);
                out.set(i, new ChatEntry(before - out.size() + i, e.component(), e.clean(), e.sender(), e.prefix(), e.rank(), e.head(),
                        e.time(), e.session()));
            }
        }
        return out;
    }

    public void left(long now) {
        current = null;
        leftAt = now;
        session++;
        prepare();
    }

    /**
     * A message came in.
     *
     * @param raw      Minecraft's message without Lumora's timestamp and counter
     * @param replaces id of the entry it took the place of, -1 for none
     */
    public void received(ChatEntry e, Object raw, long replaces, int count) {
        if (e == null || !host.save()) {
            return;
        }
        Supplier<HistoryFile.Line> line = () -> new HistoryFile.Line(HistoryFile.Kind.MESSAGE, e.id(), Math.max(0, replaces), e.time(),
                e.sender(), e.clean(), host.json(raw), count);
        if (current != null) {
            history.append(current, host.limit(), line);
        } else if (waiting.size() < MAX_WAITING) {
            waiting.add(line);
        }
    }

    /** Minecraft cleared the chat because of leaving: the next visit reads the saved messages again. */
    public void clearedOnLeaving() {
        inStore = null;
    }

    /** The player cleared the chat (F3+D): what was there does not come back. */
    public void clearedByPlayer(long now) {
        session++; // a running restore must not bring it back
        if (current != null && host.save()) {
            HistoryFile.Line line = HistoryFile.Line.clear(host.store().takeId(), now);
            history.append(current, host.limit(), () -> line);
        }
    }

    /** Deletes the saved chat of the server the player is on; false if there is none. */
    public boolean deleteCurrent() {
        if (current == null) {
            return false;
        }
        history.delete(current);
        forget();
        return true;
    }

    public void deleteAll() {
        history.deleteAll();
        forget();
    }

    /** The restored messages go from the screen too; the ones of this session stay visible. */
    private void forget() {
        session++; // a running restore must not bring them back
        host.store().restore(List.of(), from, host.limit());
        host.changed();
    }

    public void close() {
        history.flush(3000);
    }
}
