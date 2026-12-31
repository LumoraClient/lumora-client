package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.Notice.Kind;
import dev.lumora.social.server.LimitService.Limit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Who is in which encrypted group, see {@code docs/social-e2ee/GROUPS.md}. The members keep a list of their own and believe
 * none of this: the server can keep somebody out but let nobody in. What the list has to say about a change comes with a commit
 * of the chat ({@link #plan}), so both change together or not at all.
 */
final class CircleService {
    static final String CAP = "e2ee.groups";
    /** What the list of the members has room for. */
    static final int MEMBERS_MAX = 100;
    private static final int ROLES_MAX = 12;
    private static final int LINKS_MAX = 10;
    private static final int PREVIEW_MAX = 2048;
    private static final int LOOKUP = 32;
    private static final int PROOF = 64;
    /** Invitations one player can have waiting. */
    private static final int INVITES_MAX = 50;
    /** How long an invitation can be accepted (this and the next one are changed by tests). */
    static long inviteMs = 7 * DeviceService.DAY;
    static long linkMs = 30 * DeviceService.DAY;

    /** A group as it is after a change, and whom to tell then. */
    record Change(Circle next, Runnable then) {
    }

    private final Hub hub;
    // all of this is guarded by the hub's lock
    private final Map<String, Circle> circles = new HashMap<>();
    /** Player to the groups. */
    private final Map<String, Set<String>> of = new HashMap<>();
    /** Player to the groups they may come into. */
    private final Map<String, Set<String>> invited = new HashMap<>();
    /** Link to the group. */
    private final Map<String, String> links = new HashMap<>();

    CircleService(Hub hub) {
        this.hub = hub;
        Limit rate = Limit.RATE_GROUP_CHANGES;
        hub.onFor("group.accept", CAP, rate, this::accept);
        hub.onFor("group.decline", CAP, rate, r -> {
            String id = idArg(r.body());
            Circle c = circles.get(id);
            answered(r.me(), c == null ? null : c.invites().get(r.me()));
            uninvite(id, r.me());
            return null;
        });
        hub.onFor("group.uninvite", CAP, rate, this::uninvite);
        hub.onFor("group.link.open", CAP, Limit.RATE_LINKS, this::open);
        hub.onFor("group.link.join", CAP, Limit.RATE_LINKS, this::join);
    }

    /** Once, before anybody can sign in. */
    void load(Map<String, Circle> stored) {
        stored.forEach(this::put);
    }

    // ------------------------------------------------------------------ who is where

    /** The group, or null. */
    Circle get(String id) {
        return id == null ? null : circles.get(id);
    }

    boolean has(String conv) {
        return Conv.isEncryptedGroup(conv) && circles.containsKey(Conv.groupId(conv));
    }

    boolean member(String conv, String uuid) {
        return Conv.isEncryptedGroup(conv) && of.getOrDefault(uuid, Set.of()).contains(Conv.groupId(conv));
    }

    Set<String> of(String uuid) {
        return of.getOrDefault(uuid, Set.of());
    }

    /** Whether both are in a group: then they need the keys of each other. */
    boolean together(String a, String b) {
        Set<String> theirs = of(b);
        return of(a).stream().anyMatch(theirs::contains);
    }

    static boolean isId(String id) {
        return Conv.isEncryptedGroup("g:" + id);
    }

    private static String idArg(JsonObject o) {
        String id = Js.str(o, "id", "");
        if (!isId(id)) {
            throw notFound();
        }
        return id;
    }

    private static Hub.Refusal notFound() {
        return new Hub.Refusal("group.not_found");
    }

    private static Hub.Refusal invalid() {
        return new Hub.Refusal("chat.invalid");
    }

    /** The ID of a group a request is about. It looks the same to outsiders whether it exists or not. */
    String memberArg(Hub.Request r, String key) {
        String id = Js.str(r.body(), key, "");
        if (!of(r.me()).contains(id)) {
            throw notFound();
        }
        return id;
    }

    private static void ensure(boolean may) {
        if (!may) {
            throw new Hub.Refusal("group.forbidden");
        }
    }

    // ------------------------------------------------------------------ changes

    private void put(String id, Circle c) {
        Circle before = circles.put(id, c);
        if (before != null) {
            forget(id, before);
        }
        c.members().keySet().forEach(u -> of.computeIfAbsent(u, k -> new LinkedHashSet<>()).add(id));
        c.invites().keySet().forEach(u -> invited.computeIfAbsent(u, k -> new LinkedHashSet<>()).add(id));
        c.links().keySet().forEach(l -> links.put(l, id));
    }

    private void forget(String id, Circle c) {
        c.members().keySet().forEach(u -> drop(of, u, id));
        c.invites().keySet().forEach(u -> drop(invited, u, id));
        c.links().keySet().forEach(links::remove);
    }

    private static void drop(Map<String, Set<String>> all, String uuid, String id) {
        Set<String> l = all.get(uuid);
        if (l != null && l.remove(id) && l.isEmpty()) {
            all.remove(uuid);
        }
    }

    /** From now on the group is like this; written together with what the chat has for the store. */
    void save(String id, Circle c) {
        put(id, c);
        hub.store.saveCircle(id, c);
        stored();
    }

    private void stored() {
        hub.changed();
        hub.writeStateNext(); // a member may be so new that the account is not stored yet
    }

    /** A new group of one player, not saved yet. */
    Circle create(String id, String me) {
        // one with the ID of a player would look like the chat with them
        if (!isId(id) || circles.containsKey(id) || hub.state.users.containsKey(id)) {
            throw invalid();
        }
        room(me, "group.too_many", hub.limits.text(Limit.GROUPS));
        return Circle.of(me, System.currentTimeMillis());
    }

    /** Refused if the player is in as many groups as possible. */
    private void room(String uuid, String code, String arg) {
        if (hub.groups.of(uuid).size() + of(uuid).size() >= hub.limits.get(Limit.GROUPS)) {
            throw new Hub.Refusal(code, arg);
        }
    }

    private void room(Circle c) {
        long max = Math.min(MEMBERS_MAX, hub.limits.get(Limit.GROUP_MEMBERS));
        if (c.members().size() + c.invites().size() >= max) {
            throw new Hub.Refusal("group.full", String.valueOf(max));
        }
    }

    /**
     * The group after what a commit says it changes. Nothing has happened yet, except that a change that is not allowed is
     * refused.
     *
     * @param act   the change, or null
     * @param owner who follows an owner that is gone, or null
     */
    Change plan(String id, String me, JsonObject act, String owner) {
        Circle c = circles.get(id);
        Circle.Draft d = c.edit();
        Runnable then = null;
        if (act != null) {
            if (act.size() != 1) {
                throw invalid();
            }
            String what = act.keySet().iterator().next();
            switch (what) {
                case "info" -> ensure(c.may(me, Circle.INFO));
                case "invite" -> then = invite(id, c, d, me, player(act, what));
                case "role" -> role(c, d, me, Js.obj(act, what));
                case "roles" -> roles(c, d, me, act.get(what));
                case "link" -> link(c, d, me, Js.obj(act, what));
                case "unlink" -> {
                    ensure(c.may(me, Circle.LINKS));
                    d.links.remove(Js.str(act, what, ""));
                }
                case "owner" -> {
                    String next = player(act, what);
                    ensure(me.equals(c.owner()));
                    if (next.equals(me) || !c.members().containsKey(next)) {
                        throw new Hub.Refusal("group.not_possible");
                    }
                    d.owner = next;
                    d.members.compute(me, (k, m) -> m.as(Circle.ADMIN));
                    d.members.compute(next, (k, m) -> m.as(Circle.OWNER));
                }
                default -> throw invalid();
            }
        }
        if (owner != null && !owner.equals(c.owner())) {
            // the members know who follows. That it is one with the most rights the server can see too
            int most = c.members().keySet().stream().mapToInt(u -> Integer.bitCount(c.rights(u))).max().orElse(0);
            if (c.owner() != null || !c.members().containsKey(owner) || Integer.bitCount(c.rights(owner)) < most) {
                throw new Hub.Refusal("chat.stale_epoch");
            }
            d.owner = owner;
            d.members.compute(owner, (k, m) -> m.as(Circle.OWNER));
        }
        return new Change(d.done(), then);
    }

    private static String player(JsonObject o, String key) {
        String u = Js.str(o, key, "");
        if (!isId(u)) {
            throw invalid();
        }
        return u;
    }

    private Runnable invite(String id, Circle c, Circle.Draft d, String me, String target) {
        ensure(c.may(me, Circle.INVITE));
        String refusal = hub.privacy.groupRefusal(me, target);
        if (refusal != null) {
            throw refusal.equals("group.friends_only") ? new Hub.Refusal(refusal)
                    : new Hub.Refusal(refusal, hub.accounts.profile(target).name);
        }
        String name = hub.accounts.profile(target).name;
        if (c.members().containsKey(target)) {
            throw new Hub.Refusal("group.already_member", name);
        }
        Circle.Invite before = c.invites().get(target);
        if (before == null) {
            room(c);
            room(target, "group.player_in_too_many", name);
            if (invited.getOrDefault(target, Set.of()).size() >= INVITES_MAX) {
                throw new Hub.Refusal("group.player_in_too_many", name);
            }
        }
        d.invites.put(target, new Circle.Invite(me, before == null ? Circle.MEMBER : before.role(), System.currentTimeMillis() + inviteMs));
        return () -> {
            Circle now = circles.get(id);
            if (now != null && now.invites().containsKey(target)) {
                if (before == null) {
                    hub.notices.add(target, Kind.GROUP_INVITE, me);
                }
                hub.sendTo(target, CAP, Js.op("group.invite").put("invite", invite(id, now, target)).toString());
            }
        };
    }

    private static void role(Circle c, Circle.Draft d, String me, JsonObject o) {
        String target = player(o == null ? new JsonObject() : o, "uuid");
        int role = (int) Js.num(o, "role", -1);
        Circle.Member m = c.members().get(target);
        Circle.Invite i = c.invites().get(target);
        if (role == Circle.OWNER || !c.roles().containsKey(role) || m == null && i == null) {
            throw new Hub.Refusal("group.role_missing");
        }
        int before = m == null ? i.role() : m.role();
        ensure(c.may(me, Circle.ROLES) && !target.equals(me) && !target.equals(c.owner()) && c.over(me, c.rights(before))
                && c.over(me, c.rights(role)));
        if (m == null) {
            d.invites.put(target, i.as(role));
        } else {
            d.members.put(target, m.as(role));
        }
    }

    private void roles(Circle c, Circle.Draft d, String me, JsonElement all) {
        ensure(c.may(me, Circle.ROLES));
        Map<Integer, Integer> next = new TreeMap<>();
        if (all == null || !all.isJsonArray() || all.getAsJsonArray().size() > 256) {
            throw invalid();
        }
        for (JsonElement e : all.getAsJsonArray()) {
            JsonArray pair = e.isJsonArray() && e.getAsJsonArray().size() == 2 ? e.getAsJsonArray() : new JsonArray();
            int id = pair.isEmpty() ? -1 : number(pair.get(0), 255);
            int rights = pair.isEmpty() ? -1 : number(pair.get(1), Circle.ALL);
            if (id < 0 || rights < 0 || next.put(id, rights) != null) {
                throw invalid();
            }
        }
        long max = Math.min(ROLES_MAX, hub.limits.get(Limit.GROUP_ROLES));
        if (next.size() > max && next.size() > c.roles().size()) {
            throw new Hub.Refusal("group.too_many_roles", String.valueOf(max));
        }
        if (next.getOrDefault(Circle.OWNER, 0) != Circle.ALL
                || !next.keySet().containsAll(List.of(Circle.ADMIN, Circle.MODERATOR, Circle.MEMBER))) {
            throw invalid();
        }
        Set<Integer> ids = new TreeSet<>(c.roles().keySet());
        ids.addAll(next.keySet());
        for (int id : ids) {
            Integer old = c.roles().get(id);
            Integer now = next.get(id);
            ensure(Objects.equals(old, now) || (old == null || c.over(me, old)) && (now == null || c.over(me, now)));
        }
        d.roles.clear();
        d.roles.putAll(next);
        d.members.replaceAll((u, m) -> next.containsKey(m.role()) ? m : m.as(Circle.MEMBER));
        d.invites.replaceAll((u, i) -> next.containsKey(i.role()) ? i : i.as(Circle.MEMBER));
    }

    /** A small number, or -1. */
    private static int number(JsonElement e, int max) {
        try {
            int n = e.isJsonPrimitive() ? e.getAsInt() : -1;
            return n <= max ? n : -1;
        } catch (NumberFormatException x) {
            return -1;
        }
    }

    private void link(Circle c, Circle.Draft d, String me, JsonObject o) {
        ensure(c.may(me, Circle.LINKS));
        long now = System.currentTimeMillis();
        String link = o == null ? "" : Js.str(o, "id", "");
        byte[] data = o == null ? null : KeyFormat.bytes(Js.str(o, "data", null), 1, PREVIEW_MAX);
        long uses = o == null ? -1 : Js.num(o, "uses", 0);
        if (!isId(link) || links.containsKey(link) || data == null || uses < 0 || uses > 1000) {
            throw invalid();
        }
        d.links.values().removeIf(l -> !l.open(now));
        if (d.links.size() >= LINKS_MAX) {
            throw new Hub.Refusal("group.too_many_links", String.valueOf(LINKS_MAX));
        }
        long until = Math.min(Js.num(o, "until", 0), now + linkMs);
        if (until <= now) {
            throw invalid();
        }
        d.links.put(link, new Circle.Link(me, data, (int) uses, 0, until));
    }

    // ------------------------------------------------------------------ coming

    private Js.Obj accept(Hub.Request r) {
        String id = idArg(r.body());
        String me = r.me();
        Circle c = circles.get(id);
        Circle.Invite i = c == null ? null : c.invites().get(me);
        if (i == null || i.until() <= System.currentTimeMillis()) {
            throw new Hub.Refusal("group.invite_gone");
        }
        room(me, "group.too_many", hub.limits.text(Limit.GROUPS));
        Circle.Draft d = c.edit();
        d.invites.remove(me);
        d.members.put(me, new Circle.Member(i.role(), System.currentTimeMillis(), null, null));
        come(id, d.done(), me);
        answered(me, i);
        return null;
    }

    /** What the group is called the client finds out itself, with the code. */
    private Js.Obj open(Hub.Request r) {
        String link = lookup(r.body());
        String id = links.get(link);
        Circle.Link l = open(id, link);
        return r.ok().put("id", id).put("data", KeyFormat.text(l.data())).put("members", circles.get(id).members().size())
                .put("member", of(r.me()).contains(id));
    }

    private Js.Obj join(Hub.Request r) {
        String link = lookup(r.body());
        String id = links.get(link);
        String me = r.me();
        byte[] proof = KeyFormat.bytes(Js.str(r.body(), "sig", null), PROOF, PROOF);
        if (proof == null) {
            throw invalid();
        }
        Circle.Link l = open(id, link);
        if (of(me).contains(id)) {
            return r.ok().put("id", id);
        }
        Circle c = circles.get(id);
        Circle.Invite i = c.invites().get(me);
        if (i == null) {
            room(c);
        }
        room(me, "group.too_many", hub.limits.text(Limit.GROUPS));
        Circle.Draft d = c.edit();
        d.invites.remove(me);
        d.links.put(link, new Circle.Link(l.by(), l.data(), l.uses(), l.used() + 1, l.until()));
        d.links.values().removeIf(x -> !x.open(System.currentTimeMillis()));
        d.members.put(me, new Circle.Member(i == null ? Circle.MEMBER : i.role(), System.currentTimeMillis(), link, proof));
        come(id, d.done(), me);
        answered(me, i);
        return r.ok().put("id", id);
    }

    /** The ID of the link: all the server keeps of what is sent here. */
    private static String lookup(JsonObject o) {
        byte[] lookup = KeyFormat.bytes(Js.str(o, "lookup", null), LOOKUP, LOOKUP);
        if (lookup == null) {
            throw invalid();
        }
        return HexFormat.of().formatHex(Arrays.copyOf(KeyFormat.sha256(lookup), 16));
    }

    private Circle.Link open(String id, String link) {
        Circle.Link l = id == null ? null : circles.get(id).links().get(link);
        if (l == null || !l.open(System.currentTimeMillis())) {
            throw new Hub.Refusal("group.link_gone");
        }
        return l;
    }

    /** Somebody belongs to the group now. Their devices are let in by one that is in it. */
    private void come(String id, Circle next, String uuid) {
        boolean asked = circles.get(id).invites().containsKey(uuid);
        save(id, next);
        send(id);
        if (asked) {
            gone(id, uuid);
        }
        hub.chat.circleChanged(id);
    }

    // ------------------------------------------------------------------ going

    private Js.Obj uninvite(Hub.Request r) {
        String id = memberArg(r, "id");
        ensure(circles.get(id).may(r.me(), Circle.INVITE));
        String other = Hub.uuidArg(r.body());
        Circle.Invite i = circles.get(id).invites().get(other);
        uninvite(id, other);
        if (i != null && i.by() != null) {
            hub.notices.takeBack(other, Kind.GROUP_INVITE, i.by());
        }
        return null;
    }

    private void answered(String me, Circle.Invite i) {
        if (i != null && i.by() != null) {
            hub.notices.answered(me, Kind.GROUP_INVITE, i.by());
        }
    }

    private void uninvite(String id, String uuid) {
        Circle c = circles.get(id);
        if (c == null || !c.invites().containsKey(uuid)) {
            return; // it is like that already
        }
        Circle.Draft d = c.edit();
        d.invites.remove(uuid);
        save(id, d.done());
        send(id);
        gone(id, uuid);
        hub.chat.circleChanged(id);
    }

    /** An invitation that cannot be accepted any more. */
    private void gone(String id, String uuid) {
        hub.sendTo(uuid, CAP, Js.op("group.invite.gone").put("id", id).toString());
    }

    Js.Obj kick(Hub.Request r) {
        String id = memberArg(r, "id");
        Circle c = circles.get(id);
        String target = Hub.uuidArg(r.body());
        if (!c.members().containsKey(target) || target.equals(r.me())) {
            throw new Hub.Refusal("group.not_possible");
        }
        ensure(c.may(r.me(), Circle.KICK) && !target.equals(c.owner()) && c.over(r.me(), c.rights(target)));
        remove(id, target, "kicked");
        return null;
    }

    Js.Obj leave(Hub.Request r) {
        remove(memberArg(r, "id"), r.me(), "left");
        return null;
    }

    Js.Obj delete(Hub.Request r) {
        String id = memberArg(r, "id");
        if (!r.me().equals(circles.get(id).owner())) {
            throw new Hub.Refusal("group.owner_delete");
        }
        delete(id);
        return null;
    }

    /** From now on the player gets nothing of the group, and nobody writes there until the devices are out. */
    private void remove(String id, String uuid, String why) {
        Circle.Draft d = circles.get(id).edit();
        d.members.remove(uuid);
        if (why.equals("kicked")) {
            d.links.clear(); // whoever is thrown out may know the code of one
        }
        if (d.members.isEmpty()) {
            delete(id);
            return;
        }
        if (uuid.equals(d.owner)) {
            d.owner = null; // only the members know who comes next
        }
        save(id, d.done());
        hub.state.leave(uuid, Conv.group(id));
        hub.sendTo(uuid, CAP, removed(id, why));
        hub.chat.left(id, uuid);
        send(id);
        hub.chat.circleChanged(id);
    }

    private void delete(String id) {
        Circle c = circles.remove(id);
        forget(id, c);
        hub.chat.forgetGroup(id);
        hub.conversations.delete(Conv.group(id));
        hub.store.saveCircle(id, null);
        stored();
        hub.sendTo(c.members().keySet(), CAP, removed(id, "deleted"));
        c.invites().keySet().forEach(u -> gone(id, u));
    }

    private static String removed(String id, String why) {
        return Js.op("group.removed").put("id", id).put("why", why).toString();
    }

    void forgetAccount(String uuid) {
        for (String id : List.copyOf(of(uuid))) {
            remove(id, uuid, "left");
        }
        for (String id : List.copyOf(invited.getOrDefault(uuid, Set.of()))) {
            uninvite(id, uuid);
        }
        // who made something is part of the account
        circles.forEach((id, c) -> {
            if (c.invites().values().stream().anyMatch(i -> uuid.equals(i.by())) || c.links().values().stream().anyMatch(l -> uuid.equals(l.by()))) {
                Circle.Draft d = c.edit();
                d.invites.replaceAll((u, i) -> uuid.equals(i.by()) ? new Circle.Invite(null, i.role(), i.until()) : i);
                d.links.replaceAll((l, x) -> uuid.equals(x.by()) ? new Circle.Link(null, x.data(), x.uses(), x.used(), x.until()) : x);
                Circle next = d.done();
                hub.store.saveCircle(id, next);
                circles.put(id, next); // the same members and links: nothing else to change, and nothing may while this goes on
            }
        });
    }

    /** Every minute: what has ended. */
    void prune() {
        long now = System.currentTimeMillis();
        for (String id : List.copyOf(circles.keySet())) {
            Circle c = circles.get(id);
            List<String> late = c.invites().entrySet().stream().filter(e -> e.getValue().until() <= now).map(Map.Entry::getKey).toList();
            if (late.isEmpty() && c.links().values().stream().allMatch(l -> l.open(now))) {
                continue;
            }
            Circle.Draft d = c.edit();
            late.forEach(d.invites::remove);
            d.links.values().removeIf(l -> !l.open(now));
            save(id, d.done());
            send(id);
            late.forEach(u -> gone(id, u));
        }
    }

    // ------------------------------------------------------------------ views

    /** What the members see. The same for all of them, and nothing of it is secret among them. */
    private JsonObject json(String id) {
        Circle c = circles.get(id);
        return Js.obj().put("id", id).put("encrypted", true).put("owner", c.owner() == null ? JsonNull.INSTANCE : Js.prim(c.owner()))
                .put("created", c.created())
                .put("members", Js.array(List.copyOf(c.members().entrySet()), m -> Js.obj()
                        .put("profile", hub.accounts.ranked(m.getKey()).json()).put("role", m.getValue().role())
                        .put("joined", m.getValue().joined()).json()))
                .put("roles", Js.array(List.copyOf(c.roles().entrySet()), x -> {
                    JsonArray pair = new JsonArray();
                    pair.add(x.getKey());
                    pair.add(x.getValue());
                    return pair;
                }))
                .put("invites", Js.array(List.copyOf(c.invites().entrySet()), i -> Js.obj()
                        .put("profile", hub.accounts.ranked(i.getKey()).json()).put("by", i.getValue().by())
                        .put("role", i.getValue().role()).put("until", i.getValue().until()).json()))
                .put("links", Js.array(c.links().entrySet().stream().sorted(Comparator.comparingLong(
                        (Map.Entry<String, Circle.Link> l) -> l.getValue().until()).thenComparing(Map.Entry::getKey)).toList(), l -> Js.obj()
                        .put("id", l.getKey()).put("by", l.getValue().by())
                        .put("uses", l.getValue().uses()).put("used", l.getValue().used()).put("until", l.getValue().until()).json())).json();
    }

    private JsonObject invite(String id, Circle c, String uuid) {
        Circle.Invite i = c.invites().get(uuid);
        return Js.obj().put("id", id).put("from", i.by() == null ? JsonNull.INSTANCE : hub.accounts.ranked(i.by()).json())
                .put("until", i.until()).put("members", c.members().size()).json();
    }

    void send(String id) {
        if (!circles.containsKey(id)) {
            return;
        }
        hub.sendTo(circles.get(id).members().keySet(), CAP, Js.op("group").put("group", json(id)).toString());
    }

    /** For a client that knows such groups. */
    void welcome(String uuid, JsonObject welcome) {
        welcome.add("encryptedGroups", Js.array(List.copyOf(of(uuid)), this::json));
        welcome.add("groupInvites", Js.array(List.copyOf(invited.getOrDefault(uuid, Set.of())), id -> invite(id, circles.get(id), uuid)));
        JsonArray convs = welcome.getAsJsonArray("conversations");
        of(uuid).forEach(id -> convs.add(hub.conversations.info(uuid, Conv.group(id)).json()));
    }

    Collection<String> members(String conv) {
        Circle c = get(Conv.groupId(conv));
        return c == null ? List.of() : c.members().keySet();
    }

    /** The groups of an account for the export. */
    JsonArray export(String uuid) {
        return Js.array(new ArrayList<>(new TreeSet<>(of(uuid))), id -> {
            Circle c = circles.get(id);
            Circle.Member m = c.members().get(uuid);
            return Js.obj().put("id", id).put("role", m.role()).put("rights", c.rights(uuid)).put("owner", uuid.equals(c.owner()))
                    .put("joined", m.joined()).put("invited", Js.array(c.invites().entrySet().stream()
                            .filter(e -> uuid.equals(e.getValue().by())).map(Map.Entry::getKey).toList(), Js::prim))
                    .put("links", Js.array(c.links().entrySet().stream().filter(e -> uuid.equals(e.getValue().by())).toList(), l -> Js.obj()
                            .put("id", l.getKey()).put("uses", l.getValue().uses()).put("used", l.getValue().used())
                            .put("until", l.getValue().until()).json())).json();
        });
    }
}
