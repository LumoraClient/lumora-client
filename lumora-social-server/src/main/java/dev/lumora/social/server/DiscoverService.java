package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Activity;
import dev.lumora.social.model.Activity.Kind;
import dev.lumora.social.model.Discover;
import dev.lumora.social.model.Friendship;
import dev.lumora.social.model.Notice;
import dev.lumora.social.model.Privacy.Key;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.ProfileInfo;
import dev.lumora.social.model.SharedServer;
import dev.lumora.social.model.Suggestion;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Finding other players, following them, and what players let friends and followers know of what they do.
 *
 * <p>Nothing of it happens until a player switches it on: nobody is suggested, followed or has activities by default. A list
 * of suggestions says nothing about who is there, and what two players have in common is only named as far as the profile
 * shows it anyway. An activity never tells more than the privacy settings allow otherwise, is never made while the player
 * cannot be seen, and is gone for good once the player switches its kind off.
 */
final class DiscoverService {
    static final String CAP = "discover";
    static final long KEPT_MS = 14L * 24 * 3600 * 1000;
    /** Activities kept of one player. */
    static final int KEPT = 30;
    /** Joining the same server again is nothing new for so long. */
    private static final long SERVER_AGAIN_MS = 12L * 3600 * 1000;
    /** Players looked at for one list of suggestions, others the next day: the work must not grow with the accounts. */
    private static final int LOOKED_AT = 2000;
    private static final int HIDDEN_MAX = 1000;
    private static final int WORN_MAX = 500;
    /** Hours in worlds that are an activity. */
    private static final int[] MILESTONES = {10, 50, 100, 250, 500, 1000, 2500, 5000};

    private final Hub hub;
    private final State state;
    /** Two friends ("a|b" with the smaller uuid first) to servers and minutes that are not part of the state yet. */
    private final Map<String, Map<String, Long>> met = new HashMap<>();

    DiscoverService(Hub hub) {
        this.hub = hub;
        this.state = hub.state;
        hub.onFor("player.find", CAP, LimitService.Limit.RATE_FIND, this::find);
        hub.onFor("discover.list", CAP, LimitService.Limit.RATE_DISCOVER, this::suggestions);
        hub.onFor("discover.hide", CAP, LimitService.Limit.RATE_CHANGES, this::hide);
        hub.onFor("discover.unhide", CAP, LimitService.Limit.RATE_CHANGES, this::unhide);
        hub.onFor("discover.set", CAP, LimitService.Limit.RATE_PROFILE, this::set);
        hub.onFor("follow.add", CAP, LimitService.Limit.RATE_FOLLOWS, this::follow);
        hub.onFor("follow.remove", CAP, LimitService.Limit.RATE_CHANGES, r -> unfollow(r, r.me(), Hub.uuidArg(r.body())));
        hub.onFor("follow.drop", CAP, LimitService.Limit.RATE_CHANGES, r -> unfollow(r, Hub.uuidArg(r.body()), r.me()));
        hub.onFor("feed.list", CAP, LimitService.Limit.RATE_FEED, this::feed);
        hub.onFor("feed.delete", CAP, LimitService.Limit.RATE_CHANGES, this::deleteDeed);
    }

    // ------------------------------------------------------------------ finding players

    /**
     * By the full name, the uuid or a link to the profile. Somebody who may not be found, whose profile is not to be seen and
     * who does not exist are the same answer.
     */
    private Js.Obj find(Hub.Request r) {
        String me = r.me();
        String asked = Js.str(r.body(), "q", "").strip();
        String linked = Rules.linkedPlayer(asked);
        String uuid = linked != null ? linked : Rules.uuid(asked);
        State.User u = uuid != null ? state.users.get(uuid) : hub.friends.named(me, asked);
        boolean there = u != null && (u.uuid.equals(me) || hub.friends.knows(me, u.uuid)
                || hub.privacy.finds(me, u.uuid) && hub.privacy.seesProfile(me, u.uuid));
        return r.ok().put("player", there ? hub.accounts.profile(u.uuid).json() : null);
    }

