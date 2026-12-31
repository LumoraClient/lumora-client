package dev.lumora.social.e2ee;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialText;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The encrypted chats of this device, with friends and in groups; a chat has the UUID of the friend or the ID of the group. What to send and when, the encryption and the history are in the native library
 * ({@link DeviceStore#chat}); this class carries messages between it and the server and keeps ready values for views, which
 * may ask on any thread and in every frame. Everything else runs on the thread of {@link DeviceKeys}.
 */
public final class Chats {
    /** Named by both sides that know encrypted chats. */
    public static final String CAP = "e2ee.chat";
    /** Named by both sides that know encrypted groups. */
    public static final String CAP_GROUPS = "e2ee.groups";
    /** What a role allows, as bits. */
    public static final int INVITE = 1, KICK = 2, ROLES = 4, INFO = 8, LINKS = 16, PIN = 32, DELETE = 64;
    /** The roles every group has. The names of the first four are in the language files as long as nobody changes them. */
    public static final int OWNER = 0, ADMIN = 1, MODERATOR = 2, MEMBER = 3;
    /** Players one message can mention. */
    public static final int MENTIONS_MAX = 20;
    /** Links one group can have. */
    public static final int LINKS_MAX = 10;
    /** Reactions are the numbers 1 to this. */
    public static final int REACTIONS = 8;
    /** Messages of one part of a history, as in the library. */
    static final int PAGE = 50;
    /** More of a history is not kept in memory; older messages can be searched. */
    private static final int LINES_MAX = 2000;
    /** So long somebody waits for a change of a group; it takes several questions to the server, one after the other. */
    private static final long CHANGE_MAX_S = 45;

    /** What stands at the place of a message. */
    public enum Kind {
        TEXT,
        /** Written by a newer version. */
        NEWER, UNREADABLE, DELETED,
        /** Something about the group changed ({@link Line#events}). */
        EVENT,
        /** The invitation to a group ({@link Line#invite}); its text is the name of the group. */
        INVITE
    }

    public enum Delivery { WAITING, SENT, FAILED }

    /** Why nothing can be sent in a chat. */
    public enum Problem {
        NO_DEVICE, NO_IDENTITY,
        /** The partner has another identity, and the player has not decided about it. */
        CHANGED,
        /** The own identity is not certain, or this device is not part of it. */
        OWN,
        /** This device is still being let into the group. */
        OUTSIDE
    }

    /**
     * @param sender null if the message is not on this device
     * @param text   the beginning, null if the message is deleted or not on this device
     * @param files  how many are with it
     */
    public record Quote(String id, boolean mine, String sender, String text, int files) {
        static Quote read(JsonObject o) {
            return o == null ? null : new Quote(Js.str(o, "id", ""), Js.bool(o, "mine", false), Js.str(o, "sender", null), Js.str(o, "text", null),
                    (int) Js.num(o, "files", 0));
        }
    }

    /**
     * A file of a message; what opens it stays in the library.
     *
     * @param kind   "png", "jpeg", "gif", "webp" or "file"
     * @param width  of a picture, else 0
     */
    public record Attachment(String id, String name, long size, String kind, int width, int height) {
        static Attachment read(JsonObject o) {
            return new Attachment(Js.str(o, "id", ""), Js.str(o, "name", ""), Js.num(o, "size", 0), Js.str(o, "kind", "file"),
                    (int) Js.num(o, "width", 0), (int) Js.num(o, "height", 0));
        }

        /** Whether the game can show it; Java knows no WebP. */
        public boolean picture() {
            return width > 0 && height > 0 && (kind.equals("png") || kind.equals("jpeg") || kind.equals("gif"));
        }
    }

    /** What the sender saw behind a link. Only the address is certain, the words are what the sender says about it. */
    public record Card(String url, String title, String description) {
        /** Characters the library takes. */
        public static final int URL_MAX = 1000, TITLE_MAX = 120, DESCRIPTION_MAX = 200;

        static Card read(JsonObject o) {
            return o == null ? null : new Card(Js.str(o, "url", ""), Js.str(o, "title", ""), Js.str(o, "description", ""));
        }
    }

    /** @param by who reacted with it */
    public record Reaction(int code, List<String> by) {
    }

    public enum What { CREATED, JOINED, GONE, RENAMED, OWNER }

    /**
     * What happened in a group.
     *
     * @param who  the players it happened to
     * @param text the name of the group with {@link What#CREATED} and {@link What#RENAMED}
     */
    public record Event(What what, List<String> who, String text) {
        static Event read(JsonObject o) {
            What what = value(What.values(), Js.str(o, "what", ""), null);
            return what == null ? null : new Event(what, strings(o, "who"), Js.str(o, "text", ""));
        }
    }

    /**
     * A message.
     *
     * @param n           its place in the order
     * @param uuid        the other player of the chat, or the group
     * @param sender      who wrote it, "" if that is not known
     * @param read        the partner has read it; never in a group
     * @param text        with {@link Kind#TEXT} and {@link Kind#INVITE}, else ""
     * @param quote       null without one
     * @param mentions    players named in it
     * @param mentioned   this player is one of them
     * @param invite      the group of an invitation, else null
     * @param link        null without one
     * @param provable    the Lumora team can be shown that it was written like this
     */
    public record Line(long n, String id, String uuid, boolean group, String sender, boolean mine, long at, Kind kind, Delivery state,
            boolean read, String text, Quote quote, boolean forwarded, boolean edited, boolean pinned, List<Reaction> reactions,
            List<String> mentions, boolean mentioned, List<Event> events, String invite, List<Attachment> files, Card link, boolean provable) {
        static Line read(JsonObject o) {
            if (o == null) {
                return null;
            }
            return new Line(Js.num(o, "n", 0), Js.str(o, "id", ""), Js.str(o, "uuid", ""), Js.bool(o, "group", false), Js.str(o, "sender", ""),
                    Js.bool(o, "mine", false), Js.num(o, "at", 0), value(Kind.values(), Js.str(o, "kind", ""), Kind.UNREADABLE),
                    value(Delivery.values(), Js.str(o, "state", ""), Delivery.SENT), Js.bool(o, "read", false), Js.str(o, "text", ""),
                    Quote.read(Js.obj(o, "quote")), Js.bool(o, "forwarded", false), Js.bool(o, "edited", false), Js.bool(o, "pinned", false),
                    Js.list(o, "reactions", r -> new Reaction((int) Js.num(r, "code", 0), strings(r, "by"))), strings(o, "mentions"),
                    Js.bool(o, "mentioned", false), Js.list(o, "events", Event::read), Js.str(o, "invite", null),
                    Js.list(o, "files", Attachment::read), Card.read(Js.obj(o, "link")), Js.bool(o, "provable", false));
        }

        /** The reaction of a player, 0 for none. */
        public int reaction(String player) {
            for (Reaction r : reactions) {
                if (r.by.contains(player)) {
                    return r.code;
                }
            }
            return 0;
        }
    }

    /**
     * @param last    the newest message, null if there is none
     * @param held    messages of devices of the partner that are in no accepted list; not shown until they are
     * @param problem null if nothing is in the way
     * @param who     in a group the players the problem is about
     * @param group   whether it is a group; the rest is only for one
     * @param name    of the group, "" as long as this device does not know it
     * @param members how many are in it
     * @param rights  what this player may do
     * @param gone    the player is no longer in it and can only read
     * @param mentions unread messages that name this player
     */
    public record Chat(String uuid, Line last, int unread, int held, Problem problem, List<String> who, boolean group, String name, String icon,
            int color, int members, int rights, boolean gone, int mentions) {
        static Chat read(JsonObject o) {
            return new Chat(Js.str(o, "uuid", ""), Line.read(Js.obj(o, "last")), (int) Js.num(o, "unread", 0), (int) Js.num(o, "held", 0),
                    value(Problem.values(), Js.str(o, "problem", ""), null), strings(o, "who"), Js.bool(o, "group", false),
                    Rules.clean(Js.str(o, "name", ""), Rules.GROUP_NAME_MAX, false), Rules.icon(Js.str(o, "icon", "")),
                    Rules.color(Js.num(o, "color", 0)), (int) Js.num(o, "members", 0), (int) Js.num(o, "rights", 0),
                    Js.bool(o, "gone", false), (int) Js.num(o, "mentions", 0));
        }

        /** @param right one of {@link #INVITE} and so on */
        public boolean may(int right) {
            return !group || !gone && (rights & right) != 0;
        }
    }

    /**
     * @param name  "" for one of the first four with the usual name
     * @param under this player may give it to somebody
     */
    public record Role(int id, int rights, String name, String icon, int color, boolean under) {
        static Role read(JsonObject o) {
            return new Role((int) Js.num(o, "id", MEMBER), (int) Js.num(o, "rights", 0), Rules.clean(Js.str(o, "name", ""), Rules.ROLE_NAME_MAX, false),
                    Rules.icon(Js.str(o, "icon", "")), Rules.color(Js.num(o, "color", 0)), Js.bool(o, "under", false));
        }
    }

    /**
     * @param joined false for somebody who is only invited
     * @param under  this player stands above him
     */
    public record Player(String uuid, int role, boolean joined, boolean under) {
        static Player read(JsonObject o) {
            return new Player(Js.str(o, "uuid", ""), (int) Js.num(o, "role", MEMBER), Js.bool(o, "joined", false), Js.bool(o, "under", false));
        }
    }

    /** @param code null on a device that does not know it */
    public record Code(String id, String code) {
        static Code read(JsonObject o) {
            return new Code(Js.str(o, "id", ""), Js.str(o, "code", null));
        }
    }

    /** Everything about a group, as every member has it. The server knows neither names nor looks. */
    public record Roster(String uuid, String name, String description, String icon, int color, String owner, int rights, List<Role> roles,
            List<Player> players, List<Code> links) {
        static Roster read(JsonObject o) {
            return o == null ? null : new Roster(Js.str(o, "uuid", ""), Rules.clean(Js.str(o, "name", ""), Rules.GROUP_NAME_MAX, false),
                    Rules.clean(Js.str(o, "description", ""), Rules.GROUP_DESCRIPTION_MAX, true), Rules.icon(Js.str(o, "icon", "")),
                    Rules.color(Js.num(o, "color", 0)), Js.str(o, "owner", ""), (int) Js.num(o, "rights", 0), Js.list(o, "roles", Role::read),
                    Js.list(o, "players", Player::read), Js.list(o, "links", Code::read));
        }

        public Player player(String uuid) {
            for (Player p : players) {
                if (p.uuid.equals(uuid)) {
                    return p;
                }
            }
            return null;
        }

        public Role role(int id) {
            for (Role r : roles) {
                if (r.id == id) {
                    return r;
                }
            }
            return null;
        }
    }

    /** What a group code means: what to ask the server for, and with its answer the group and the signature to join. */
    public record Opened(String lookup, String name, String icon, int color, String sig) {
        static Opened read(JsonObject o) {
            JsonObject info = Js.obj(o, "info");
            return new Opened(Js.str(o, "lookup", ""), Rules.clean(Js.str(info, "name", ""), Rules.GROUP_NAME_MAX, false),
                    Rules.icon(Js.str(info, "icon", "")), Rules.color(Js.num(info, "color", 0)), Js.str(o, "sig", ""));
        }
    }

    /**
     * The group behind a code, looked at before joining.
     *
     * @param members how many are in it
     * @param member  the player is in it already
     */
    public record Preview(String id, String name, String icon, int color, int members, boolean member, String lookup, String sig) {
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

        /** The newest of the new messages in a chat; {@code mentioned}: one of them names this player. */
        void message(Line m, boolean mentioned);

        /** The server does not take what was written to {@code uuid}. */
        void failed(String uuid, SocialText why);

        /** The encrypted groups the player is in, null from a server that knows none. */
        List<String> groups();

        /** Whether the partner may be told what this player has read. */
        boolean tellsRead(String uuid);
    }

    private final DeviceKeys keys;
    private volatile Link link;
    private volatile Map<String, Chat> chats = Map.of();
    private volatile History history;
    private volatile Roster roster;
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
    /** Who waits for which change of a group. */
    private final Map<Long, CompletableFuture<Void>> wishes = new HashMap<>();
    /** What the server refused last, while the library works on that: the library only knows its code. */
    private SocialText refused;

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

    /** {@code mls.entry}, {@code mls.changed}, {@code mls.tidy} and what the server says about groups, on the thread that reads the connection. */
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
        Link l = link;
        List<String> groups = l == null ? null : l.groups();
        if (groups != null) {
            run(command("groups").put("chats", Js.array(groups, Js::prim)));
        }
    }

    void disconnected() {
        if (online) {
            connection++;
            online = false;
            incoming.clear();
            List<CompletableFuture<Void>> waiting = List.copyOf(wishes.values());
            wishes.clear();
            waiting.forEach(w -> w.completeExceptionally(failure("disconnected")));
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

    /** The group on the screen, null as long as it is not loaded. */
    public Roster roster(String uuid) {
        Roster r = roster;
        return r != null && r.uuid.equals(uuid) ? r : null;
    }

    /** What a group is called, null if this device does not know it. */
    public String groupName(String uuid) {
        Chat c = chats.get(uuid);
        return c == null || !c.group || c.name.isEmpty() ? null : c.name;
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
    public CompletableFuture<Void> say(String uuid, String text, String quote) {
        return say(uuid, text, quote, List.of(), null);
    }

    /**
     * @param mentions members of the group who are named in the text, at most {@link #MENTIONS_MAX}
     * @param link     null without one
     */
    public CompletableFuture<Void> say(String uuid, String text, String quote, List<String> mentions, Card link) {
        return say(uuid, text, quote, mentions, link, new JsonArray());
    }

    /** @param files at the server already, as {@link ChatFiles} has them */
    CompletableFuture<Void> say(String uuid, String text, String quote, List<String> mentions, Card link, JsonArray files) {
        return change(command("write").put("uuid", uuid).put("kind", "text").put("text", text).put("quote", quote)
                .put("mentions", Js.array(mentions, Js::prim)).put("files", files).put("link", link == null ? null
                        : Js.obj().put("url", link.url).put("title", link.title).put("description", link.description).json()));
    }

    /** Writes a message of the chat {@code from} again, with its files. */
    public CompletableFuture<Void> forward(String uuid, String from, String id) {
        return change(command("write").put("uuid", uuid).put("kind", "forward").put("from", from).put("id", id));
    }

    /** Where a file of a message is and what opens it, for {@link ChatFiles}. */
    CompletableFuture<JsonObject> file(String uuid, String id, int index) {
        CompletableFuture<JsonObject> done = new CompletableFuture<>();
        later(done, () -> done.complete(Js.obj(ask(command("file").put("uuid", uuid).put("id", id).put("index", index)), "result")));
        return done;
    }

    /** What proves messages to the Lumora team: all of them, or it fails. */
    public CompletableFuture<JsonArray> evidence(String uuid, List<String> ids) {
        CompletableFuture<JsonArray> done = new CompletableFuture<>();
        later(done, () -> {
            try {
                done.complete(ask(command("evidence").put("uuid", uuid).put("ids", Js.array(ids, Js::prim))).getAsJsonArray("result"));
            } catch (E2eeException e) {
                done.completeExceptionally(new SocialClient.SocialException(new SocialText("report.not_proven", List.of(), "report.not_proven")));
            }
        });
        return done;
    }

    /** Changes an own text. */
    public CompletableFuture<Void> edit(String uuid, String id, String text) {
        return change(command("write").put("uuid", uuid).put("kind", "edit").put("id", id).put("text", text));
    }

    /** Asks everybody in the chat to forget a message; those of others need {@link #DELETE}. */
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

    // ------------------------------------------------------------------ groups; each ends when the change is made

    /** Makes a group and gives back its ID. */
    public CompletableFuture<String> found(String name, String description, String icon, int color) {
        return wish(command("found").put("name", Rules.clean(name, Rules.GROUP_NAME_MAX, false))
                .put("description", Rules.clean(description, Rules.GROUP_DESCRIPTION_MAX, true)).put("icon", Rules.icon(icon))
                .put("color", Rules.color(color))).thenApply(r -> Js.str(r, "uuid", ""));
    }

    public CompletableFuture<Void> invite(String group, String who) {
        return edit(group, "invite", o -> o.put("who", who));
    }

    /** {@link #OWNER} hands the group over. */
    public CompletableFuture<Void> assign(String group, String who, int role) {
        return edit(group, "assign", o -> o.put("who", who).put("role", role));
    }

    /**
     * @param uses  how many may join with it, 0 for any number
     * @param until epoch milliseconds
     */
    public CompletableFuture<Void> link(String group, int uses, long until) {
        return edit(group, "link", o -> o.put("uses", uses).put("until", until));
    }

    public CompletableFuture<Void> unlink(String group, String link) {
        return edit(group, "unlink", o -> o.put("link", link));
    }

    private CompletableFuture<Void> edit(String group, String kind, java.util.function.UnaryOperator<Js.Obj> with) {
        return wish(with.apply(command("edit").put("uuid", group).put("kind", kind))).thenApply(r -> null);
    }

    /** What to ask the server for with a code; the code itself stays here. */
    public CompletableFuture<Opened> open(String code) {
        return open(command("code").put("code", code));
    }

    /** The group {@code chat} behind a code, from what the server keeps for it. */
    public CompletableFuture<Opened> open(String code, String chat, String data) {
        return open(command("code").put("code", code).put("chat", chat).put("data", data));
    }

    private CompletableFuture<Opened> open(Js.Obj command) {
        CompletableFuture<Opened> done = new CompletableFuture<>();
        later(done, () -> {
            try {
                done.complete(Opened.read(Js.obj(ask(command), "result")));
            } catch (E2eeException e) {
                done.completeExceptionally(e.code.equals("invalid") ? failure("link_bad") : failure("chat_failed"));
            }
        });
        return done;
    }

    /** A change that is made when the server and the library agree; ends with what the library said at the beginning. */
    private CompletableFuture<JsonObject> wish(Js.Obj command) {
        CompletableFuture<JsonObject> done = new CompletableFuture<>();
        later(done, () -> {
            if (!online) {
                done.completeExceptionally(failure("not_connected"));
                return;
            }
            JsonObject r = ask(command);
            JsonObject result = Js.obj(r, "result");
            long wish = Js.num(result, "wish", 0);
            CompletableFuture<Void> made = new CompletableFuture<>();
            wishes.put(wish, made);
            made.whenComplete((x, e) -> {
                if (e == null) {
                    done.complete(result);
                } else {
                    done.completeExceptionally(e instanceof TimeoutException ? failure("no_answer") : e);
                }
            });
            out(Js.obj(r, "out"));
            if (!made.isDone()) {
                made.orTimeout(CHANGE_MAX_S, TimeUnit.SECONDS).exceptionally(e -> {
                    keys.later(() -> wishes.remove(wish, made));
                    return null;
                });
            }
        });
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

    /** Why the library or the server does not do something. */
    private SocialText reason(String code) {
        if (refused != null && refused.code.equals(code)) {
            return refused;
        }
        return switch (code) { // these come from the library
            case "chat.outside" -> failure("group_outside").text;
            case "chat.no_device" -> failure("group_no_device").text;
            case "chat.no_identity" -> failure("group_no_identity").text;
            case "chat.keys_changed" -> failure("group_keys_changed").text;
            case "chat.own_keys" -> failure("group_own_keys").text;
            default -> code.isEmpty() ? failure("chat_refused").text : new SocialText(code, List.of(), code);
        };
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
                    refused = e == null ? null : SocialClient.SocialException.textOf(e);
                    run(answered(id, answer, e));
                    refused = null;
                }
            }));
        }
        for (JsonObject d : Js.list(out, "done", x -> x)) {
            CompletableFuture<Void> waiting = wishes.remove(Js.num(d, "wish", -1));
            String error = Js.str(d, "error", null);
            if (waiting != null && error == null) {
                waiting.complete(null);
            } else if (waiting != null) {
                waiting.completeExceptionally(new SocialClient.SocialException(reason(error)));
            }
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
        // one word for each chat, however much came
        Map<String, Line> newest = new LinkedHashMap<>();
        Set<String> mentioned = new HashSet<>();
        for (Line m : Js.list(out, "new", Line::read)) {
            newest.put(m.uuid, m);
            if (m.mentioned) {
                mentioned.add(m.uuid);
            }
        }
        newest.forEach((uuid, m) -> l.message(m, mentioned.contains(uuid)));
        strings(out, "check").forEach(keys::check);
        JsonObject failed = Js.obj(out, "failed");
        if (failed != null) {
            failed.entrySet().forEach(e -> l.failed(e.getKey(), reason(e.getValue().getAsString())));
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
            roster = null;
            return;
        }
        try {
            Chat c = chats.get(uuid);
            roster = c == null || !c.group ? null : Roster.read(Js.obj(ask(command("group").put("uuid", uuid)), "result"));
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
