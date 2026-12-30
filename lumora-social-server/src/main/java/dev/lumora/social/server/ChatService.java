package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.Privacy.Key;
import dev.lumora.social.server.LimitService.Limit;
import dev.lumora.social.server.Persistence.ChatEntry;
import dev.lumora.social.server.Persistence.ChatGroup;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Encrypted direct chats, see {@code docs/social-e2ee/CHAT.md}. The server puts what the devices send into one order for each
 * chat and keeps it until every device has it. It can read none of it, and who belongs to a group is up to the clients: what is
 * checked here keeps the clients in step and spam away.
 *
 * <p>Like a message of the old chat, an entry reaches nobody before it is stored.
 */
final class ChatService {
    static final String CAP = "e2ee.chat";
    static final int MESSAGE_MAX = 4096;
    static final int HANDSHAKE_MAX = 32 * 1024;
    private static final int GROUP = 32;
    private static final int ID = 16;
    private static final int MEMBERS_MAX = 2 * DeviceList.MAX_DEVICES;
    private static final int PAGE = 200;
    private static final int PAGE_BYTES = 256 * 1024;
    /** How long something waits for a device (this and the next one are changed by tests). */
    static long keepMs = 30 * DeviceService.DAY;
    /** How much of one chat waits for a device. */
    static int waitingMax = 5000;

    /** What a connection of a device that asked for its entries has got; guarded by the hub's lock. */
    static final class Line {
        /** The last entry it was given. */
        private long sent;
        /** The last one that was stored for its device since it asked. */
        private long stored;
        /** It has everything older, so it gets what is new at once. */
        private boolean live;
    }

    private final Hub hub;
    private final State state;
    // all of this is guarded by the hub's lock
    private final Map<String, ChatGroup> groups = new HashMap<>();
    /** Player to the chats with a group. */
    private final Map<String, Set<String>> chats = new HashMap<>();
    /** Device to the last entry it confirmed since the server started. */
    private final Map<String, Long> acked = new HashMap<>();
    private long last;
    /** There is something for the store nobody waits for. */
    private boolean unsaved;

    ChatService(Hub hub) {
        this.hub = hub;
        this.state = hub.state;
        hub.onFor("mls.state", CAP, Limit.RATE_CHAT_QUERIES, this::state);
        hub.onFor("mls.create", CAP, Limit.RATE_CHAT_GROUPS, this::create);
        hub.onFor("mls.commit", CAP, Limit.RATE_CHAT_GROUPS, this::commit);
        hub.onFor("mls.send", CAP, Limit.RATE_CHAT, this::send);
        hub.onFor("mls.sync", CAP, Limit.RATE_CHAT_QUERIES, this::sync);
        hub.onFor("mls.ack", CAP, Limit.RATE_CHAT_QUERIES, this::ack);
        hub.onFor("mls.lost", CAP, Limit.RATE_CHAT_QUERIES, this::lost);
        hub.onFor("typing", CAP, null, this::typing);
    }

    /** Once, before anybody can sign in. */
    void load() throws IOException {
        Persistence.Chats c = hub.store.chats();
        c.groups().forEach(this::put);
        last = c.last();
    }

    private void put(String conv, ChatGroup g) {
        groups.put(conv, g);
        both(conv).forEach(uuid -> chats.computeIfAbsent(uuid, k -> new HashSet<>()).add(conv));
    }

    private static List<String> both(String conv) {
        return List.of(conv.substring(3, 35), conv.substring(36));
    }

    boolean has(String conv) {
        return groups.containsKey(conv);
    }

    // ------------------------------------------------------------------ arguments

    private static Hub.Refusal invalid() {
        return new Hub.Refusal("chat.invalid");
    }

    private static byte[] bytesArg(JsonObject o, String key, int min, int max) {
        byte[] b = KeyFormat.bytes(Js.str(o, key, null), min, max);
        if (b == null) {
            throw invalid();
        }
        return b;
    }

    /** Different devices, none if there is no such field. */
    private static Set<String> devicesArg(JsonObject o, String key) {
        Set<String> out = new LinkedHashSet<>();
        JsonElement a = o.get(key);
        if (a == null || a.isJsonNull()) {
            return out;
        }
        if (!a.isJsonArray() || a.getAsJsonArray().size() > MEMBERS_MAX) {
            throw invalid();
        }
        for (JsonElement e : a.getAsJsonArray()) {
            if (!e.isJsonPrimitive() || !KeyFormat.isId(e.getAsString()) || !out.add(e.getAsString())) {
                throw invalid();
            }
        }
        return out;
    }

