package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Activity;
import dev.lumora.social.model.Discover;
import dev.lumora.social.model.Folder;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.Notice;
import dev.lumora.social.model.PlayTime;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.ProfileInfo;
import dev.lumora.social.model.Role;
import dev.lumora.social.model.SharedServer;
import dev.lumora.social.model.StatusText;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Everything the server keeps except message texts (those live in {@code messages/*.jsonl}, see {@link Persistence}).
 * Players are stored by UUID; names come from the last verified login. Not thread-safe: {@link Hub} holds its lock.
 */
final class State {
    static final class User {
        final String uuid;
        String name;
        long firstSeen;
        long lastSeen;
        /** When others could last see the player online, 0 for never. A time spent invisible does not move it. */
        long lastVisible;
        /** The id of the next folder; none is given twice, see {@link Folder}. */
        int nextFolder = 1;

        User(String uuid, String name) {
            this.uuid = uuid;
            this.name = name;
        }
    }

    static final class GroupRec {
        final String id;
        String name;
        String description;
        String icon;
        int color;
        String owner;
        long created;
        final LinkedHashMap<String, Role> roles = new LinkedHashMap<>();
        /** uuid -> member */
        final LinkedHashMap<String, MemberRec> members = new LinkedHashMap<>();

        GroupRec(String id) {
            this.id = id;
        }
    }

    /** Privacy and status settings of a player. */
    static final class Settings {
        /** who may send friend requests: everyone, friends_of_friends, nobody */
        String requestPolicy = "everyone";
        /** chosen status: online, busy, away, invisible */
        String presenceMode = "online";
        /** whether other Lumora players see the Lumora badge at this player's name */
        boolean showBadge = true;
        long updated;
    }

    static final class MemberRec {
        String role;
        final long joined;

        MemberRec(String role, long joined) {
            this.role = role;
            this.joined = joined;
        }
    }

    /**
     * The status text of a player: the own one, and what others see. The two differ while the player is invisible: somebody
     * who is offline could not change it. Null where there is none.
     */
    record Status(StatusText own, StatusText shown) {
    }

    /** The time in worlds: all of it for the player, and without the time spent invisible for others. */
    record Played(PlayTime own, PlayTime shown) {
        static final Played NONE = new Played(PlayTime.NONE, PlayTime.NONE);
    }

    /** An entry of the history of notifications, see {@link Notice}. */
    record Note(long id, Notice.Kind kind, String player, boolean read) {
        Note asRead() {
            return read ? this : new Note(id, kind, player, true);
        }
    }

    /** What a player switched on, see {@link Discover}. */
    record Sharing(Set<Activity.Kind> feed, boolean levels, boolean history) {
        static final Sharing NONE = new Sharing(Set.of(), false, false);

        Sharing {
            feed = Set.copyOf(feed);
        }
    }

    /** An activity of a player, see {@link Activity}. */
    record Deed(long at, Activity.Kind kind, String detail, boolean friendsOnly) {
    }

    /** What is written together: the parts of an account, a group with its roles and members. */
    enum Part { USER, RELATIONS, READS, SETTINGS, META, PRIVACY, STATUS, PROFILE, PLAYED, NOTES, DISCOVER, GROUP }

    /** @param id uuid of the account or id of the group */
    record Key(Part part, String id) {
    }

    /**
     * What changed since the store took it last. Everything here that changes an entry notes it; whoever changes a
     * {@link User} or {@link GroupRec} directly calls {@link #touch}.
     */
    private Set<Key> changed = new HashSet<>();
    /** Counts the changes: tells whether a request made one and whether there is something to write. */
    long changes;

    void touch(Part part, String id) {
        changed.add(new Key(part, id));
        changes++;
    }

    void touch(GroupRec g) {
        touch(Part.GROUP, g.id);
    }

    /** The changes noted so far, which are the caller's to write now. */
    Set<Key> takeChanged() {
        Set<Key> c = changed;
        changed = new HashSet<>();
        return c;
    }

    final Map<String, User> users = new HashMap<>();
    /** uuid -> (friend uuid -> since); always stored in both directions */
    final Map<String, Map<String, Long>> friends = new HashMap<>();
    /** requester uuid -> (target uuid -> at); whether one is still open says {@link #asked} */
    final Map<String, Map<String, Long>> requests = new HashMap<>();
    /** The same requests: when they end. One without an end stays. */
    final Map<String, Map<String, Long>> requestEnds = new HashMap<>();
    /** requester uuid -> (who declined -> until when the requester may not ask again) */
    final Map<String, Map<String, Long>> cooldowns = new HashMap<>();
    /** owner uuid -> (friend uuid -> how the owner sorted the friend), without those nothing is set for */
    final Map<String, Map<String, FriendMeta>> metas = new HashMap<>();
    /** owner uuid -> folders by id */
    final Map<String, Map<Integer, Folder>> folders = new HashMap<>();
    /** uuid -> levels that differ from the standard; {@link Privacy.Key#REQUESTS} is in {@link Settings#requestPolicy} */
    final Map<String, Map<Privacy.Key, Privacy.Level>> levels = new HashMap<>();
    /** uuid -> (other player -> what is allowed or forbidden whatever the level says) */
    final Map<String, Map<String, Map<Privacy.Key, Boolean>>> exceptions = new HashMap<>();
    final Map<String, Status> statuses = new HashMap<>();
    /** uuid -> what the player wrote and chose, without those who left it empty */
    final Map<String, ProfileInfo> profiles = new HashMap<>();
    /** uuid -> what others go on seeing of a player who changed the profile while invisible; only while it differs */
    final Map<String, ProfileInfo> oldProfiles = new HashMap<>();
    final Map<String, Played> played = new HashMap<>();
    /** The smaller uuid of two friends -> (the other one -> minutes on the same server) */
    final Map<String, Map<String, Long>> together = new HashMap<>();
    /** uuid -> entries, oldest first */
    final Map<String, List<Note>> notes = new HashMap<>();
    /** uuid -> what the player switched on, without those who left it all off */
    final Map<String, Sharing> sharing = new HashMap<>();
    /** uuid -> (whom the player follows -> since) */
    final Map<String, Map<String, Long>> follows = new HashMap<>();
    /** The same the other way round, only for looking it up. */
    final Map<String, Map<String, Long>> followers = new HashMap<>();
    /** uuid -> (who is not suggested any more -> since) */
    final Map<String, Map<String, Long>> hidden = new HashMap<>();
    /** uuid -> activities, oldest first */
    final Map<String, List<Deed>> deeds = new HashMap<>();
    /** uuid -> cosmetics that are not new any more */
    final Map<String, Set<String>> worn = new HashMap<>();
    /** The smaller uuid of two friends -> (the other one -> servers they were on together, most time first) */
    final Map<String, Map<String, List<SharedServer>>> sharedServers = new HashMap<>();
    final Map<String, GroupRec> groups = new LinkedHashMap<>();
    /** uuid -> (conv -> last read message id) */
    final Map<String, Map<String, Long>> reads = new HashMap<>();
    /**
     * Read marks others still see of a player who reads while they may not see the player online (uuid to conversation to
     * viewer to message id): the real ones would tell that the player is there. One for each viewer, as they stopped seeing
     * it at different times and a mark that goes back would tell as much.
     */
    final Map<String, Map<String, Map<String, Long>>> shownReads = new HashMap<>();
    /** The same for all who have no mark of their own in {@link #shownReads}, only while the player is invisible: uuid to conversation. */
    final Map<String, Map<String, Long>> shownToAll = new HashMap<>();
    /** uuid -> muted conversations */
    final Map<String, Set<String>> muted = new HashMap<>();
    /** uuid -> conversations the player put away, encrypted ones too */
    final Map<String, Set<String>> archived = new HashMap<>();
    /** blocker uuid -> (blocked uuid -> at) */
    final Map<String, Map<String, Long>> blocks = new HashMap<>();
    /** uuid -> privacy and status settings (absent = defaults) */
    final Map<String, Settings> settings = new HashMap<>();
    long nextMessageId = 1;
    long nextReportId = 1;
    /** Reports that are open, and closed ones of the last day (they count for its limit). Written by the store, not as a change. */
    final Map<Long, Persistence.Report> reports = new HashMap<>();
    /**
     * uuid -> conversation and nonce of the messages sent last -> message id: a message sent again is recognised. The same
     * nonce in another conversation is another message.
     */
    final Map<String, LinkedHashMap<String, Long>> nonces = new HashMap<>();

    /** The message the player sent to this conversation with this nonce, or null. */
    Long byNonce(String uuid, String conv, String nonce) {
        LinkedHashMap<String, Long> m = nonces.get(uuid);
        return m == null ? null : m.get(conv + " " + nonce);
    }

    void forgetNonce(String uuid, String conv, String nonce) {
        LinkedHashMap<String, Long> m = nonces.get(uuid);
        if (m != null) {
            m.remove(conv + " " + nonce);
        }
    }

    /** Remembers the newest nonces of a player. */
    void nonce(String uuid, String conv, String nonce, long id) {
        LinkedHashMap<String, Long> m = nonces.computeIfAbsent(uuid, k -> new LinkedHashMap<>());
        m.put(conv + " " + nonce, id);
        if (m.size() > 200) {
            Iterator<String> it = m.keySet().iterator();
            it.next();
            it.remove();
        }
    }

    /** conv -> newest messages, at most Rules.HISTORY_KEPT; only stored ones, see {@link ConversationService} */
    final Map<String, ArrayDeque<dev.lumora.social.model.ChatMessage>> messages = new HashMap<>();

    JsonObject json() {
        JsonObject o = new JsonObject();
        o.addProperty("format", 1);
        o.addProperty("nextMessageId", nextMessageId);
        JsonArray us = new JsonArray();
        for (User u : users.values()) {
            us.add(Js.obj().put("uuid", u.uuid).put("name", u.name).put("firstSeen", u.firstSeen).put("lastSeen", u.lastSeen)
                    .put("lastVisible", u.lastVisible).put("nextFolder", u.nextFolder).json());
        }
        o.add("users", us);
        o.add("friends", pairs(friends));
        o.add("requests", pairs(requests));
        o.add("requestEnds", pairs(requestEnds));
        o.add("cooldowns", pairs(cooldowns));
        JsonObject shown = new JsonObject();
        shownReads.forEach((uuid, convs) -> shown.add(uuid, pairs(convs)));
        o.add("shownReads", shown);
        o.add("shownToAll", pairs(shownToAll));
        o.addProperty("nextReportId", nextReportId);
        JsonArray gs = new JsonArray();
        for (GroupRec g : groups.values()) {
            JsonArray roles = new JsonArray();
            for (Role r : g.roles.values()) {
                roles.add(r.json());
            }
            JsonArray members = new JsonArray();
            for (Map.Entry<String, MemberRec> m : g.members.entrySet()) {
                members.add(Js.obj().put("uuid", m.getKey()).put("role", m.getValue().role).put("joined", m.getValue().joined).json());
            }
            gs.add(Js.obj().put("id", g.id).put("name", g.name).put("description", g.description).put("icon", g.icon)
                    .put("color", g.color).put("owner", g.owner).put("created", g.created).put("roles", roles)
                    .put("members", members).json());
        }
        o.add("groups", gs);
        o.add("reads", pairs(reads));
        o.add("blocks", pairs(blocks));
        JsonObject st = new JsonObject();
        for (Map.Entry<String, Settings> e : settings.entrySet()) {
            st.add(e.getKey(), Js.obj().put("requestPolicy", e.getValue().requestPolicy).put("presenceMode", e.getValue().presenceMode)
                    .put("showBadge", e.getValue().showBadge).put("updated", e.getValue().updated).json());
        }
        o.add("settings", st);
        o.add("muted", sets(muted));
        o.add("archived", sets(archived));
        JsonObject sorted = new JsonObject();
        JsonObject privacy = new JsonObject();
        JsonObject texts = new JsonObject();
        for (String uuid : users.keySet()) {
            Map<String, FriendMeta> m = metas.getOrDefault(uuid, Map.of());
            Map<Integer, Folder> f = folders.getOrDefault(uuid, Map.of());
            if (!m.isEmpty() || !f.isEmpty()) {
                Js.Obj friends = Js.obj();
                m.forEach((friend, meta) -> friends.put(friend, meta.json()));
                sorted.add(uuid, Js.obj().put("friends", friends.json()).put("folders", Js.array(new ArrayList<>(f.values()), Folder::json))
                        .json());
            }
            Map<Privacy.Key, Privacy.Level> l = levels.getOrDefault(uuid, Map.of());
            Map<String, Map<Privacy.Key, Boolean>> x = exceptions.getOrDefault(uuid, Map.of());
            if (!l.isEmpty() || !x.isEmpty()) {
                Js.Obj own = Js.obj();
                l.forEach((k, v) -> own.put(k.id, v.id));
                Js.Obj players = Js.obj();
                x.forEach((player, rules) -> {
                    Js.Obj r = Js.obj();
                    rules.forEach((k, allow) -> r.put(k.id, allow.booleanValue()));
                    players.put(player, r.json());
                });
                privacy.add(uuid, Js.obj().put("levels", own.json()).put("exceptions", players.json()).json());
            }
            Status s = statuses.get(uuid);
            if (s != null) {
                texts.add(uuid, Js.obj().put("own", s.own == null ? null : s.own.json())
                        .put("shown", s.shown == null ? null : s.shown.json())
                        .json());
            }
        }
        JsonObject written = new JsonObject();
        profiles.forEach((uuid, p) -> written.add(uuid, p.json()));
        o.add("profiles", written);
        JsonObject old = new JsonObject();
        oldProfiles.forEach((uuid, p) -> old.add(uuid, p.json()));
        o.add("oldProfiles", old);
        JsonObject times = new JsonObject();
        played.forEach((uuid, p) -> times.add(uuid, Js.obj().put("own", p.own.json()).put("shown", p.shown.json()).json()));
        o.add("played", times);
        o.add("together", pairs(together));
        JsonObject history = new JsonObject();
        notes.forEach((uuid, l) -> history.add(uuid, Js.array(l, n -> Js.obj().put("id", n.id).put("kind", n.kind.id).put("player", n.player)
                .put("read", n.read).json())));
        o.add("notes", history);
        JsonObject shares = new JsonObject();
        sharing.forEach((uuid, s) -> shares.add(uuid, Js.obj().put("feed", Js.array(Discover.ids(s.feed), Js::prim)).put("levels", s.levels)
                .put("history", s.history).json()));
        o.add("sharing", shares);
        o.add("follows", pairs(follows));
        o.add("hidden", pairs(hidden));
        JsonObject feed = new JsonObject();
        deeds.forEach((uuid, l) -> feed.add(uuid, Js.array(l, d -> Js.obj().put("at", d.at).put("kind", d.kind.id).put("detail", d.detail)
                .put("friendsOnly", d.friendsOnly).json())));
        o.add("deeds", feed);
        o.add("worn", sets(worn));
        JsonObject met = new JsonObject();
        sharedServers.forEach((a, m) -> {
            Js.Obj with = Js.obj();
            m.forEach((b, l) -> with.put(b, Js.array(l, SharedServer::json)));
            met.add(a, with.json());
        });
        o.add("sharedServers", met);
        o.add("sorted", sorted);
        o.add("privacy", privacy);
        o.add("statusTexts", texts);
        return o;
    }

    private static JsonObject sets(Map<String, Set<String>> m) {
        JsonObject o = new JsonObject();
        m.forEach((uuid, convs) -> o.add(uuid, Js.array(List.copyOf(convs), Js::prim)));
        return o;
    }

    private static void readSets(JsonObject o, Map<String, Set<String>> into) {
        for (Map.Entry<String, JsonElement> e : o == null ? Set.<Map.Entry<String, JsonElement>>of() : o.entrySet()) {
            Set<String> set = new HashSet<>();
            if (e.getValue().isJsonArray()) {
                for (JsonElement c : e.getValue().getAsJsonArray()) {
                    if (c.isJsonPrimitive()) {
                        set.add(c.getAsString());
                    }
                }
            }
            into.put(e.getKey(), set);
        }
    }

    // ------------------------------------------------------------------ changes

    void befriend(String a, String b, long at) {
        friends.computeIfAbsent(a, k -> new HashMap<>()).put(b, at);
        friends.computeIfAbsent(b, k -> new HashMap<>()).put(a, at);
        touch(Part.RELATIONS, a);
        touch(Part.RELATIONS, b);
    }

    /** False if they were no friends. */
    boolean unfriend(String a, String b) {
        boolean were = remove(friends, a, b);
        were |= remove(friends, b, a);
        if (were) {
            touch(Part.RELATIONS, a);
            touch(Part.RELATIONS, b);
            sort(a, b, FriendMeta.NONE);
            sort(b, a, FriendMeta.NONE);
            together(a, b, 0);
            sharedServers(a, b, List.of());
        }
        return were;
    }

    void request(String from, String to, long at, long end) {
        requests.computeIfAbsent(from, k -> new HashMap<>()).put(to, at);
        requestEnds.computeIfAbsent(from, k -> new HashMap<>()).put(to, end);
        touch(Part.RELATIONS, from);
    }

    /** Whether there is a request that has not ended. */
    boolean asked(String from, String to) {
        return requests.getOrDefault(from, Map.of()).containsKey(to) && !ended(from, to, System.currentTimeMillis());
    }

    private boolean ended(String from, String to, long now) {
        Long end = requestEnds.getOrDefault(from, Map.of()).get(to);
        return end != null && end <= now;
    }

    /** The requests of a player that are still open: whom, and when they were asked. */
    Map<String, Long> open(String from) {
        long now = System.currentTimeMillis();
        Map<String, Long> open = new HashMap<>(requests.getOrDefault(from, Map.of()));
        open.keySet().removeIf(to -> ended(from, to, now));
        return open;
    }

    /** Until when {@code from} may not ask {@code to} again, 0 if nothing is in the way. */
    long cooldown(String from, String to) {
        long until = cooldowns.getOrDefault(from, Map.of()).getOrDefault(to, 0L);
        return until > System.currentTimeMillis() ? until : 0;
    }

    /** @param until 0 to end it */
    void cooldown(String from, String to, long until) {
        if (until > 0) {
            cooldowns.computeIfAbsent(from, k -> new HashMap<>()).put(to, until);
        } else if (!remove(cooldowns, from, to)) {
            return;
        }
        touch(Part.RELATIONS, from);
    }

    boolean dropRequest(String from, String to) {
        remove(requestEnds, from, to);
        boolean was = remove(requests, from, to);
        if (was) {
            touch(Part.RELATIONS, from);
        }
        return was;
    }

    void block(String blocker, String blocked, long at) {
        blocks.computeIfAbsent(blocker, k -> new HashMap<>()).putIfAbsent(blocked, at);
        touch(Part.RELATIONS, blocker);
    }

    boolean unblock(String blocker, String blocked) {
        boolean was = remove(blocks, blocker, blocked);
        if (was) {
            touch(Part.RELATIONS, blocker);
        }
        return was;
    }

    private static boolean remove(Map<String, Map<String, Long>> m, String a, String b) {
        Map<String, Long> inner = m.get(a);
        return inner != null && inner.remove(b) != null;
    }

    /** How {@code owner} sorted {@code friend}; false if that is no change. */
    boolean sort(String owner, String friend, FriendMeta meta) {
        Map<String, FriendMeta> own = metas.computeIfAbsent(owner, k -> new HashMap<>());
        FriendMeta before = meta.isEmpty() ? own.remove(friend) : own.put(friend, meta);
        if (own.isEmpty()) {
            metas.remove(owner);
        }
        boolean changed = !meta.equals(before == null ? FriendMeta.NONE : before);
        if (changed) {
            touch(Part.META, owner);
        }
        return changed;
    }

    FriendMeta metaOf(String owner, String friend) {
        return metas.getOrDefault(owner, Map.of()).getOrDefault(friend, FriendMeta.NONE);
    }

    Map<Integer, Folder> foldersOf(String owner) {
        return folders.getOrDefault(owner, Map.of());
    }

    void folder(String owner, Folder f) {
        folders.computeIfAbsent(owner, k -> new TreeMap<>()).put(f.id, f);
        touch(Part.META, owner);
    }

    boolean dropFolder(String owner, int id) {
        Map<Integer, Folder> own = folders.get(owner);
        if (own == null || own.remove(id) == null) {
            return false;
        }
        touch(Part.META, owner);
        return true;
    }

    void read(String uuid, String conv, long id) {
        reads.computeIfAbsent(uuid, k -> new HashMap<>()).put(conv, id);
        touch(Part.READS, uuid);
    }

    void mute(String uuid, String conv, boolean on) {
        mark(muted, uuid, conv, on);
    }

    void archive(String uuid, String conv, boolean on) {
        mark(archived, uuid, conv, on);
    }

    private void mark(Map<String, Set<String>> in, String uuid, String conv, boolean on) {
        Set<String> set = in.computeIfAbsent(uuid, k -> new HashSet<>());
        if (on ? set.add(conv) : set.remove(conv)) {
            touch(Part.READS, uuid);
        }
    }

    /** Read position and mute of somebody who is not in the conversation any more. */
    void leave(String uuid, String conv) {
        forgetReads(uuid, conv);
        for (String other : List.copyOf(shownReads.keySet())) {
            dropViewer(other, conv, uuid);
        }
    }

    private void forgetReads(String uuid, String conv) {
        boolean was = remove(reads, uuid, conv);
        Set<String> m = muted.get(uuid);
        was |= m != null && m.remove(conv);
        Set<String> a = archived.get(uuid);
        was |= a != null && a.remove(conv);
        if (was) {
            touch(Part.READS, uuid);
        }
        thawRead(uuid, conv);
    }

    /** The marks of single viewers for how far {@code uuid} read; empty for nearly everybody. */
    Map<String, Long> shownTo(String uuid, String conv) {
        return shownReads.getOrDefault(uuid, Map.of()).getOrDefault(conv, Map.of());
    }

    /** How far everybody without a mark of their own sees {@code uuid} having read. */
    long shownRead(String uuid, String conv) {
        Long all = shownToAll.getOrDefault(uuid, Map.of()).get(conv);
        return all != null ? all : reads.getOrDefault(uuid, Map.of()).getOrDefault(conv, 0L);
    }

    /** How far {@code viewer} sees {@code uuid} having read. */
    long shownRead(String viewer, String uuid, String conv) {
        Long own = shownTo(uuid, conv).get(viewer);
        return own != null ? own : shownRead(uuid, conv);
    }

    /** Players of whom somebody may see an old mark. */
    Set<String> frozenReaders() {
        Set<String> all = new HashSet<>(shownReads.keySet());
        all.addAll(shownToAll.keySet());
        return all;
    }

    /** The conversations in which somebody sees an old mark of the player. */
    Set<String> frozenReads(String uuid) {
        Set<String> convs = new HashSet<>(shownReads.getOrDefault(uuid, Map.of()).keySet());
        convs.addAll(shownToAll.getOrDefault(uuid, Map.of()).keySet());
        return convs;
    }

    /** The player is invisible: everybody goes on seeing what they see now, whatever the player reads. */
    void freezeRead(String uuid, String conv) {
        long now = shownRead(uuid, conv);
        if (shownToAll.computeIfAbsent(uuid, k -> new HashMap<>()).putIfAbsent(conv, now) == null) {
            touch(Part.READS, uuid);
        }
    }

    /** The viewer goes on seeing {@code id}, or the mark they see already. */
    void freezeRead(String uuid, String conv, String viewer, long id) {
        Map<String, Long> shown = shownReads.computeIfAbsent(uuid, k -> new HashMap<>()).computeIfAbsent(conv, k -> new HashMap<>());
        if (shown.putIfAbsent(viewer, id) == null) {
            touch(Part.READS, uuid);
        }
    }

    /** Everybody sees the real read mark again, except these viewers. */
    void thawRead(String uuid, String conv, Collection<String> except) {
        boolean all = shownToAll.getOrDefault(uuid, Map.of()).containsKey(conv);
        Map<String, Long> old = shownTo(uuid, conv);
        Map<String, Long> kept = new HashMap<>();
        for (String viewer : except) {
            if (all || old.containsKey(viewer)) {
                kept.put(viewer, shownRead(viewer, uuid, conv));
            }
        }
        if (!all && kept.equals(old)) {
            return;
        }
        thawRead(uuid, conv);
        kept.forEach((viewer, id) -> freezeRead(uuid, conv, viewer, id));
    }

    /** Everybody sees the real read mark again. */
    void thawRead(String uuid, String conv) {
        boolean was = remove(shownToAll, uuid, conv);
        Map<String, Map<String, Long>> convs = shownReads.get(uuid);
        was |= convs != null && convs.remove(conv) != null;
        if (was) {
            touch(Part.READS, uuid);
            shownToAll.values().removeIf(Map::isEmpty);
            shownReads.values().removeIf(Map::isEmpty);
        }
    }

    private void dropViewer(String uuid, String conv, String viewer) {
        Map<String, Long> shown = shownTo(uuid, conv);
        if (shown.containsKey(viewer)) {
            if (shown.size() == 1 && !shownToAll.getOrDefault(uuid, Map.of()).containsKey(conv)) {
                thawRead(uuid, conv);
                return;
            }
            shown.remove(viewer);
            touch(Part.READS, uuid);
        }
    }

    /** A conversation is gone with everything kept about it. */
    void forget(String conv) {
        messages.remove(conv);
        Set<String> with = new HashSet<>(reads.keySet());
        with.addAll(muted.keySet());
        with.addAll(archived.keySet());
        for (String uuid : with) {
            forgetReads(uuid, conv);
        }
    }

    /** An account is gone; nothing refers to it any more ({@link DeletionService}). */
    void remove(String uuid) {
        for (Map<String, ?> m : List.of(users, friends, requests, requestEnds, cooldowns, blocks, settings, reads, shownReads, shownToAll,
                muted, archived, nonces, metas, folders, levels, exceptions, statuses, profiles, oldProfiles, played, together, notes,
                sharing, follows, followers, hidden, deeds, worn, sharedServers)) {
            m.remove(uuid);
        }
        for (String other : List.copyOf(cooldowns.keySet())) {
            cooldown(other, uuid, 0);
        }
        for (String other : List.copyOf(shownReads.keySet())) {
            for (String conv : List.copyOf(shownReads.get(other).keySet())) {
                dropViewer(other, conv, uuid);
            }
        }
        // as in the store: an open one is still to be looked at, without the reporter
        reports.values().removeIf(r -> uuid.equals(r.target()) || uuid.equals(r.reporter()) && !r.open());
        reports.replaceAll((id, r) -> uuid.equals(r.reporter()) ? r.withoutReporter() : r);
        for (Part p : Part.values()) {
            if (p != Part.GROUP) {
                touch(p, uuid);
            }
        }
    }

    // ------------------------------------------------------------------ settings

    Settings settingsOf(String uuid) {
        Settings s = settings.get(uuid);
        return s != null ? s : DEFAULT_SETTINGS;
    }

    /** The settings of a player to change, created with defaults the first time. */
    Settings editSettings(String uuid) {
        touch(Part.SETTINGS, uuid);
        return settings.computeIfAbsent(uuid, k -> new Settings());
    }

    private static final Settings DEFAULT_SETTINGS = new Settings();

    /** The level a player chose, or the standard. */
    Privacy.Level level(String uuid, Privacy.Key key) {
        if (key == Privacy.Key.REQUESTS) {
            return stored(key, settingsOf(uuid).requestPolicy);
        }
        return levels.getOrDefault(uuid, Map.of()).getOrDefault(key, key.standard);
    }

    void level(String uuid, Privacy.Key key, Privacy.Level level) {
        if (key == Privacy.Key.REQUESTS) {
            editSettings(uuid).requestPolicy = level.id;
            return;
        }
        Map<Privacy.Key, Privacy.Level> own = levels.computeIfAbsent(uuid, k -> new EnumMap<>(Privacy.Key.class));
        if (level == key.standard) {
            own.remove(key);
        } else {
            own.put(key, level);
        }
        touch(Part.PRIVACY, uuid);
    }

    /** What the player set for this one, null if nothing. */
    Boolean exception(String uuid, String player, Privacy.Key key) {
        return exceptions.getOrDefault(uuid, Map.of()).getOrDefault(player, Map.of()).get(key);
    }

    /** @param allow null to remove it */
    void exception(String uuid, String player, Privacy.Key key, Boolean allow) {
        Map<String, Map<Privacy.Key, Boolean>> own = exceptions.computeIfAbsent(uuid, k -> new HashMap<>());
        Map<Privacy.Key, Boolean> rules = own.computeIfAbsent(player, k -> new EnumMap<>(Privacy.Key.class));
        if (allow == null) {
            rules.remove(key);
        } else {
            rules.put(key, allow);
        }
        if (rules.isEmpty()) {
            own.remove(player);
        }
        touch(Part.PRIVACY, uuid);
    }

    /** All that was set for the player goes. */
    boolean dropExceptions(String uuid, String player) {
        Map<String, Map<Privacy.Key, Boolean>> own = exceptions.get(uuid);
        if (own == null || own.remove(player) == null) {
            return false;
        }
        touch(Part.PRIVACY, uuid);
        return true;
    }

    void status(String uuid, StatusText own, StatusText shown) {
        if (own == null && shown == null) {
            statuses.remove(uuid);
        } else {
            statuses.put(uuid, new Status(own, shown));
        }
        touch(Part.STATUS, uuid);
    }

    ProfileInfo profileOf(String uuid) {
        return profiles.getOrDefault(uuid, ProfileInfo.NONE);
    }

    /** What others see, as far as they may. */
    ProfileInfo shownProfile(String uuid) {
        ProfileInfo old = oldProfiles.get(uuid);
        return old != null ? old : profileOf(uuid);
    }

    /** @param hold whether others go on seeing what they see now */
    void profile(String uuid, ProfileInfo p, boolean hold) {
        if (hold) {
            oldProfiles.putIfAbsent(uuid, profileOf(uuid));
        } else {
            oldProfiles.remove(uuid);
        }
        profile(uuid, p);
        if (p.equals(oldProfiles.get(uuid))) {
            oldProfiles.remove(uuid);
        }
    }

    private void profile(String uuid, ProfileInfo p) {
        if (p.isEmpty()) {
            profiles.remove(uuid);
        } else {
            profiles.put(uuid, p);
        }
        touch(Part.PROFILE, uuid);
    }

    void played(String uuid, Played p) {
        if (p.equals(Played.NONE)) {
            played.remove(uuid);
        } else {
            played.put(uuid, p);
        }
        touch(Part.PLAYED, uuid);
    }

    /** Minutes two friends were on the same server. */
    long together(String a, String b) {
        return a.compareTo(b) > 0 ? together(b, a) : together.getOrDefault(a, Map.of()).getOrDefault(b, 0L);
    }

    void together(String a, String b, long minutes) {
        if (a.compareTo(b) > 0) {
            together(b, a, minutes);
        } else if (minutes > 0) {
            together.computeIfAbsent(a, k -> new HashMap<>()).put(b, minutes);
            touch(Part.PLAYED, a);
        } else if (remove(together, a, b)) {
            touch(Part.PLAYED, a);
        }
    }

    /** With whom {@code a} has such minutes, only those with a larger uuid. */
    Map<String, Long> togetherFrom(String a) {
        return together.getOrDefault(a, Map.of());
    }

    Sharing sharingOf(String uuid) {
        return sharing.getOrDefault(uuid, Sharing.NONE);
    }

    void sharing(String uuid, Sharing s) {
        if (s.equals(Sharing.NONE)) {
            sharing.remove(uuid);
        } else {
            sharing.put(uuid, s);
        }
        touch(Part.DISCOVER, uuid);
    }

    boolean follows(String uuid, String player) {
        return follows.getOrDefault(uuid, Map.of()).containsKey(player);
    }

    void follow(String uuid, String player, long at) {
        follows.computeIfAbsent(uuid, k -> new HashMap<>()).put(player, at);
        followers.computeIfAbsent(player, k -> new HashMap<>()).put(uuid, at);
        touch(Part.DISCOVER, uuid);
    }

    /** False if the player did not follow. */
    boolean unfollow(String uuid, String player) {
        boolean was = remove(follows, uuid, player);
        if (was) {
            remove(followers, player, uuid);
            follows.computeIfPresent(uuid, (k, m) -> m.isEmpty() ? null : m);
            followers.computeIfPresent(player, (k, m) -> m.isEmpty() ? null : m);
            touch(Part.DISCOVER, uuid);
        }
        return was;
    }

    /** @param at 0 to suggest the player again */
    void hide(String uuid, String player, long at) {
        if (at > 0) {
            hidden.computeIfAbsent(uuid, k -> new HashMap<>()).put(player, at);
        } else {
            remove(hidden, uuid, player);
            hidden.computeIfPresent(uuid, (k, m) -> m.isEmpty() ? null : m);
        }
        touch(Part.DISCOVER, uuid);
    }

    List<Deed> deedsOf(String uuid) {
        return deeds.getOrDefault(uuid, List.of());
    }

    void deeds(String uuid, List<Deed> l) {
        if (l.equals(deedsOf(uuid))) {
            return;
        }
        if (l.isEmpty()) {
            deeds.remove(uuid);
        } else {
            deeds.put(uuid, List.copyOf(l));
        }
        touch(Part.DISCOVER, uuid);
    }

    void worn(String uuid, Set<String> cosmetics) {
        if (cosmetics.isEmpty()) {
            worn.remove(uuid);
        } else {
            worn.put(uuid, Set.copyOf(cosmetics));
        }
        touch(Part.DISCOVER, uuid);
    }

    /** Most time first. */
    List<SharedServer> sharedServers(String a, String b) {
        return a.compareTo(b) > 0 ? sharedServers(b, a) : sharedServers.getOrDefault(a, Map.of()).getOrDefault(b, List.of());
    }

    void sharedServers(String a, String b, List<SharedServer> l) {
        if (a.compareTo(b) > 0) {
            sharedServers(b, a, l);
            return;
        }
        if (!l.equals(sharedServers(a, b))) {
            Map<String, List<SharedServer>> own = sharedServers.computeIfAbsent(a, k -> new HashMap<>());
            if (l.isEmpty()) {
                own.remove(b);
            } else {
                own.put(b, List.copyOf(l));
            }
            if (own.isEmpty()) {
                sharedServers.remove(a);
            }
            touch(Part.PLAYED, a);
        }
    }

    List<Note> notesOf(String uuid) {
        return notes.getOrDefault(uuid, List.of());
    }

    void notes(String uuid, List<Note> l) {
        if (l.isEmpty()) {
            notes.remove(uuid);
        } else {
            notes.put(uuid, List.copyOf(l));
        }
        touch(Part.NOTES, uuid);
    }

    /** A stored level this version does not know counts as the strictest one, never as the most open. */
    static Privacy.Level stored(Privacy.Key key, String level) {
        Privacy.Level l = key.level(level);
        return l == null ? Privacy.Level.NOBODY : l;
    }

    /**
     * Once after loading: a text that is only held back while somebody is invisible does not stay behind if an older server,
     * which does not know it, made the player visible. For read marks {@link ConversationService#showReads} does the same.
     */
    void settle() {
        for (Map.Entry<String, Status> e : List.copyOf(statuses.entrySet())) {
            StatusText own = e.getValue().own;
            if (!settingsOf(e.getKey()).presenceMode.equals("invisible") && !java.util.Objects.equals(own, e.getValue().shown)) {
                status(e.getKey(), own, own);
            }
        }
        for (String uuid : List.copyOf(oldProfiles.keySet())) {
            if (!settingsOf(uuid).presenceMode.equals("invisible")) {
                profile(uuid, profileOf(uuid), false);
            }
        }
    }

    static final Set<String> REQUEST_POLICIES = Set.of("everyone", "friends_of_friends", "nobody");
    static final Set<String> PRESENCE_MODES = Set.of("online", "busy", "away", "invisible");

    /** A stored value this version does not know counts as the strictest one, never as the most open. */
    static String requestPolicy(String v) {
        return REQUEST_POLICIES.contains(v) ? v : "nobody";
    }

    static String presenceMode(String v) {
        return PRESENCE_MODES.contains(v) ? v : "invisible";
    }

    boolean blocked(String a, String b) {
        Map<String, Long> x = blocks.get(a);
        Map<String, Long> y = blocks.get(b);
        return (x != null && x.containsKey(b)) || (y != null && y.containsKey(a));
    }

    private static JsonObject pairs(Map<String, Map<String, Long>> m) {
        JsonObject o = new JsonObject();
        for (Map.Entry<String, Map<String, Long>> e : m.entrySet()) {
            JsonObject inner = new JsonObject();
            for (Map.Entry<String, Long> x : e.getValue().entrySet()) {
                inner.addProperty(x.getKey(), x.getValue());
            }
            o.add(e.getKey(), inner);
        }
        return o;
    }

    private static void readPairs(JsonObject src, Map<String, Map<String, Long>> into) {
        if (src == null) {
            return;
        }
        for (Map.Entry<String, JsonElement> e : src.entrySet()) {
            if (!e.getValue().isJsonObject()) {
                continue;
            }
            Map<String, Long> inner = new HashMap<>();
            for (Map.Entry<String, JsonElement> x : e.getValue().getAsJsonObject().entrySet()) {
                if (x.getValue().isJsonPrimitive()) {
                    try {
                        inner.put(x.getKey(), x.getValue().getAsLong());
                    } catch (NumberFormatException ignored) {
                        // skip broken entry
                    }
                }
            }
            into.put(e.getKey(), inner);
        }
    }

    static State read(JsonObject o) {
        State s = new State();
        s.nextMessageId = Math.max(1, Js.num(o, "nextMessageId", 1));
        for (JsonObject u : Js.list(o, "users", x -> x)) {
            String uuid = Rules.uuid(Js.str(u, "uuid", null));
            String name = Js.str(u, "name", null);
            if (uuid != null && Rules.validName(name)) {
                User user = new User(uuid, name);
                user.firstSeen = Js.num(u, "firstSeen", 0);
                user.lastSeen = Js.num(u, "lastSeen", 0);
                user.lastVisible = Js.num(u, "lastVisible", 0);
                user.nextFolder = Math.max(1, Folder.id(Js.num(u, "nextFolder", 1)));
                s.users.put(uuid, user);
            }
        }
        readPairs(Js.obj(o, "friends"), s.friends);
        readPairs(Js.obj(o, "requests"), s.requests);
        readPairs(Js.obj(o, "requestEnds"), s.requestEnds);
        readPairs(Js.obj(o, "cooldowns"), s.cooldowns);
        readPairs(Js.obj(o, "reads"), s.reads);
        readPairs(Js.obj(o, "shownToAll"), s.shownToAll);
        JsonObject shown = Js.obj(o, "shownReads");
        for (String uuid : shown == null ? Set.<String>of() : shown.keySet()) {
            readPairs(Js.obj(shown, uuid), s.shownReads.computeIfAbsent(uuid, k -> new HashMap<>()));
        }
        readPairs(Js.obj(o, "blocks"), s.blocks);
        JsonObject st = Js.obj(o, "settings");
        if (st != null) {
            for (Map.Entry<String, JsonElement> e : st.entrySet()) {
                if (e.getValue().isJsonObject() && Rules.uuid(e.getKey()) != null) {
                    JsonObject v = e.getValue().getAsJsonObject();
                    Settings x = new Settings();
                    x.requestPolicy = requestPolicy(Js.str(v, "requestPolicy", "everyone"));
                    x.presenceMode = presenceMode(Js.str(v, "presenceMode", "online"));
                    x.showBadge = Js.bool(v, "showBadge", true);
                    x.updated = Js.num(v, "updated", 0);
                    s.settings.put(e.getKey(), x);
                }
            }
        }
        for (JsonObject g : Js.list(o, "groups", x -> x)) {
            String id = Js.str(g, "id", null);
            String owner = Rules.uuid(Js.str(g, "owner", null));
            if (id == null || owner == null) {
                continue;
            }
            GroupRec rec = new GroupRec(id);
            rec.name = Rules.clean(Js.str(g, "name", "?"), Rules.GROUP_NAME_MAX, false);
            rec.description = Rules.clean(Js.str(g, "description", ""), Rules.GROUP_DESCRIPTION_MAX, true);
            rec.icon = Rules.icon(Js.str(g, "icon", "circle"));
            rec.color = Rules.color(Js.num(g, "color", 0));
            rec.owner = owner;
            rec.created = Js.num(g, "created", 0);
            for (Role r : Js.list(g, "roles", Role::read)) {
                rec.roles.put(r.id, r);
            }
            for (JsonObject m : Js.list(g, "members", x -> x)) {
                String uuid = Rules.uuid(Js.str(m, "uuid", null));
                if (uuid != null) {
                    rec.members.put(uuid, new MemberRec(Js.str(m, "role", Role.MEMBER), Js.num(m, "joined", 0)));
                }
            }
            if (!rec.members.isEmpty()) {
                s.groups.put(id, rec);
            }
        }
        readSets(Js.obj(o, "muted"), s.muted);
        readSets(Js.obj(o, "archived"), s.archived);
        readPairs(Js.obj(o, "together"), s.together);
        readPairs(Js.obj(o, "follows"), s.follows);
        s.follows.forEach((uuid, m) -> m.forEach((player, at) -> s.followers.computeIfAbsent(player, k -> new HashMap<>()).put(uuid, at)));
        readPairs(Js.obj(o, "hidden"), s.hidden);
        readSets(Js.obj(o, "worn"), s.worn);
        for (String uuid : s.users.keySet()) {
            JsonObject p = Js.obj(Js.obj(o, "profiles"), uuid);
            if (p != null) {
                s.profiles.put(uuid, ProfileInfo.read(p));
            }
            JsonObject old = Js.obj(Js.obj(o, "oldProfiles"), uuid);
            if (old != null) {
                s.oldProfiles.put(uuid, ProfileInfo.read(old));
            }
            JsonObject t = Js.obj(Js.obj(o, "played"), uuid);
            if (t != null) {
                s.played.put(uuid, new Played(PlayTime.read(Js.obj(t, "own")), PlayTime.read(Js.obj(t, "shown"))));
            }
            List<Note> l = Js.list(Js.obj(o, "notes"), uuid, n -> {
                Notice.Kind kind = Notice.Kind.of(Js.str(n, "kind", ""));
                String player = Rules.uuid(Js.str(n, "player", null));
                return kind == null || !s.users.containsKey(player) ? null : new Note(Js.num(n, "id", 0), kind, player, Js.bool(n, "read", false));
            });
            if (!l.isEmpty()) {
                s.notes.put(uuid, List.copyOf(l));
            }
            s.readDiscover(uuid, o);
        }
        s.nextReportId = Math.max(1, Js.num(o, "nextReportId", 1));
        long end = System.currentTimeMillis() + FriendService.requestMs;
        s.requests.forEach((from, to) -> to.keySet()
                .forEach(t -> s.requestEnds.computeIfAbsent(from, k -> new HashMap<>()).putIfAbsent(t, end)));
        for (String uuid : s.users.keySet()) {
            s.readSorted(uuid, Js.obj(Js.obj(o, "sorted"), uuid));
            s.readPrivacy(uuid, Js.obj(Js.obj(o, "privacy"), uuid));
            JsonObject t = Js.obj(Js.obj(o, "statusTexts"), uuid);
            if (t != null) {
                s.statuses.put(uuid, new Status(StatusText.read(Js.obj(t, "own")), StatusText.read(Js.obj(t, "shown"))));
            }
            if (!o.has("privacy")) { // from before: everybody could invite everybody and saw who was there, see V7
                User u = s.users.get(uuid);
                u.lastVisible = s.settingsOf(uuid).presenceMode.equals("invisible") ? 0 : u.lastSeen;
                s.levels.computeIfAbsent(uuid, k -> new EnumMap<>(Privacy.Key.class)).put(Privacy.Key.PARTY, Privacy.Level.EVERYONE);
            }
        }
        return s;
    }

    private void readDiscover(String uuid, JsonObject o) {
        JsonObject x = Js.obj(Js.obj(o, "sharing"), uuid);
        if (x != null) {
            sharing.put(uuid, new Sharing(Discover.kinds(Js.strings(x, "feed")), Js.bool(x, "levels", false), Js.bool(x, "history", false)));
        }
        List<Deed> l = Js.list(Js.obj(o, "deeds"), uuid, d -> {
            Activity.Kind kind = Activity.Kind.of(Js.str(d, "kind", ""));
            return kind == null ? null : new Deed(Js.num(d, "at", 0), kind, Js.str(d, "detail", ""), Js.bool(d, "friendsOnly", true));
        });
        if (!l.isEmpty()) {
            deeds.put(uuid, List.copyOf(l));
        }
        JsonObject with = Js.obj(Js.obj(o, "sharedServers"), uuid);
        for (String b : with == null ? Set.<String>of() : with.keySet()) {
            sharedServers.computeIfAbsent(uuid, k -> new HashMap<>()).put(b, List.copyOf(Js.list(with, b, SharedServer::read)));
        }
    }

    private void readSorted(String uuid, JsonObject o) {
        for (Folder f : Js.list(o, "folders", Folder::read)) {
            folders.computeIfAbsent(uuid, k -> new TreeMap<>()).put(f.id, f);
        }
        JsonObject m = Js.obj(o, "friends");
        for (String friend : m == null ? Set.<String>of() : m.keySet()) {
            FriendMeta meta = FriendMeta.NONE.with(m.getAsJsonObject(friend));
            if (friends.getOrDefault(uuid, Map.of()).containsKey(friend) && !meta.isEmpty()) {
                metas.computeIfAbsent(uuid, k -> new HashMap<>()).put(friend, meta);
            }
        }
    }

    private void readPrivacy(String uuid, JsonObject o) {
        JsonObject l = Js.obj(o, "levels");
        for (String id : l == null ? Set.<String>of() : l.keySet()) {
            Privacy.Key key = Privacy.Key.of(id);
            if (key != null) {
                levels.computeIfAbsent(uuid, k -> new EnumMap<>(Privacy.Key.class)).put(key, stored(key, Js.str(l, id, "")));
            }
        }
        JsonObject x = Js.obj(o, "exceptions");
        for (String player : x == null ? Set.<String>of() : x.keySet()) {
            JsonObject rules = x.getAsJsonObject(player);
            for (String id : rules.keySet()) {
                Privacy.Key key = Privacy.Key.of(id);
                if (key != null) {
                    exceptions.computeIfAbsent(uuid, k -> new HashMap<>()).computeIfAbsent(player, k -> new EnumMap<>(Privacy.Key.class))
                            .put(key, Js.bool(rules, id, false));
                }
            }
        }
    }
}
