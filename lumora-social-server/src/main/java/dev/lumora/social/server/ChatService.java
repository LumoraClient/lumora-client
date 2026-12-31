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
import java.util.concurrent.ThreadLocalRandom;

/**
 * Encrypted chats of two players and of groups, see {@code docs/social-e2ee/CHAT.md} and {@code GROUPS.md}. The server puts what
 * the devices send into one order for each chat and keeps it until every device has it. It can read none of it, and who belongs
 * to a group is up to the clients: what is checked here keeps the clients in step and spam away. The players of a group are in
 * {@link CircleService}.
 *
 * <p>Like a message of the old chat, an entry reaches nobody before it is stored.
 */
final class ChatService {
    static final String CAP = "e2ee.chat";
    static final int MESSAGE_MAX = 20 * 1024;
    static final int HANDSHAKE_MAX = 32 * 1024;
    /** In a group everybody new gets the keys of all others. */
    static final int GROUP_HANDSHAKE_MAX = 256 * 1024;
    private static final int GROUP = 32;
    private static final int ID = 16;
    private static final int MEMBERS_MAX = 2 * DeviceList.MAX_DEVICES;
    private static final int GROUP_MEMBERS_MAX = CircleService.MEMBERS_MAX * DeviceList.MAX_DEVICES;
    /** Devices that are asked one after the other to tidy up a group. */
    private static final int TIDY_MAX = 3;
    /** How long each of them has for it (changed by tests). */
    static long tidyMs = 15_000;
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

    /** Somebody has to bring a group up to date; until a commit comes. */
    private static final class Tidy {
        final Set<String> asked = new HashSet<>();
        long due;
        /** Something else has changed since the last one was asked. */
        boolean again;
        /** Who was asked last. */
        Hub.Client client;
        String uuid;
    }