    private static String device(Hub.Request r) {
        if (r.client().device == null) {
            throw new Hub.Refusal("device.not_signed_in");
        }
        return r.client().device;
    }

    /**
     * The device, if this is the connection that gets its entries. After another one asked for them, what is still on its way
     * here must not count any more: the client counts it as lost and sends it again.
     */
    private static String current(Hub.Request r) {
        String device = device(r);
        if (r.client().line == null) {
            throw new Hub.Refusal("chat.sync_first");
        }
        return device;
    }

    /** The chat with a player the account may write to. */
    private String chat(Hub.Request r) {
        String other = Hub.uuidArg(r.body());
        hub.conversations.checkMessages(r.me(), other);
        return Conv.dm(r.me(), other);
    }

    /** The same for something that reaches the other one. */
    private String writable(Hub.Request r) {
        hub.accounts.checkMuted(r.me());
        return chat(r);
    }

    private boolean valid(String conv, String device) {
        return both(conv).stream().anyMatch(uuid -> hub.devices.valid(uuid, device));
    }

    // ------------------------------------------------------------------ what a client has to know

    private Js.Obj state(Hub.Request r) {
        String device = device(r);
        String conv = chat(r);
        String other = Conv.other(conv, r.me());
        List<String> own = hub.devices.valid(r.me());
        List<String> theirs = hub.devices.valid(other);
        return hub.devices.later(r, () -> {
            List<String> all = new ArrayList<>(own);
            all.addAll(theirs);
            Set<String> supplied = hub.store.supplied(all, System.currentTimeMillis() - DeviceService.packageMs);
            synchronized (hub) {
                ChatGroup g = groups.get(conv);
                Set<String> members = new LinkedHashSet<>();
                if (g != null) {
                    g.members().forEach((d, on) -> {
                        if (on && valid(conv, d)) {
                            members.add(d);
                        }
                    });
                }
                supplied.removeIf(d -> members.contains(d) || d.equals(device) || !valid(conv, d));
                r.client().conn.send(r.ok().put("group", g == null ? JsonNull.INSTANCE : Js.prim(KeyFormat.text(g.id())))
                        .put("epoch", g == null ? 0 : g.epoch()).put("members", Js.array(List.copyOf(members), Js::prim))
                        .put("missing", Js.array(List.copyOf(supplied), Js::prim)).toString());
            }
        });
    }

    /**
     * Something is different about the group of a chat that no entry tells. The other player only hears of it if they may see
     * that this one is there; whoever sends asks anyway or is refused.
     */
    private void tellChanged(String conv, String uuid) {
        String other = Conv.other(conv, uuid);
        hub.sendTo(uuid, CAP, Js.op("mls.changed").put("uuid", other).toString());
        if (hub.privacy.may(other, uuid, Key.ONLINE) && hub.privacy.may(other, uuid, Key.MESSAGES)) {
            hub.sendTo(other, CAP, Js.op("mls.changed").put("uuid", uuid).toString());
        }
    }

    // ------------------------------------------------------------------ groups

    private Js.Obj create(Hub.Request r) {
        String device = current(r);
        String conv = writable(r);
        JsonObject o = r.body();
        byte[] id = bytesArg(o, "id", ID, ID);
        byte[] group = bytesArg(o, "group", GROUP, GROUP);
        byte[] welcome = bytesArg(o, "welcome", 1, HANDSHAKE_MAX);
        byte[] replaces = Js.str(o, "replaces", null) == null ? null : bytesArg(o, "replaces", GROUP, GROUP);
        Set<String> members = devicesArg(o, "members");
        String other = Conv.other(conv, r.me());
        ChatGroup old = groups.get(conv);
        if (!Arrays.equals(replaces, old == null ? null : old.id())) {
            return late(r, "chat.stale_epoch");
        }
        if (Arrays.equals(group, replaces) || !members.contains(device) || members.size() < 2) {
            throw invalid();
        }
        if (!members.stream().allMatch(d -> valid(conv, d)) || members.stream().noneMatch(d -> hub.devices.valid(other, d))) {
            return late(r, "chat.rekey"); // one was blocked just now
        }
        hub.limits.take(r.me(), other, Limit.RATE_CHAT_GROUPS_PLAYER);
        Map<String, Boolean> on = new LinkedHashMap<>();
        members.forEach(d -> on.put(d, true));
        ChatGroup g = new ChatGroup(group, 1, on);
        save(conv, g);
        long n = add(conv, device, g, 1, "welcome", id, welcome, members);
        confirm(r, conv, n);
        return Hub.ANSWERED;
    }