    private Js.Obj suggestions(Hub.Request r) {
        String me = r.me();
        Set<String> open = new HashSet<>();
        state.levels.forEach((uuid, levels) -> {
            if (levels.containsKey(Key.DISCOVER)) {
                open.add(uuid);
            }
        });
        state.exceptions.forEach((uuid, players) -> {
            if (players.getOrDefault(me, Map.of()).containsKey(Key.DISCOVER)) {
                open.add(uuid);
            }
        });
        // the same all day, so that asking again shows nothing about anybody, and another order for each player
        long day = System.currentTimeMillis() / 86_400_000;
        record Candidate(String uuid, int order) {
        }
        List<Candidate> all = new ArrayList<>();
        open.forEach(uuid -> all.add(new Candidate(uuid, (me + day + uuid).hashCode() * 0x9E3779B9)));
        all.sort(Comparator.comparingInt(Candidate::order).thenComparing(Candidate::uuid));
        List<Suggestion> found = new ArrayList<>();
        int looked = 0;
        for (Candidate c : all) {
            if (suggested(me, c.uuid)) {
                found.add(suggestion(me, c.uuid));
                if (++looked >= LOOKED_AT) {
                    break;
                }
            }
        }
        found.sort(Comparator.comparingInt(s -> -(3 * s.mutual() + 2 * s.interests().size() + 2 * s.servers().size()))); // keeps the order
        return r.ok().put("players", Js.array(found.subList(0, Math.min(Rules.SUGGESTIONS_MAX, found.size())), Suggestion::json));
    }

    private boolean suggested(String me, String player) {
        return !me.equals(player) && !hub.privacy.friends(me, player) && hub.privacy.may(me, player, Key.DISCOVER)
                && hub.privacy.seesProfile(me, player) && !hub.accounts.banned(player) && !state.asked(me, player) && !state.asked(player, me)
                && !state.follows(me, player) && !state.hidden.getOrDefault(me, Map.of()).containsKey(player);
    }

    private Suggestion suggestion(String me, String player) {
        ProfileInfo own = state.profileOf(me);
        ProfileInfo p = state.shownProfile(player);
        return new Suggestion(hub.accounts.profile(player), p.color(), p.banner(), hub.privacy.mutual(me, player).size(),
                hub.privacy.seesPart(me, player, Key.ABOUT) ? common(own.interests(), p.interests()) : List.of(),
                hub.privacy.seesPart(me, player, Key.FAVORITE_SERVERS) ? common(own.servers(), p.servers()) : List.of());
    }

    private static List<String> common(List<String> a, List<String> b) {
        return a.stream().filter(b::contains).toList();
    }

    /** Whether the account exists makes no difference to the answer. */
    private Js.Obj hide(Hub.Request r) {
        String player = Hub.uuidArg(r.body());
        if (state.users.containsKey(player) && !player.equals(r.me())) {
            Map<String, Long> all = state.hidden.getOrDefault(r.me(), Map.of());
            if (all.size() >= HIDDEN_MAX && !all.containsKey(player)) {
                all.entrySet().stream().min(Map.Entry.comparingByValue()).ifPresent(e -> state.hide(r.me(), e.getKey(), 0));
            }
            state.hide(r.me(), player, System.currentTimeMillis());
            send(r.me());
        }
        return null;
    }

    private Js.Obj unhide(Hub.Request r) {
        for (String player : List.copyOf(state.hidden.getOrDefault(r.me(), Map.of()).keySet())) {
            state.hide(r.me(), player, 0);
        }
        send(r.me());
        return null;
    }

    // ------------------------------------------------------------------ what the player switches on

    /** Only what is in the request changes. Switching off deletes what there is. */
    private Js.Obj set(Hub.Request r) {
        String me = r.me();
        State.Sharing before = state.sharingOf(me);
        Set<Kind> feed = before.feed();
        JsonElement kinds = r.body().get("feed");
        if (kinds != null) {
            List<String> ids = Js.strings(r.body(), "feed");
            feed = Discover.kinds(ids);
            if (!kinds.isJsonArray() || feed.size() != kinds.getAsJsonArray().size()) {
                throw new Hub.Refusal("settings.invalid");
            }
        }
        State.Sharing now = new State.Sharing(feed, flag(r.body(), "levels", before.levels()), flag(r.body(), "history", before.history()));
        if (now.equals(before)) {
            return null;
        }
        state.sharing(me, now);
        state.deeds(me, state.deedsOf(me).stream().filter(d -> now.feed().contains(d.kind())).toList());
        if (!now.feed().contains(Kind.COSMETIC)) {
            state.worn(me, Set.of());
        } else if (!before.feed().contains(Kind.COSMETIC)) {
            Set<String> worn = new HashSet<>(); // what is worn already is not new
            hub.sessions(me).forEach(c -> worn.addAll(ids(c.cosmetics)));
            state.worn(me, worn);
        }
        if (!now.history()) {
            forgetServers(me);
        }
        send(me);
        return null;
    }