    private final Hub hub;
    private final State state;
    // all of this is guarded by the hub's lock
    private final Map<String, ChatGroup> groups = new HashMap<>();
    private final Map<String, Tidy> tidying = new HashMap<>();
    /** Player to the direct chats with a group. */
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
        hub.circles.load(c.circles());
        c.groups().forEach(this::put);
        last = c.last();
    }

    private void put(String conv, ChatGroup g) {
        groups.put(conv, g);
        if (Conv.isDm(conv)) {
            both(conv).forEach(uuid -> chats.computeIfAbsent(uuid, k -> new HashSet<>()).add(conv));
        }
    }

    /** Everybody the chat belongs to. */
    private Collection<String> players(String conv) {
        return Conv.isDm(conv) ? both(conv) : hub.circles.members(conv);
    }

    /** The chats of a player that have a group. */
    private List<String> chats(String uuid) {
        List<String> all = new ArrayList<>(chats.getOrDefault(uuid, Set.of()));
        hub.circles.of(uuid).stream().map(Conv::group).filter(groups::containsKey).forEach(all::add);
        return all;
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
    private static Set<String> devicesArg(JsonObject o, String key, int max) {
        Set<String> out = new LinkedHashSet<>();
        JsonElement a = o.get(key);
        if (a == null || a.isJsonNull()) {
            return out;
        }
        if (!a.isJsonArray() || a.getAsJsonArray().size() > max) {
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

    private static boolean grouped(Hub.Request r) {
        return r.body().has("chat");
    }

    /** The chat with a player the account may write to, or of a group it is in. */
    private String chat(Hub.Request r) {
        if (grouped(r)) {
            return Conv.group(hub.circles.memberArg(r, "chat"));
        }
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
        String owner = hub.devices.owner(device);
        return owner != null && players(conv).contains(owner) && hub.devices.valid(owner, device);
    }

    /** What a request about a group costs, for each chat. */
    private void takeHandshake(String me, String conv) {
        if (Conv.isDm(conv)) {
            hub.limits.take(me, Conv.other(conv, me), Limit.RATE_CHAT_GROUPS_PLAYER);
        } else {
            hub.limits.take(me, Conv.groupId(conv), Limit.RATE_CHAT_GROUPS_GROUP);
        }
    }

    // ------------------------------------------------------------------ what a client has to know

    private Js.Obj state(Hub.Request r) {
        String device = device(r);
        String conv = chat(r);
        List<String> all = players(conv).stream().flatMap(uuid -> hub.devices.valid(uuid).stream()).toList();
        return hub.devices.later(r, () -> {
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
                Js.Obj answer = r.ok();
                if (!Conv.isDm(conv)) {
                    describe(answer, Conv.groupId(conv), members);
                }
                r.client().conn.send(answer.put("group", g == null ? JsonNull.INSTANCE : Js.prim(KeyFormat.text(g.id())))
                        .put("epoch", g == null ? 0 : g.epoch()).put("members", Js.array(List.copyOf(members), Js::prim))
                        .put("missing", Js.array(List.copyOf(supplied), Js::prim)).toString());
            }
        });
    }

    /** The players of a group, for the device that wants to bring it up to date. */
    private void describe(Js.Obj o, String id, Set<String> members) {
        Circle c = hub.circles.get(id);
        if (c == null) {
            throw new Hub.Refusal("group.not_found"); // deleted meanwhile
        }
        Set<String> inside = new HashSet<>();
        members.forEach(d -> inside.add(hub.devices.owner(d)));
        // whose devices are in it needs no proof any more
        List<Map.Entry<String, Circle.Member>> joins = c.members().entrySet().stream()
                .filter(m -> m.getValue().proof() != null && !inside.contains(m.getKey())).toList();
        Set<String> links = new LinkedHashSet<>(c.links().keySet());
        joins.forEach(m -> links.add(m.getValue().link()));
        o.put("owner", c.owner()).put("players", Js.array(List.copyOf(c.members().keySet()), uuid -> {
            DeviceList list = hub.devices.list(uuid);
            return Js.obj().put("uuid", uuid).put("generation", list == null ? 0 : list.generation())
                    .put("number", list == null ? 0 : list.number()).json();
        })).put("invited", Js.array(List.copyOf(c.invites().keySet()), Js::prim))
                .put("joins", Js.array(joins, m -> Js.obj().put("uuid", m.getKey()).put("sig", KeyFormat.text(m.getValue().proof())).json()))
                .put("links", Js.array(List.copyOf(links), Js::prim));
    }

    /**
     * Something is different about the group of a chat that no entry tells. The others only hear of it if they may see that this
     * player is there; whoever sends asks anyway or is refused.
     */
    private void tellChanged(String conv, String uuid) {
        if (!Conv.isDm(conv)) {
            hub.sendTo(players(conv).stream().filter(p -> p.equals(uuid) || hub.privacy.may(p, uuid, Key.ONLINE)).toList(),
                    CircleService.CAP, groupChanged(conv));
            return;
        }
        String other = Conv.other(conv, uuid);
        hub.sendTo(uuid, CAP, Js.op("mls.changed").put("uuid", other).toString());
        if (hub.privacy.may(other, uuid, Key.ONLINE) && hub.privacy.may(other, uuid, Key.MESSAGES)) {
            hub.sendTo(other, CAP, Js.op("mls.changed").put("uuid", uuid).toString());
        }
    }

    private static String groupChanged(String conv) {
        return Js.op("mls.changed").put("chat", Conv.groupId(conv)).toString();
    }

    // ------------------------------------------------------------------ groups of several players

    /** There are other players in the group, or others are invited. That everybody in it may see. */
    void circleChanged(String id) {
        String conv = Conv.group(id);
        if (groups.containsKey(conv)) {
            hub.sendTo(players(conv), CircleService.CAP, groupChanged(conv));
            tidy(conv);
        }
    }

    /** The player is not in the group any more; {@link CircleService} has it like that already. */
    void left(String id, String uuid) {
        String conv = Conv.group(id);
        ChatGroup g = groups.get(conv);
        if (g != null) {
            g.members().keySet().stream().filter(d -> hub.devices.owns(uuid, d)).forEach(d -> lose(conv, d));
        }
    }

    /** The store deletes the rest with the group. */
    void forgetGroup(String id) {
        groups.remove(Conv.group(id));
        tidying.remove(Conv.group(id));
    }

    /**
     * Asks one device of the group to bring it up to date, so that nobody has to wait for the next message. If none does, whoever
     * writes next has to do it anyway.
     */
    private void tidy(String conv) {
        Tidy t = tidying.get(conv);
        if (t == null) {
            tidying.put(conv, t = new Tidy());
            ask(conv, t);
        } else {
            t.again = true;
        }
    }

    /** The device that was asked is not there any more, and had no time to do it. */
    private boolean gone(Tidy t) {
        return t.client != null && !hub.sessions(t.uuid).contains(t.client);
    }

    private void ask(String conv, Tidy t) {
        if (gone(t)) {
            t.asked.remove(t.client.device);
        }
        List<Hub.Client> can = new ArrayList<>();
        if (t.asked.size() < TIDY_MAX) {
            Set<String> inside = receivers(conv, groups.get(conv).members());
            for (String uuid : players(conv)) {
                if (hub.privacy.invisible(uuid)) {
                    continue; // everybody would see that the player is there
                }
                for (Hub.Client c : hub.sessions(uuid)) {
                    if (c.line != null && c.line.live && c.caps.contains(CircleService.CAP) && !t.asked.contains(c.device)
                            && (inside.isEmpty() || inside.contains(c.device))) {
                        can.add(c);
                    }
                }
            }
        }
        if (can.isEmpty()) {
            tidying.remove(conv);
            return;
        }
        Hub.Client c = can.get(ThreadLocalRandom.current().nextInt(can.size()));
        t.asked.add(c.device);
        t.client = c;
        t.uuid = hub.devices.owner(c.device);
        t.due = System.currentTimeMillis() + tidyMs;
        c.conn.send(Js.op("mls.tidy").put("chat", Conv.groupId(conv)).toString());
    }

    /** Somebody has changed the group: that does everything there was to do when the device asked for its state. */
    private void tidied(String conv) {
        Tidy t = tidying.remove(conv);
        if (t != null && (t.again || groups.get(conv).members().containsValue(false))) {
            tidy(conv);
        }
    }

    /** Whether there is something to do that the server can see. */
    private boolean untidy(String conv) {
        Circle c = hub.circles.get(Conv.groupId(conv));
        Map<String, Boolean> members = groups.get(conv).members();
        if (c.owner() == null || receivers(conv, members).size() < members.size()) {
            return true;
        }
        Set<String> inside = new HashSet<>();
        members.keySet().forEach(d -> inside.add(hub.devices.owner(d)));
        return c.members().keySet().stream().anyMatch(uuid -> !inside.contains(uuid) && !hub.devices.valid(uuid).isEmpty());
    }

    // ------------------------------------------------------------------ groups

    private Js.Obj create(Hub.Request r) {
        String device = current(r);
        String id = grouped(r) ? Js.str(r.body(), "chat", "") : null;
        if (id != null && hub.circles.get(id) == null) {
            return found(r, device, id);
        }
        String conv = writable(r);
        JsonObject o = r.body();
        boolean two = id == null;
        byte[] group = bytesArg(o, "group", GROUP, GROUP);
        byte[] replaces = Js.str(o, "replaces", null) == null ? null : bytesArg(o, "replaces", GROUP, GROUP);
        Set<String> members = devicesArg(o, "members", two ? MEMBERS_MAX : GROUP_MEMBERS_MAX);
        ChatGroup old = groups.get(conv);
        // in a group of several players the devices that still have it let the others in
        if (!Arrays.equals(replaces, old == null ? null : old.id()) || !two && old != null && !receivers(conv, old.members()).isEmpty()) {
            return late(r, "chat.stale_epoch");
        }
        if (Arrays.equals(group, replaces) || !members.contains(device) || two && members.size() < 2) {
            throw invalid();
        }
        if (!members.stream().allMatch(d -> valid(conv, d))
                || two && members.stream().noneMatch(d -> hub.devices.valid(Conv.other(conv, r.me()), d))) {
            return late(r, "chat.rekey"); // one was blocked just now
        }
        CircleService.Change change = two ? null : hub.circles.plan(id, r.me(), null, Js.str(o, "owner", null));
        begin(r, conv, device, group, members, change);
        return Hub.ANSWERED;
    }

    /** A new group of several players; so far only with the devices of the one who makes it. */
    private Js.Obj found(Hub.Request r, String device, String id) {
        hub.accounts.checkMuted(r.me());
        byte[] group = bytesArg(r.body(), "group", GROUP, GROUP);
        Set<String> members = devicesArg(r.body(), "members", DeviceList.MAX_DEVICES);
        if (Js.str(r.body(), "replaces", null) != null || !members.contains(device)) {
            throw invalid();
        }
        Circle c = hub.circles.create(id, r.me());
        if (!members.stream().allMatch(d -> hub.devices.valid(r.me(), d))) {
            return late(r, "chat.rekey");
        }
        hub.limits.take(r.me(), Limit.RATE_GROUPS);
        begin(r, Conv.group(id), device, group, members, new CircleService.Change(c, null));
        return Hub.ANSWERED;
    }

    private void begin(Hub.Request r, String conv, String device, byte[] group, Set<String> members, CircleService.Change change) {
        byte[] id = bytesArg(r.body(), "id", ID, ID);
        // alone in a group nobody needs one
        byte[] welcome = members.size() < 2 ? new byte[1]
                : bytesArg(r.body(), "welcome", 1, Conv.isDm(conv) ? HANDSHAKE_MAX : GROUP_HANDSHAKE_MAX);
        takeHandshake(r.me(), conv);
        apply(conv, change);
        Map<String, Boolean> on = new LinkedHashMap<>();
        members.forEach(d -> on.put(d, true));
        ChatGroup g = new ChatGroup(group, 1, on);
        save(conv, g);
        confirm(r, conv, add(conv, device, g, 1, "welcome", id, welcome, null, members));
        tidied(conv);
    }

    /** What a change says about the players counts now. They hear of it once it is stored and before the entry of the change. */
    private void apply(String conv, CircleService.Change change) {
        if (change == null) {
            return;
        }
        String id = Conv.groupId(conv);
        if (change.next().equals(hub.circles.get(id))) {
            return;
        }
        hub.circles.save(id, change.next());
        Runnable tell = () -> {
            hub.circles.send(id);
            if (change.then() != null) {
                change.then().run();
            }
        };
        hub.whenStored(0, tell, tell);
    }

    private Js.Obj commit(Hub.Request r) {
        String device = current(r);
        String conv = writable(r);
        JsonObject o = r.body();
        byte[] id = bytesArg(o, "id", ID, ID);
        boolean two = Conv.isDm(conv);
        int bytes = two ? HANDSHAKE_MAX : GROUP_HANDSHAKE_MAX;
        int max = two ? MEMBERS_MAX : GROUP_MEMBERS_MAX;
        byte[] commit = bytesArg(o, "commit", 1, bytes);
        Set<String> add = devicesArg(o, "add", max);
        Set<String> remove = devicesArg(o, "remove", max);
        byte[] welcome = add.isEmpty() ? null : bytesArg(o, "welcome", 1, bytes);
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
        if (add.stream().anyMatch(members::containsKey) || members.size() + add.size() > max) {
            throw invalid();
        }
        if (!add.stream().allMatch(d -> valid(conv, d))) {
            return late(r, "chat.rekey");
        }
        CircleService.Change change = two ? null
                : hub.circles.plan(Conv.groupId(conv), r.me(), o.has("act") ? act(o) : null, Js.str(o, "owner", null));
        takeHandshake(r.me(), conv);
        apply(conv, change);
        add.forEach(d -> members.put(d, true));
        ChatGroup next = new ChatGroup(g.id(), g.epoch() + 1, members);
        save(conv, next);
        long n = add(conv, device, g, g.epoch(), "commit", id, commit, null, stay);
        if (welcome != null) {
            add(conv, device, next, next.epoch(), "welcome", id, welcome, null, add);
        }
        confirm(r, conv, n);
        tidied(conv);
        return Hub.ANSWERED;
    }

    private static JsonObject act(JsonObject o) {
        JsonObject act = Js.obj(o, "act");
        if (act == null) {
            throw invalid();
        }
        return act;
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
        String conv = grouped(r) ? chat(r) : Conv.dm(r.me(), Hub.uuidArg(r.body()));
        if (hub.privacy.invisible(r.me())) {
            return null;
        }
        ChatGroup g = groups.get(conv);
        if (g != null && Arrays.equals(bytesArg(r.body(), "group", GROUP, GROUP), g.id()) && g.members().getOrDefault(device, false)) {
            lose(conv, device);
            tellChanged(conv, r.me());
            tidyGroup(conv);
        }
        return null;
    }

    /** These devices of a player do not count any more. */
    void revoked(String uuid, Collection<String> devices) {
        for (String conv : devices.isEmpty() ? List.<String>of() : chats(uuid)) {
            for (String d : devices) {
                lose(conv, d);
            }
            tidyGroup(conv);
        }
        devices.forEach(acked::remove);
    }

    /** The devices of a player are others now, or one has packages for the first time. */
    void changed(String uuid) {
        for (String conv : chats(uuid)) {
            tellChanged(conv, uuid);
            if (!hub.privacy.invisible(uuid)) {
                tidyGroup(conv);
            }
        }
    }

    private void tidyGroup(String conv) {
        if (!Conv.isDm(conv) && groups.containsKey(conv)) {
            tidy(conv);
        }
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
        byte[] value = bytesArg(r.body(), "proof", Franking.VALUE, Franking.VALUE);
        ChatGroup g = groups.get(conv);
        String refusal = refusal(r.body(), g, device);
        if (refusal != null) {
            return late(r, refusal);
        }
        Set<String> to = receivers(conv, g.members());
        if (to.size() < g.members().size()) {
            return late(r, "chat.rekey"); // whoever is out must not be able to read it
        }
        confirm(r, conv, add(conv, device, g, g.epoch(), "message", id, data, value, to));
        return Hub.ANSWERED;
    }

    /** Refuses once everything the client may not know yet was sent to it: only then can it tell what is the matter. */
    private Js.Obj late(Hub.Request r, String code) {
        Runnable refuse = () -> r.client().conn.send(Hub.error(r.rid(), new Hub.Refusal(code)));
        hub.whenStored(0, refuse, refuse);
        return Hub.ANSWERED;
    }

    private long add(String conv, String device, ChatGroup g, long epoch, String kind, byte[] id, byte[] data, byte[] value,
                     Set<String> to) {
        long now = System.currentTimeMillis();
        last = Math.max(last + 1, now * 1000); // above everything clients know, also after an older copy of the data came back
        byte[] proof = value == null ? null : hub.franking.proof(value, conv, hub.devices.owner(device), now);
        ChatEntry e = new ChatEntry(last, conv, device, g.id(), epoch, kind, id, now, data, proof);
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
        Map<String, byte[]> texts = new HashMap<>(); // the same for all devices of a player, or of a group, but the one that sent it
        for (String uuid : players(e.conv())) {
            for (Hub.Client c : hub.sessions(uuid)) {
                if (c.line == null || !to.contains(c.device)) {
                    continue;
                }
                c.line.stored = e.n();
                if (c.line.live && e.n() > c.line.sent) {
                    c.line.sent = e.n();
                    if (c.device.equals(e.sender())) {
                        c.conn.send(push(e, uuid, c.device));
                    } else {
                        // one array for all connections: a commit of a large group is large, and it goes to hundreds
                        c.conn.queue(texts.computeIfAbsent(Conv.isDm(e.conv()) ? uuid : "", k -> WsServer.text(push(e, uuid, c.device))));
                    }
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
        boolean two = Conv.isDm(e.conv());
        Js.Obj o = Js.obj().put("n", e.n()).put(two ? "uuid" : "chat", two ? Conv.other(e.conv(), uuid) : Conv.groupId(e.conv()))
                .put("group", KeyFormat.text(e.group())).put("epoch", e.epoch()).put("kind", e.kind()).put("id", KeyFormat.text(e.id())).put("at", e.at());
        if (e.proof() != null) {
            o.put("proof", KeyFormat.text(e.proof()));
        }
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
            if (line.live && r.client().caps.contains(CircleService.CAP)) {
                // nobody was there who could do it
                hub.circles.of(r.me()).stream().map(Conv::group).filter(c -> groups.containsKey(c) && untidy(c)
                        && (!tidying.containsKey(c) || gone(tidying.get(c)))).forEach(c -> {
                            tidying.remove(c);
                            tidy(c);
                        });
            }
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
        String me = r.me();
        if (grouped(r)) {
            String conv = writable(r);
            hub.limits.take(me, Conv.groupId(conv), Limit.RATE_TYPING);
            byte[] text = WsServer.text(Js.op("typing").put("chat", Conv.groupId(conv)).put("uuid", me).toString());
            for (String p : players(conv)) {
                if (!p.equals(me) && hub.online(p) && hub.privacy.may(p, me, Key.ONLINE)) {
                    hub.sessions(p).stream().filter(c -> c.caps.contains(CircleService.CAP)).forEach(c -> c.conn.queue(text));
                }
            }
            return Hub.ANSWERED;
        }
        String other = Hub.uuidArg(r.body());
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
        long now = System.currentTimeMillis();
        for (String conv : List.copyOf(tidying.keySet())) {
            Tidy t = tidying.get(conv);
            if (t.due <= now || gone(t)) {
                ask(conv, t);
            }
        }
    }

    /** Off the lock. Must not throw, or the timer stops. */
    void forgetLate() {
        try {
            for (Persistence.Late l : hub.store.late(System.currentTimeMillis() - keepMs, waitingMax)) {
                synchronized (hub) {
                    lose(l.conv(), l.device());
                    tidyGroup(l.conv());
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.warn("Removing what waited too long failed: " + e.getClass().getName());
        }
    }

    // ------------------------------------------------------------------ export

    /** The encrypted chats of an account and what the store has of its entries, for the export. */
    JsonArray export(String uuid, List<ChatEntry> entries) {
        return Js.array(chats(uuid).stream().sorted().toList(), conv -> {
            ChatGroup g = groups.get(conv);
            return Js.obj().put("id", conv).put("with", Conv.isDm(conv) ? hub.accounts.profile(Conv.other(conv, uuid)).json() : null)
                    .put("group", KeyFormat.text(g.id())).put("epoch", g.epoch())
                    .put("devices", Js.array(g.members().keySet().stream().filter(d -> hub.devices.owns(uuid, d)).toList(), Js::prim))
                    .put("entries", Js.array(entries.stream().filter(e -> e.conv().equals(conv)).toList(), e -> Js.obj()
                            .put("at", e.at()).put("kind", e.kind()).put("size", e.data().length)
                            .put("sent", hub.devices.owns(uuid, e.sender())).json())).json();
        });
    }
}