    private Js.Obj commit(Hub.Request r) {
        String device = current(r);
        String conv = writable(r);
        JsonObject o = r.body();
        byte[] id = bytesArg(o, "id", ID, ID);
        byte[] commit = bytesArg(o, "commit", 1, HANDSHAKE_MAX);
        Set<String> add = devicesArg(o, "add");
        Set<String> remove = devicesArg(o, "remove");
        byte[] welcome = add.isEmpty() ? null : bytesArg(o, "welcome", 1, HANDSHAKE_MAX);
        ChatGroup g = groups.get(conv);
        String refusal = refusal(o, g, device);
        if (refusal != null) {
            return late(r, refusal);
        }
        Map<String, Boolean> members = new LinkedHashMap<>(g.members());
        if (!members.keySet().containsAll(remove) || remove.contains(device)) {
            throw invalid();
        }
        members.keySet().removeAll(remove);
        Set<String> stay = receivers(conv, members);
        if (add.stream().anyMatch(members::containsKey) || members.size() + add.size() > MEMBERS_MAX) {
            throw invalid();
        }
        if (!add.stream().allMatch(d -> valid(conv, d))) {
            return late(r, "chat.rekey");
        }
        hub.limits.take(r.me(), Conv.other(conv, r.me()), Limit.RATE_CHAT_GROUPS_PLAYER);
        add.forEach(d -> members.put(d, true));
        ChatGroup next = new ChatGroup(g.id(), g.epoch() + 1, members);
        save(conv, next);
        long n = add(conv, device, g, g.epoch(), "commit", id, commit, stay);
        if (welcome != null) {
            add(conv, device, next, next.epoch(), "welcome", id, welcome, add);
        }
        confirm(r, conv, n);
        return Hub.ANSWERED;
    }

    /** Why a device may not send into the group now, or null. */
    private static String refusal(JsonObject o, ChatGroup g, String device) {
        byte[] group = bytesArg(o, "group", GROUP, GROUP);
        if (g == null || !Arrays.equals(group, g.id()) || Js.num(o, "epoch", -1) != g.epoch()) {
            return "chat.stale_epoch";
        }
        return g.members().getOrDefault(device, false) ? null : "chat.not_member";
    }

    /** The members that still get something. */
    private Set<String> receivers(String conv, Map<String, Boolean> members) {
        Set<String> out = new LinkedHashSet<>();
        members.forEach((d, on) -> {
            if (on && valid(conv, d)) {
                out.add(d);
            }
        });
        return out;
    }

    private void save(String conv, ChatGroup g) {
        put(conv, g);
        hub.store.saveGroup(conv, g);
    }

    /** The device gets nothing more of this chat until somebody lets it in again. */
    private void lose(String conv, String device) {
        ChatGroup g = groups.get(conv);
        if (g != null && g.members().getOrDefault(device, false)) {
            Map<String, Boolean> members = new LinkedHashMap<>(g.members());
            members.put(device, false);
            save(conv, new ChatGroup(g.id(), g.epoch(), members));
        }
        hub.store.dropEntries(conv, device, last);
        unsaved = true;
    }

    /** Not while the player is invisible: that the group is another one now would tell. The device says it again next time. */
    private Js.Obj lost(Hub.Request r) {
        String device = current(r);
        String conv = Conv.dm(r.me(), Hub.uuidArg(r.body()));
        if (hub.privacy.invisible(r.me())) {
            return null;
        }
        ChatGroup g = groups.get(conv);
        if (g != null && Arrays.equals(bytesArg(r.body(), "group", GROUP, GROUP), g.id()) && g.members().getOrDefault(device, false)) {
            lose(conv, device);
            tellChanged(conv, r.me());
        }
        return null;
    }

    /** These devices of a player do not count any more. */
    void revoked(String uuid, Collection<String> devices) {
        for (String conv : chats.getOrDefault(uuid, Set.of())) {
            for (String d : devices) {
                lose(conv, d);
            }
        }
        devices.forEach(acked::remove);
    }