    private static boolean flag(JsonObject o, String key, boolean before) {
        JsonElement e = o.get(key);
        if (e == null) {
            return before;
        }
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean()) {
            throw new Hub.Refusal("settings.invalid");
        }
        return e.getAsBoolean();
    }

    // ------------------------------------------------------------------ follows

    private Js.Obj follow(Hub.Request r) {
        String me = r.me();
        String player = Hub.uuidArg(r.body());
        hub.accounts.checkMuted(me);
        if (player.equals(me)) {
            throw new Hub.Refusal("follow.self");
        }
        if (hub.privacy.friends(me, player)) {
            throw new Hub.Refusal("follow.friend");
        }
        if (state.follows(me, player) && hub.privacy.mayFollow(me, player)) {
            return null;
        }
        if (following(me).size() >= hub.limits.get(LimitService.Limit.FOLLOWING)) {
            throw new Hub.Refusal("follow.too_many", hub.limits.text(LimitService.Limit.FOLLOWING));
        }
        // no such account, blocked and not wanted are the same
        if (!hub.privacy.mayFollow(me, player)
                || state.followers.getOrDefault(player, Map.of()).size() >= hub.limits.get(LimitService.Limit.FOLLOWERS)) {
            throw new Hub.Refusal("follow.not_accepting");
        }
        hub.limits.take(me, player, LimitService.Limit.RATE_FOLLOWS_PLAYER); // or the same player is told again and again
        state.follow(me, player, System.currentTimeMillis());
        hub.notices.add(player, Notice.Kind.FOLLOWER, me);
        send(me);
        send(player);
        return null;
    }

    /** By the one who follows, or by the one who is followed. */
    private Js.Obj unfollow(Hub.Request r, String who, String player) {
        if (state.unfollow(who, player)) {
            hub.notices.takeBack(player, Notice.Kind.FOLLOWER, who);
            send(who);
            send(player);
        }
        return null;
    }

    /** The two are friends now, or one blocked the other: nobody follows any more. */
    void separate(String a, String b) {
        boolean ab = state.unfollow(a, b);
        boolean ba = state.unfollow(b, a);
        if (ab || ba) {
            hub.notices.takeBack(b, Notice.Kind.FOLLOWER, a);
            hub.notices.takeBack(a, Notice.Kind.FOLLOWER, b);
            send(a);
            send(b);
        }
    }

    /** Whom the player follows, as far as that is still allowed. Nobody is told the moment it is not. */
    private List<String> following(String uuid) {
        return state.follows.getOrDefault(uuid, Map.of()).keySet().stream().filter(p -> hub.privacy.mayFollow(uuid, p)).toList();
    }

    private List<String> followers(String uuid) {
        return state.followers.getOrDefault(uuid, Map.of()).keySet().stream().filter(p -> hub.privacy.mayFollow(p, uuid)).toList();
    }

    /** For the player card; {@code offered} says what any stranger is told, also to somebody who is blocked. */
    JsonObject card(String me, String other, boolean visible) {
        return Js.obj().put("following", state.follows(me, other) && hub.privacy.mayFollow(me, other))
                .put("follower", state.follows(other, me) && hub.privacy.mayFollow(other, me))
                .put("offered", visible && !me.equals(other) && hub.privacy.seesPart(me, other, Key.FOLLOW)).json();
    }

    // ------------------------------------------------------------------ activities

    /** Newest first: of friends, of players the asker follows, and the own ones. */
    private Js.Obj feed(Hub.Request r) {
        String me = r.me();
        long before = Js.num(r.body(), "before", 0);
        long oldest = System.currentTimeMillis() - KEPT_MS;
        Set<String> players = new HashSet<>(hub.friends.of(me));
        players.addAll(following(me));
        players.add(me);
        record Entry(String uuid, State.Deed deed) {
        }
        List<Entry> all = new ArrayList<>();
        for (String p : players) {
            boolean near = p.equals(me) || hub.privacy.friends(me, p);
            Map<Kind, Boolean> sees = new EnumMap<>(Kind.class);
            for (State.Deed d : state.deedsOf(p)) {
                if ((before <= 0 || d.at() < before) && d.at() >= oldest && (near || !d.friendsOnly())
                        && sees.computeIfAbsent(d.kind(), k -> hub.privacy.seesActivity(me, p, k))) {
                    all.add(new Entry(p, d));
                }
            }
        }
        all.sort(Comparator.comparingLong((Entry e) -> -e.deed.at()).thenComparing(Entry::uuid));
        int n = Math.min(Rules.ACTIVITY_PAGE, all.size());
        while (n > 0 && n < all.size() && all.get(n).deed.at() == all.get(n - 1).deed.at()) {
            n++; // the next page begins before this moment
        }
        return r.ok().put("list", Js.array(all.subList(0, n), e -> json(e.uuid, e.deed))).put("more", n < all.size());
    }

    private JsonObject json(String uuid, State.Deed d) {
        return new Activity(d.at(), d.kind(), hub.accounts.profile(uuid), d.detail()).json();
    }

    private Js.Obj deleteDeed(Hub.Request r) {
        long at = Js.num(r.body(), "at", 0);
        state.deeds(r.me(), state.deedsOf(r.me()).stream().filter(d -> d.at() != at).toList());
        return null;
    }

    private boolean shares(String uuid, Kind kind) {
        return state.sharingOf(uuid).feed().contains(kind);
    }

    private void add(String uuid, Kind kind, String detail, boolean friendsOnly) {
        if (!state.users.containsKey(uuid) || !shares(uuid, kind)) {
            return;
        }
        List<State.Deed> l = new ArrayList<>(state.deedsOf(uuid));
        long at = Math.max(System.currentTimeMillis(), l.isEmpty() ? 0 : l.get(l.size() - 1).at() + 1);
        l.add(new State.Deed(at, kind, detail, friendsOnly));
        state.deeds(uuid, l.size() > KEPT ? l.subList(l.size() - KEPT, l.size()) : l);
    }

    /** The administration gave the player this rank. */
    void rank(String uuid, String rank) {
        add(uuid, Kind.RANK, rank, false);
    }

    /** The player is on this server now. */
    void joined(String uuid, String detail) {
        String address = publicServer(detail);
        if (address == null || !shares(uuid, Kind.SERVER) || hub.privacy.withdrawn(uuid)) {
            return;
        }
        long since = System.currentTimeMillis() - SERVER_AGAIN_MS;
        if (state.deedsOf(uuid).stream().noneMatch(d -> d.kind() == Kind.SERVER && d.detail().equals(address) && d.at() > since)) {
            add(uuid, Kind.SERVER, address, false);
        }
    }

    /** Null for what is no name of a server: a bare number is mostly the computer of somebody. */
    private static String publicServer(String detail) {
        String address = Rules.server(detail);
        return address == null || address.matches("[0-9.]+(:[0-9]+)?") ? null : address;
    }

    /** The player put these on. While nobody can see it, it does not count and is still new later. */
    void wears(String uuid, JsonArray loadout, String scope) {
        if (loadout == null || !shares(uuid, Kind.COSMETIC) || hub.privacy.withdrawn(uuid)) {
            return;
        }
        Set<String> worn = new HashSet<>(state.worn.getOrDefault(uuid, Set.of()));
        List<String> fresh = ids(loadout).stream().filter(id -> !worn.contains(id)).toList();
        if (!fresh.isEmpty() && worn.size() + fresh.size() <= WORN_MAX) {
            worn.addAll(fresh);
            state.worn(uuid, worn);
            add(uuid, Kind.COSMETIC, fresh.get(0), !scope.equals("all")); // one, however much is new
        }
    }

    private static List<String> ids(JsonArray loadout) {
        List<String> l = new ArrayList<>();
        for (JsonElement e : loadout == null ? new JsonArray() : loadout) {
            l.add(Js.str(e.getAsJsonObject(), "id", ""));
        }
        return l;
    }

    /** The time others may see grew. */
    void played(String uuid, long minutesBefore, long minutesNow) {
        for (int i = MILESTONES.length - 1; i >= 0; i--) {
            if (minutesBefore < MILESTONES[i] * 60L && minutesNow >= MILESTONES[i] * 60L) {
                add(uuid, Kind.MILESTONE, String.valueOf(MILESTONES[i]), false);
                return;
            }
        }
    }

    /** From time to time. */
    void prune() {
        long oldest = System.currentTimeMillis() - KEPT_MS;
        for (String uuid : List.copyOf(state.deeds.keySet())) {
            List<State.Deed> l = state.deedsOf(uuid);
            if (l.get(0).at() < oldest) {
                state.deeds(uuid, l.stream().filter(d -> d.at() >= oldest).toList());
            }
        }
    }

    // ------------------------------------------------------------------ what friends have in common

    /** A minute two friends saw each other on a server; {@code a} is the smaller uuid. */
    void together(String a, String b, String server) {
        String address = state.sharingOf(a).history() && state.sharingOf(b).history() ? publicServer(server) : null;
        if (address != null) {
            met.computeIfAbsent(a + "|" + b, k -> new HashMap<>()).merge(address, 1L, Long::sum);
        }
    }

    /** What was counted becomes part of the state. */
    void store() {
        long now = System.currentTimeMillis();
        met.forEach((pair, servers) -> {
            String a = pair.substring(0, 32);
            String b = pair.substring(33);
            if (hub.privacy.friends(a, b)) {
                List<SharedServer> l = new ArrayList<>(state.sharedServers(a, b));
                servers.forEach((address, minutes) -> meet(l, address, minutes, now));
                l.sort(Comparator.comparingLong(s -> -s.minutes()));
                state.sharedServers(a, b, l);
            }
        });
        met.clear();
    }

    private static void meet(List<SharedServer> l, String address, long minutes, long now) {
        for (int i = 0; i < l.size(); i++) {
            SharedServer s = l.get(i);
            if (s.address().equals(address)) {
                l.set(i, new SharedServer(address, s.minutes() + minutes, s.first()));
                return;
            }
        }
        if (l.size() >= Rules.SHARED_SERVERS_MAX) {
            l.remove(l.stream().min(Comparator.comparingLong(SharedServer::minutes)).orElseThrow());
        }
        l.add(new SharedServer(address, minutes, now - minutes * 60_000));
    }

    void forgetServers(String uuid) {
        met.keySet().removeIf(pair -> pair.contains(uuid));
        for (String f : List.copyOf(hub.friends.of(uuid))) {
            state.sharedServers(uuid, f, List.of());
        }
    }

    /** The level as far as the viewer wants to see one, and the servers both let be kept. */
    void card(String viewer, String player, Js.Obj card) {
        Long since = state.friends.getOrDefault(viewer, Map.of()).get(player);
        if (since == null) {
            return;
        }
        if (state.sharingOf(viewer).levels()) {
            card.put("friendship", Friendship.of(since, state.together(viewer, player), System.currentTimeMillis()).json());
        }
        List<SharedServer> servers = state.sharedServers(viewer, player);
        if (!servers.isEmpty()) {
            card.put("shared", Js.array(servers, SharedServer::json));
        }
    }

    // ------------------------------------------------------------------ views

    private Discover view(String uuid) {
        State.Sharing s = state.sharingOf(uuid);
        return new Discover(s.feed(), s.levels(), s.history(), profiles(following(uuid)), profiles(followers(uuid)),
                state.hidden.getOrDefault(uuid, Map.of()).size());
    }

    /** By name. */
    private List<Profile> profiles(Collection<String> uuids) {
        return uuids.stream().map(hub.accounts::profile)
                .sorted(Comparator.comparing((Profile p) -> p.name.toLowerCase(Locale.ROOT)).thenComparing(p -> p.uuid)).toList();
    }

    private void send(String uuid) {
        if (hub.online(uuid)) {
            hub.sendTo(uuid, CAP, view(uuid).json().toString());
        }
    }

    void welcome(Hub.Client c) {
        if (c.caps.contains(CAP)) {
            c.conn.send(view(c.profile.uuid).json().toString());
        }
    }

    /** Before the friendships of the account end. */
    void forgetAccount(String uuid) {
        met.keySet().removeIf(pair -> pair.contains(uuid));
        for (String p : List.copyOf(state.follows.getOrDefault(uuid, Map.of()).keySet())) {
            state.unfollow(uuid, p);
            send(p);
        }
        for (String p : List.copyOf(state.followers.getOrDefault(uuid, Map.of()).keySet())) {
            state.unfollow(p, uuid);
            send(p);
        }
        for (String p : List.copyOf(state.hidden.keySet())) {
            if (state.hidden.get(p).containsKey(uuid)) {
                state.hide(p, uuid, 0);
                send(p);
            }
        }
    }

    /** All that is kept, for the export. */
    JsonObject export(String uuid) {
        store();
        JsonObject o = view(uuid).json();
        o.remove("op");
        o.add("notSuggested", Js.array(profiles(state.hidden.getOrDefault(uuid, Map.of()).keySet()), Profile::json));
        o.add("activities", Js.array(state.deedsOf(uuid), d -> json(uuid, d)));
        o.add("knownCosmetics", Js.array(state.worn.getOrDefault(uuid, Set.of()).stream().sorted().toList(), Js::prim));
        JsonArray with = new JsonArray();
        for (String f : hub.friends.of(uuid)) {
            List<SharedServer> l = state.sharedServers(uuid, f);
            if (!l.isEmpty()) {
                with.add(Js.obj().put("uuid", f).put("name", hub.accounts.profile(f).name).put("servers", Js.array(l, SharedServer::json)).json());
            }
        }
        o.add("serversWithFriends", with);
        return o;
    }
}
