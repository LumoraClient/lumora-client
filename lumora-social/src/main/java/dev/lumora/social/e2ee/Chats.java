package dev.lumora.social.e2ee;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialText;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The encrypted direct chats of this device. What to send and when, the encryption and the history are in the native library
 * ({@link DeviceStore#chat}); this class carries messages between it and the server and keeps ready values for views, which
 * may ask on any thread and in every frame. Everything else runs on the thread of {@link DeviceKeys}.
 */
public final class Chats {
    /** Named by both sides that know encrypted chats. */
    public static final String CAP = "e2ee.chat";
    /** Reactions are the numbers 1 to this. */
    public static final int REACTIONS = 8;
    /** Messages of one part of a history, as in the library. */
    static final int PAGE = 50;
    /** More of a history is not kept in memory; older messages can be searched. */
    private static final int LINES_MAX = 2000;

    /** What stands at the place of a message. */
    public enum Kind {
        TEXT,
        /** Written by a newer version. */
        NEWER, UNREADABLE, DELETED
    }

    public enum Delivery { WAITING, SENT, FAILED }

    /** Why nothing can be sent in a chat. */
    public enum Problem {
        NO_DEVICE, NO_IDENTITY,
        /** The partner has another identity, and the player has not decided about it. */
        CHANGED,
        /** The own identity is not certain, or this device is not part of it. */
        OWN
    }

    /** @param text the beginning, null if the message is deleted or not on this device */
    public record Quote(String id, boolean mine, String text) {
        static Quote read(JsonObject o) {
            return o == null ? null : new Quote(Js.str(o, "id", ""), Js.bool(o, "mine", false), Js.str(o, "text", null));
        }
    }

    /**
     * A message.
     *
     * @param n           its place in the order
     * @param uuid        the other player of the chat
     * @param read        the partner has read it
     * @param text        only with {@link Kind#TEXT}, else ""
     * @param quote       null without one
     * @param reaction    of this player, 0 for none
     * @param theirs      reaction of the partner
     */
    public record Line(long n, String id, String uuid, boolean mine, long at, Kind kind, Delivery state, boolean read, String text,
            Quote quote, boolean forwarded, boolean edited, boolean pinned, int reaction, int theirs) {
        static Line read(JsonObject o) {
            if (o == null) {
                return null;
            }
            JsonElement r = o.get("reactions");
            JsonArray reactions = r != null && r.isJsonArray() && r.getAsJsonArray().size() == 2 ? r.getAsJsonArray() : null;
            return new Line(Js.num(o, "n", 0), Js.str(o, "id", ""), Js.str(o, "uuid", ""), Js.bool(o, "mine", false), Js.num(o, "at", 0),
                    value(Kind.values(), Js.str(o, "kind", ""), Kind.UNREADABLE), value(Delivery.values(), Js.str(o, "state", ""), Delivery.SENT),
                    Js.bool(o, "read", false), Js.str(o, "text", ""), Quote.read(Js.obj(o, "quote")), Js.bool(o, "forwarded", false),
                    Js.bool(o, "edited", false), Js.bool(o, "pinned", false), reactions == null ? 0 : reactions.get(0).getAsInt(),
                    reactions == null ? 0 : reactions.get(1).getAsInt());
        }
    }

    /**
     * @param last    the newest message, null if there is none
     * @param held    messages of devices of the partner that are in no accepted list; not shown until they are
     * @param problem null if nothing is in the way
     */
    public record Chat(String uuid, Line last, int unread, int held, Problem problem) {
        static Chat read(JsonObject o) {
            return new Chat(Js.str(o, "uuid", ""), Line.read(Js.obj(o, "last")), (int) Js.num(o, "unread", 0), (int) Js.num(o, "held", 0),
                    value(Problem.values(), Js.str(o, "problem", ""), null));
        }
    }

    /**
     * What is loaded of the chat on the screen, the oldest first.
     *
     * @param complete there is nothing older
     */
    public record History(String uuid, List<Line> lines, List<Line> pins, boolean complete) {
    }

    /** What this class needs of the client. */
    public interface Link {
        CompletableFuture<JsonObject> call(JsonObject body);

        /** The answer is of no interest. */
        void send(JsonObject body);

        /** The chat with {@code uuid} is different now. */
        void changed(String uuid);

        /** A new message of a partner. */
        void message(Line m);

        /** The server does not take what was written to {@code uuid}. */
        void failed(String uuid, String code);

        /** Whether the partner may be told what this player has read. */
        boolean tellsRead(String uuid);
    }

    private final DeviceKeys keys;
    private volatile Link link;
    private volatile Map<String, Chat> chats = Map.of();
    private volatile History history;
    private volatile String focused;
    /** The player looks at it; in the background nothing counts as read. */
    private volatile boolean visible = true;
    private final Queue<JsonObject> incoming = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean draining = new AtomicBoolean();
    private final AtomicBoolean older = new AtomicBoolean();

    // only on the thread
    private boolean loaded;
    private boolean online;
    /** Counts the connections; an answer to an older one is dropped. */
    private int connection;
    private long wakeAt;

    Chats(DeviceKeys keys) {
        this.keys = keys;
    }

    private static <E extends Enum<E>> E value(E[] all, String name, E otherwise) {
        for (E e : all) {
            if (e.name().equalsIgnoreCase(name)) {
                return e;
            }
        }
        return otherwise;
    }

    public void attach(Link l) {
        link = l;
    }

    // ------------------------------------------------------------------ from the connection

    /** {@code mls.entry} and {@code mls.changed}, on the thread that reads the connection. */
    public void pushed(JsonObject message) {
        incoming.add(message);
        if (draining.compareAndSet(false, true)) { // what comes until then is worked through together
            keys.later(() -> {
                draining.set(false);
                JsonArray all = new JsonArray();
                for (JsonObject m = incoming.poll(); m != null; m = incoming.poll()) {
                    all.add(m);
                }
                if (online && all.size() > 0) {
                    run(command("pushed").put("messages", all));
                }
            });
        }
    }

    // ------------------------------------------------------------------ from the keys, on their thread

    /** The library is there: histories can be read without a connection. */
    void loaded() {
        loaded = true;
        overview();
        reload(PAGE);
    }

    /** This device is signed in at a server that knows encrypted chats. */
    void connected() {
        connection++;
        online = true;
        incoming.clear();
        run(command("connected"));
    }

    void disconnected() {
        if (online) {
            connection++;
            online = false;
            incoming.clear();
            run(command("disconnected"));
        }
    }

    /** The list of a player was checked or accepted. */
    void trusted(String uuid) {
        run(command("trusted").put("uuid", uuid));
    }

    // ------------------------------------------------------------------ for views, on any thread

    /** All chats, the one with the newest message first is up to the view. */
    public List<Chat> all() {
        return List.copyOf(chats.values());
    }

    /** Null if there never was a message. */
    public Chat chat(String uuid) {
        return chats.get(uuid);
    }

    public int unread(String uuid) {
        Chat c = chats.get(uuid);
        return c == null ? 0 : c.unread;
    }

    /** The chat on the screen, null as long as it is not loaded. */
    public History history(String uuid) {
        History h = history;
        return h != null && h.uuid.equals(uuid) ? h : null;
    }

    /** Which chat is on the screen, null for none. */
    public void focus(String uuid) {
        if (java.util.Objects.equals(uuid, focused)) {
            return;
        }
        focused = uuid;
        keys.later(() -> {
            if (java.util.Objects.equals(uuid, focused)) {
                Chat c = uuid == null ? null : chats.get(uuid);
                if (c != null && (c.problem == Problem.CHANGED || c.problem == Problem.OWN)) {
                    trusted(uuid); // what was decided in the launcher is only on the disk
                }
                reload(PAGE);
            }
        });
    }

    /** Whether the player can see the chat at all; what comes meanwhile stays unread. */
    public void visible(boolean on) {
        if (visible != on) {
            visible = on;
            if (on) {
                keys.later(this::markRead);
            }
        }
    }

    /** Loads the part before the oldest one; does nothing while that is under way, so a view may ask in every frame. */
    public void older() {
        History h = history;
        if (h == null || h.complete || !older.compareAndSet(false, true)) {
            return;
        }
        boolean queued = keys.later(() -> {
            older.set(false);
            History now = history;
            if (now != null && now.uuid.equals(focused) && !now.complete) {
                reload(now.lines.size() + PAGE);
            }
        });
        if (!queued) {
            older.set(false);
        }
    }

    /** @param quote the message this one answers, or null */
    public CompletableFuture<Void> say(String uuid, String text, String quote, boolean forwarded) {
        return change(command("write").put("uuid", uuid).put("kind", "text").put("text", text).put("quote", quote)
                .put("forwarded", forwarded));
    }

    /** Changes an own text. */
    public CompletableFuture<Void> edit(String uuid, String id, String text) {
        return change(command("write").put("uuid", uuid).put("kind", "edit").put("id", id).put("text", text));
    }

    /** Asks both sides to forget an own message. */
    public CompletableFuture<Void> delete(String uuid, String id) {
        return change(command("write").put("uuid", uuid).put("kind", "delete").put("id", id));
    }

    /** @param code 1 to {@link #REACTIONS}, 0 takes it back */
    public CompletableFuture<Void> react(String uuid, String id, int code) {
        return change(command("write").put("uuid", uuid).put("kind", "react").put("id", id).put("code", code));
    }

    public CompletableFuture<Void> pin(String uuid, String id, boolean on) {
        return change(command("write").put("uuid", uuid).put("kind", "pin").put("id", id).put("on", on));
    }

    /** Sends a text again that could not be sent. */
    public CompletableFuture<Void> retry(String uuid, String id) {
        return change(command("retry").put("uuid", uuid).put("id", id));
    }

    /** Removes a message from this device only; the whole history with {@code id} null. */
    public CompletableFuture<Void> forget(String uuid, String id) {
        return change(command("forget").put("uuid", uuid).put("id", id));
    }

    /**
     * Looks for messages on this device, the newest first.
     *
     * @param uuid   only with this player, or null
     * @param before only older ones than this {@link Line#n}, 0 for all
     */
    public CompletableFuture<List<Line>> search(String uuid, String text, long before) {
        CompletableFuture<List<Line>> done = new CompletableFuture<>();
        later(done, () -> done.complete(lines(ask(command("search").put("uuid", uuid).put("text", text).put("before", before)))));
        return done;
    }

    // ------------------------------------------------------------------ on the thread

    private static Js.Obj command(String what) {
        return Js.obj().put("do", what);
    }

    private interface Work {
        void run() throws E2eeException;
    }

    private void later(CompletableFuture<?> done, Work w) {
        boolean queued = keys.later(() -> {
            try {
                if (!loaded) {
                    throw new E2eeException("unavailable");
                }
                w.run();
            } catch (E2eeException | RuntimeException | LinkageError e) {
                boolean full = e instanceof E2eeException x && x.code.equals("invalid");
                done.completeExceptionally(full ? failure("chat_refused") : failure("chat_failed"));
            }
        });
        if (!queued) {
            done.completeExceptionally(failure("chat_failed"));
        }
    }

    private static SocialClient.SocialException failure(String code) {
        return new SocialClient.SocialException(new SocialText("client." + code, List.of(), "client." + code));
    }

    private CompletableFuture<Void> change(Js.Obj command) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        later(done, () -> {
            JsonObject r = ask(command);
            done.complete(null);
            out(Js.obj(r, "out"));
        });
        return done;
    }

    private JsonObject ask(Js.Obj command) throws E2eeException {
        return keys.store().chat(command.json());
    }

    /** A command nobody waits for. */
    private void run(Js.Obj command) {
        if (!loaded) {
            return;
        }
        try {
            out(Js.obj(ask(command), "out"));
        } catch (E2eeException | RuntimeException | LinkageError e) {
            // the library starts again from the disk with the next connection
        }
    }

    private static List<Line> lines(JsonObject answer) {
        return Js.list(answer, "result", Line::read);
    }

    private void out(JsonObject out) {
        Link l = link;
        if (out == null || l == null) {
            return;
        }
        int c = connection;
        for (JsonObject r : Js.list(out, "requests", x -> x)) {
            JsonObject body = Js.obj(r, "body");
            long id = Js.num(r, "id", 0);
            if (body == null || !online) {
                continue;
            }
            if (id == 0) {
                l.send(body);
                continue;
            }
            l.call(body).whenComplete((answer, e) -> keys.later(() -> {
                if (c == connection) {
                    run(answered(id, answer, e));
                }
            }));
        }
        List<String> changed = strings(out, "chats");
        if (!changed.isEmpty()) {
            overview();
            String f = focused;
            if (f != null && changed.contains(f)) {
                History h = history;
                reload(h == null || !h.uuid.equals(f) ? PAGE : Math.max(PAGE, h.lines.size()));
            }
            changed.forEach(l::changed);
        }
        Js.list(out, "new", Line::read).forEach(l::message);
        strings(out, "check").forEach(keys::check);
        JsonObject failed = Js.obj(out, "failed");
        if (failed != null) {
            failed.entrySet().forEach(e -> l.failed(e.getKey(), e.getValue().getAsString()));
        }
        long wake = Js.num(out, "wake", 0);
        if (wake > 0 && wake != wakeAt) {
            // the clock of the library is not ours: it says when, and this one asks how long that is
            wakeAt = wake;
            keys.later(() -> {
                if (wakeAt == wake) {
                    wakeAt = 0;
                    run(command("step"));
                }
            }, Math.max(50, Math.min(600_000, wake - Js.num(out, "now", wake))));
        }
    }

    /** The answer of the server for the library. Without one nobody knows what the server did: then it looks again itself. */
    private static Js.Obj answered(long id, JsonObject answer, Throwable e) {
        Js.Obj o = command("answered").put("id", id);
        if (e == null) {
            return o.put("answer", answer);
        }
        SocialText why = SocialClient.SocialException.textOf(e);
        String code = why == null || why.code.startsWith("client.") ? "" : why.code;
        return o.put("code", code).put("retryAfter", SocialClient.SocialException.retryAfter(e));
    }

    private static List<String> strings(JsonObject o, String key) {
        List<String> l = new ArrayList<>();
        JsonElement a = o.get(key);
        if (a != null && a.isJsonArray()) {
            a.getAsJsonArray().forEach(e -> l.add(e.getAsString()));
        }
        return l;
    }

    private void overview() {
        try {
            Map<String, Chat> all = new HashMap<>();
            Js.list(ask(command("chats")), "result", Chat::read).forEach(c -> all.put(c.uuid, c));
            chats = Map.copyOf(all);
        } catch (E2eeException | RuntimeException | LinkageError e) {
            // what was shown before stays
        }
    }

    /** The newest {@code count} messages of the chat on the screen, in whole parts. */
    private void reload(int count) {
        String uuid = focused;
        if (uuid == null || !loaded) {
            history = null;
            return;
        }
        try {
            List<List<Line>> parts = new ArrayList<>();
            int n = 0;
            long before = 0;
            boolean complete = false;
            while (n < Math.min(count, LINES_MAX) && !complete) {
                List<Line> part = lines(ask(command("history").put("uuid", uuid).put("before", before)));
                complete = part.size() < PAGE;
                n += part.size();
                before = part.isEmpty() ? 0 : part.get(0).n;
                parts.add(0, part);
            }
            List<Line> all = new ArrayList<>(n);
            parts.forEach(all::addAll);
            history = new History(uuid, List.copyOf(all), List.copyOf(lines(ask(command("pins").put("uuid", uuid)))),
                    complete || n >= LINES_MAX);
        } catch (E2eeException | RuntimeException | LinkageError e) {
            history = null;
            return;
        }
        Link l = link;
        if (l != null) {
            l.changed(uuid);
        }
        markRead();
    }

    private void markRead() {
        String uuid = focused;
        Link l = link;
        if (uuid != null && visible && l != null && unread(uuid) > 0) {
            run(command("read").put("uuid", uuid).put("tell", l.tellsRead(uuid)));
        }
    }
}