    /** The devices of a player are others now, or one has packages for the first time. */
    void changed(String uuid) {
        chats.getOrDefault(uuid, Set.of()).forEach(conv -> tellChanged(conv, uuid));
    }

    /** The store deletes the rest with the account. */
    void forgetAccount(String uuid) {
        for (String conv : chats.getOrDefault(uuid, Set.of())) {
            groups.remove(conv);
            String other = Conv.other(conv, uuid);
            Set<String> l = chats.get(other);
            if (l != null) {
                l.remove(conv);
            }
        }
        chats.remove(uuid);
    }

    // ------------------------------------------------------------------ entries

    private Js.Obj send(Hub.Request r) {
        String device = current(r);
        String conv = writable(r);
        byte[] id = bytesArg(r.body(), "id", ID, ID);
        byte[] data = bytesArg(r.body(), "data", 1, MESSAGE_MAX);
        ChatGroup g = groups.get(conv);
        String refusal = refusal(r.body(), g, device);
        if (refusal != null) {
            return late(r, refusal);
        }
        Set<String> to = receivers(conv, g.members());
        if (to.size() < g.members().size()) {
            return late(r, "chat.rekey"); // whoever is out must not be able to read it
        }
        confirm(r, conv, add(conv, device, g, g.epoch(), "message", id, data, to));
        return Hub.ANSWERED;
    }

    /** Refuses once everything the client may not know yet was sent to it: only then can it tell what is the matter. */
    private Js.Obj late(Hub.Request r, String code) {
        Runnable refuse = () -> r.client().conn.send(Hub.error(r.rid(), new Hub.Refusal(code)));
        hub.whenStored(0, refuse, refuse);
        return Hub.ANSWERED;
    }

    private long add(String conv, String device, ChatGroup g, long epoch, String kind, byte[] id, byte[] data, Set<String> to) {
        long now = System.currentTimeMillis();
        last = Math.max(last + 1, now * 1000); // above everything clients know, also after an older copy of the data came back
        ChatEntry e = new ChatEntry(last, conv, device, g.id(), epoch, kind, id, now, data);
        hub.store.addEntry(e, to);
        hub.whenStored(e.n(), () -> deliver(e, to), () -> Log.warn("An entry of a chat was not stored"));
        return e.n();
    }

    /** Answers after {@link #deliver}, so the client knows its own entry by then. */
    private void confirm(Hub.Request r, String conv, long n) {
        ChatGroup g = groups.get(conv);
        hub.whenStored(n, () -> r.client().conn.send(r.ok().put("n", n).toString()), () -> {
            if (groups.get(conv) == g && !g.members().isEmpty()) {
                // nobody has what made the group as it is now: whoever sends next makes a new one
                Map<String, Boolean> none = new LinkedHashMap<>(g.members());
                none.replaceAll((d, on) -> false);
                save(conv, new ChatGroup(g.id(), g.epoch(), none));
                unsaved = true;
            }
            r.client().conn.send(Hub.error(r.rid(), new Hub.Refusal("server.internal")));
        });
    }

    private void deliver(ChatEntry e, Set<String> to) {
        Map<String, String> texts = new HashMap<>(); // the same for all devices of a player but the one that sent it
        for (String uuid : both(e.conv())) {
            for (Hub.Client c : hub.sessions(uuid)) {
                if (c.line == null || !to.contains(c.device)) {
                    continue;
                }
                c.line.stored = e.n();
                if (c.line.live && e.n() > c.line.sent) {
                    c.line.sent = e.n();
                    c.conn.send(c.device.equals(e.sender()) ? push(e, uuid, c.device)
                            : texts.computeIfAbsent(uuid, k -> push(e, k, c.device)));
                }
            }
        }
    }

    private static String push(ChatEntry e, String uuid, String device) {
        JsonObject o = json(e, uuid, device);
        o.addProperty("op", "mls.entry");
        return o.toString();
    }

    private static JsonObject json(ChatEntry e, String uuid, String device) {
        Js.Obj o = Js.obj().put("n", e.n()).put("uuid", Conv.other(e.conv(), uuid)).put("group", KeyFormat.text(e.group()))
                .put("epoch", e.epoch()).put("kind", e.kind()).put("id", KeyFormat.text(e.id())).put("at", e.at());
        return (device.equals(e.sender()) ? o : o.put("data", KeyFormat.text(e.data()))).json();
    }

    /**
     * What waits for the device, page by page: the client confirms one and asks again while there is more. Then it gets what is
     * new by itself. What the device sent over another connection is stored by then and part of it, or it never counts.
     */
    private Js.Obj sync(Hub.Request r) {
        String device = device(r);
        Hub.Client c = r.client();
        for (Hub.Client x : hub.sessions(r.me())) {
            if (x != c && device.equals(x.device)) {
                x.line = null;
            }
        }
        Line line = new Line();
        line.sent = c.line == null ? 0 : c.line.sent;
        c.line = line;
        Runnable read = () -> {
            try {
                hub.devices.later(r, () -> page(r, device, line));
            } catch (Hub.Refusal e) {
                c.conn.send(Hub.error(r.rid(), e));
            }
        };
        hub.whenStored(0, read, read);
        return Hub.ANSWERED;
    }

    private void page(Hub.Request r, String device, Line line) throws IOException {
        long from;
        synchronized (hub) {
            from = acked.getOrDefault(device, 0L);
        }
        Persistence.Page p = hub.store.entries(device, from, PAGE, PAGE_BYTES);
        synchronized (hub) {
            if (r.client().line != line) {
                throw new Hub.Refusal("chat.sync_first");
            }
            long to = p.entries().isEmpty() ? from : p.entries().get(p.entries().size() - 1).n();
            line.sent = Math.max(line.sent, to);
            boolean more = p.more() || line.stored > to; // stored while the page was read
            line.live = !more;
            r.client().conn.send(r.ok().put("entries", Js.array(p.entries(), e -> json(e, r.me(), device))).put("more", more).toString());
        }
    }

    private Js.Obj ack(Hub.Request r) {
        String device = current(r);
        // never more than it was given: a wrong number would hide what comes next
        long n = Math.min(Js.num(r.body(), "n", 0), r.client().line.sent);
        if (n > acked.getOrDefault(device, 0L)) {
            acked.put(device, n);
            hub.store.ackEntries(device, n);
            unsaved = true;
        }
        return Hub.ANSWERED;
    }

    private Js.Obj typing(Hub.Request r) {
        String other = Hub.uuidArg(r.body());
        String me = r.me();
        hub.accounts.checkMuted(me);
        if (hub.privacy.messageRefusal(me, other) == null && hub.privacy.may(other, me, Key.ONLINE)) {
            hub.limits.take(me, other, Limit.RATE_TYPING);
            hub.sendTo(other, CAP, Js.op("typing").put("uuid", me).toString());
        }
        return Hub.ANSWERED; // nobody learns why it was not passed on
    }

    // ------------------------------------------------------------------ regularly

    /** Every second: what nobody waits for is written together. */
    void run() {
        if (unsaved) {
            unsaved = false;
            Runnable nothing = () -> {
            };
            hub.whenStored(0, nothing, nothing);
        }
    }

    /** Off the lock. Must not throw, or the timer stops. */
    void forgetLate() {
        try {
            for (Persistence.Late l : hub.store.late(System.currentTimeMillis() - keepMs, waitingMax)) {
                synchronized (hub) {
                    lose(l.conv(), l.device());
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.warn("Removing what waited too long failed: " + e.getClass().getName());
        }
    }

    // ------------------------------------------------------------------ export

    /** The encrypted chats of an account and what the store has of its entries, for the export. */
    JsonArray export(String uuid, List<ChatEntry> entries) {
        return Js.array(chats.getOrDefault(uuid, Set.of()).stream().sorted().toList(), conv -> {
            ChatGroup g = groups.get(conv);
            return Js.obj().put("id", conv).put("with", hub.accounts.profile(Conv.other(conv, uuid)).json())
                    .put("group", KeyFormat.text(g.id())).put("epoch", g.epoch())
                    .put("devices", Js.array(g.members().keySet().stream().filter(d -> hub.devices.owns(uuid, d)).toList(), Js::prim))
                    .put("entries", Js.array(entries.stream().filter(e -> e.conv().equals(conv)).toList(), e -> Js.obj()
                            .put("at", e.at()).put("kind", e.kind()).put("size", e.data().length)
                            .put("sent", hub.devices.owns(uuid, e.sender())).json())).json();
        });
    }
}
