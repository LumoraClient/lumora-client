package dev.lumora.social.server;

import com.google.gson.JsonArray;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendRequest;
import dev.lumora.social.model.Notice.Kind;
import dev.lumora.social.model.Profile;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Friends, requests, blocks and the player card. */
final class FriendService {
    /** How long a request stays open, and how long its sender waits after a refusal (shortened by tests). */
    static long requestMs = 7L * 24 * 3600 * 1000;
    static long cooldownMs = 24L * 3600 * 1000;
    /** Entries of the lists sent in one second to those who wait for them, so that a player with many friends delays nobody. */
    private static final int WAITING_ENTRIES = 5_000;

    private final Hub hub;
    private final State state;
    /** Players whose list has a new name or rank in it. */
    private final Set<String> waiting = new LinkedHashSet<>();

    FriendService(Hub hub) {
        this.hub = hub;
        this.state = hub.state;
        hub.onUnlessMuted("friend.request", LimitService.Limit.RATE_FRIEND_REQUESTS, this::request);
        hub.on("friend.accept", LimitService.Limit.RATE_CHANGES, this::accept);
        hub.on("friend.decline", LimitService.Limit.RATE_CHANGES, this::decline);
        hub.on("friend.remove", LimitService.Limit.RATE_CHANGES, this::remove);
        hub.on("block", LimitService.Limit.RATE_BLOCKS, this::block);
        hub.on("unblock", LimitService.Limit.RATE_CHANGES, this::unblock);
        hub.on("player.card", LimitService.Limit.RATE_CARDS, this::card);
    }

    Set<String> of(String uuid) {
        return state.friends.getOrDefault(uuid, Map.of()).keySet();
    }

    private Js.Obj request(Hub.Request r) {
        String me = r.me();
        String name = Js.str(r.body(), "name", "");
        State.User target = named(me, name);
        // whoever may not be found is unknown, except to those who have something to do with them
        if (target == null || !target.uuid.equals(me) && !knows(me, target.uuid) && !hub.privacy.finds(me, target.uuid)) {
            throw new Hub.Refusal("friend.unknown_player", Rules.clean(name, 32, false));
        }
        if (target.uuid.equals(me)) {
            throw new Hub.Refusal("friend.self");
        }
        if (hub.privacy.friends(me, target.uuid)) {
            throw new Hub.Refusal("friend.already", target.name);
        }
        String refusal = hub.privacy.requestRefusal(me, target.uuid);
        if (refusal != null) {
            throw new Hub.Refusal(refusal, target.name);
        }
        if (state.asked(target.uuid, me)) {
            befriend(me, target.uuid); // they asked first: accept
            return null;
        }
        long until = state.cooldown(me, target.uuid);
        if (until != 0) {
            long ms = until - System.currentTimeMillis();
            throw new Hub.Refusal("friend.cooldown", String.valueOf(ms)).retryAfter(ms);
        }
        if (of(me).size() >= hub.limits.get(LimitService.Limit.FRIENDS)) {
            throw new Hub.Refusal("friend.list_full", hub.limits.text(LimitService.Limit.FRIENDS));
        }
        boolean again = state.asked(me, target.uuid);
        if (!again) {
            if (state.open(me).size() >= hub.limits.get(LimitService.Limit.FRIEND_REQUESTS)) {
                throw new Hub.Refusal("friend.too_many_requests");
            }
            if (incoming(target.uuid) >= hub.limits.get(LimitService.Limit.FRIEND_REQUESTS_INCOMING)) {
                throw new Hub.Refusal("friend.not_accepting", target.name);
            }
        }
        long now = System.currentTimeMillis();
        state.request(me, target.uuid, now, now + requestMs);
        if (!again) {
            hub.notices.add(target.uuid, Kind.FRIEND_REQUEST, me);
        }
        sendRequests(me);
        sendRequests(target.uuid);
        return null;
    }

    /** Null if there is none. Two accounts have the same name until the one that lost it logs in again. */
    State.User named(String viewer, String name) {
        return state.users.values().stream().filter(u -> u.name.equalsIgnoreCase(name))
                .max(Comparator.comparingLong((State.User u) -> lastThere(viewer, u)).thenComparing(u -> u.uuid)).orElse(null);
    }

    /** When the player was there last as far as {@code viewer} may know: a login that is hidden from them changes nothing. */
    private long lastThere(String viewer, State.User u) {
        return hub.online(u.uuid) && !hub.privacy.withdrawn(u.uuid) && !hub.privacy.hidden(viewer, u.uuid) ? Long.MAX_VALUE : u.lastVisible;
    }

    /** Whether the player's own data tells of the other one. */
    boolean knows(String me, String other) {
        return hub.privacy.friends(me, other) || state.blocks.getOrDefault(me, Map.of()).containsKey(other) || state.asked(me, other)
                || state.asked(other, me) || state.follows(me, other) || state.follows(other, me);
    }

    private long incoming(String uuid) {
        return state.requests.keySet().stream().filter(from -> state.asked(from, uuid)).count();
    }

    /** Every few seconds: requests that ended go without a word. */
    void endRequests() {
        for (String from : List.copyOf(state.requests.keySet())) {
            for (String to : List.copyOf(state.requests.get(from).keySet())) {
                if (!state.asked(from, to)) {
                    state.dropRequest(from, to);
                    hub.notices.takeBack(to, Kind.FRIEND_REQUEST, from);
                    sendRequests(from);
                    sendRequests(to);
                }
            }
        }
        for (String from : List.copyOf(state.cooldowns.keySet())) {
            for (String to : List.copyOf(state.cooldowns.get(from).keySet())) {
                if (state.cooldown(from, to) == 0) {
                    state.cooldown(from, to, 0);
                }
            }
        }
    }

    private Js.Obj accept(Hub.Request r) {
        String other = Hub.uuidArg(r.body());
        if (!state.asked(other, r.me())) {
            throw new Hub.Refusal("friend.no_request");
        }
        befriend(r.me(), other);
        return null;
    }

    /** {@code a} accepts the request of {@code b}. */
    private void befriend(String a, String b) {
        long max = hub.limits.get(LimitService.Limit.FRIENDS);
        if (of(a).size() >= max) {
            throw new Hub.Refusal("friend.list_full", String.valueOf(max));
        }
        if (of(b).size() >= max) {
            throw new Hub.Refusal("friend.their_list_full", hub.accounts.profile(b).name);
        }
        state.dropRequest(a, b);
        state.dropRequest(b, a);
        state.cooldown(a, b, 0);
        state.cooldown(b, a, 0);
        both(a, b, () -> state.befriend(a, b, System.currentTimeMillis()));
        hub.notices.answered(a, Kind.FRIEND_REQUEST, b);
        hub.notices.answered(b, Kind.FRIEND_REQUEST, a);
        hub.notices.add(b, Kind.FRIEND_ACCEPTED, a);
        hub.discover.separate(a, b);
        for (String x : List.of(a, b)) {
            sendFriends(x);
            sendRequests(x);
            hub.conversations.send(x, Conv.dm(a, b));
        }
    }

    /** Something between two players that can change what others, or the two, see of each of them. */
    private void both(String a, String b, Runnable what) {
        hub.presence.change(a, () -> hub.presence.change(b, what));
    }

    /** Declines a request or takes the own one back. Whoever was declined has to wait before asking again. */
    private Js.Obj decline(Hub.Request r) {
        String other = Hub.uuidArg(r.body());
        if (state.asked(other, r.me())) {
            state.cooldown(other, r.me(), System.currentTimeMillis() + cooldownMs);
            hub.notices.answered(r.me(), Kind.FRIEND_REQUEST, other);
        }
        if (state.asked(r.me(), other)) {
            hub.notices.takeBack(other, Kind.FRIEND_REQUEST, r.me());
        }
        if (dropRequests(r.me(), other)) {
            sendRequests(r.me());
            sendRequests(other);
        }
        return null;
    }

    private boolean dropRequests(String a, String b) {
        boolean any = state.dropRequest(a, b);
        return state.dropRequest(b, a) || any;
    }

    private Js.Obj remove(Hub.Request r) {
        String other = Hub.uuidArg(r.body());
        if (!hub.privacy.friends(r.me(), other)) {
            throw new Hub.Refusal("friend.not_friend");
        }
        both(r.me(), other, () -> unfriend(r.me(), other));
        hub.notices.add(other, Kind.FRIEND_REMOVED, r.me());
        sendFriends(r.me());
        sendFriends(other);
        return null;
    }

    /** Ends a friendship, and with it how the two sorted each other; false if there was none. */
    private boolean unfriend(String a, String b) {
        boolean sortedA = !state.metaOf(a, b).isEmpty();
        boolean sortedB = !state.metaOf(b, a).isEmpty();
        boolean were = state.unfriend(a, b);
        if (sortedA) {
            hub.sorting.tell(a, List.of(b), false);
        }
        if (sortedB) {
            hub.sorting.tell(b, List.of(a), false);
        }
        return were;
    }

    /** Ends the friendship, every open request and what the two share in parties. */
    private Js.Obj block(Hub.Request r) {
        String me = r.me();
        String other = Hub.uuidArg(r.body());
        if (!state.users.containsKey(other)) {
            throw new Hub.Refusal("player.unknown");
        }
        if (other.equals(me)) {
            throw new Hub.Refusal("block.self");
        }
        boolean wereFriends = hub.privacy.friends(me, other);
        boolean requests = knowsRequest(me, other);
        if (state.asked(me, other)) {
            hub.notices.takeBack(other, Kind.FRIEND_REQUEST, me); // as if it had been withdrawn
        }
        both(me, other, () -> {
            state.block(me, other, System.currentTimeMillis());
            unfriend(me, other);
            dropRequests(me, other);
            hub.parties.separate(me, other);
        });
        hub.audit(me, "block", other, null);
        hub.discover.separate(me, other);
        hub.notices.forget(me, other);
        if (wereFriends) {
            hub.notices.add(other, Kind.FRIEND_REMOVED, me); // the same as without a block
        }
        if (wereFriends) {
            sendFriends(me);
            sendFriends(other);
        }
        if (requests) {
            sendRequests(me);
            sendRequests(other);
        }
        hub.accounts.sendSettings(me);
        return null;
    }

    private boolean knowsRequest(String a, String b) {
        return state.asked(a, b) || state.asked(b, a);
    }

    private Js.Obj unblock(Hub.Request r) {
        String other = Hub.uuidArg(r.body());
        if (!state.blocks.getOrDefault(r.me(), Map.of()).containsKey(other)) {
            throw new Hub.Refusal("block.not_blocked");
        }
        both(r.me(), other, () -> state.unblock(r.me(), other));
        hub.audit(r.me(), "unblock", other, null);
        hub.accounts.sendSettings(r.me());
        return null;
    }

    /**
     * What the asker may know of a player. An account that does not show its profile looks like one that does not exist, apart
     * from what is the asker's own: friendship, request, block, shared groups and party.
     */
    private Js.Obj card(Hub.Request r) {
        String me = r.me();
        String other = Hub.uuidArg(r.body());
        State.User u = hub.privacy.seesProfile(me, other) ? state.users.get(other) : null;
        Js.Obj card = Js.obj().put("uuid", other).put("lumora", u != null);
        Long since = state.friends.getOrDefault(me, Map.of()).get(other);
        card.put("friend", since != null).put("friendSince", since == null ? 0 : since);
        card.put("request", state.asked(other, me) ? "in" : state.asked(me, other) ? "out" : "");
        if (u != null) {
            card.put("name", u.name);
            if (hub.privacy.seesRank(me, other)) {
                card.put("rank", hub.accounts.rankId(other));
            }
            PresenceService.View v = hub.presence.view(me, other);
            // for a stranger "offline" and "not to be seen" are the same: no presence at all
            if (since != null || v.presence().online() && !me.equals(other)) {
                card.put("presence", v.presence().json());
            }
            card.put("statusText", v.text() == null ? null : v.text().json()).put("lastSeen", v.lastSeen());
            List<Profile> mutual = mutual(me, other);
            if (!mutual.isEmpty()) {
                card.put("mutual", Js.array(mutual, Profile::json));
            }
            if (r.client().caps.contains(ProfileService.CAP)) {
                card.put("profile", hub.profiles.card(me, other));
            }
        }
        if (r.client().caps.contains(DiscoverService.CAP)) {
            card.put("follow", hub.discover.card(me, other, u != null));
        }
        card.put("groups", hub.groups.shared(me, other));
        card.put("blocked", state.blocks.getOrDefault(me, Map.of()).containsKey(other));
        hub.parties.card(me, other, card);
        return r.ok().put("card", card.json());
    }

    /** By name. That there are none looks like that they are not to be seen. */
    private List<Profile> mutual(String me, String other) {
        List<Profile> l = new ArrayList<>();
        hub.privacy.mutual(me, other).forEach(f -> l.add(hub.accounts.profile(f)));
        l.sort(Comparator.comparing((Profile p) -> p.name.toLowerCase(Locale.ROOT)).thenComparing(p -> p.uuid));
        return l.size() > Rules.MUTUAL_MAX ? l.subList(0, Rules.MUTUAL_MAX) : l;
    }

    /** An account is deleted: to its friends it looks as if it had removed them. */
    void forgetAccount(String uuid) {
        for (String f : List.copyOf(of(uuid))) {
            unfriend(uuid, f);
            sendFriends(f);
        }
        for (String other : requestPeers(uuid)) {
            dropRequests(uuid, other);
            sendRequests(other);
        }
        for (String other : List.copyOf(state.blocks.getOrDefault(uuid, Map.of()).keySet())) {
            state.unblock(uuid, other);
        }
        for (String other : List.copyOf(state.blocks.keySet())) {
            if (state.unblock(other, uuid)) {
                hub.accounts.sendSettings(other);
            }
        }
    }

    // ------------------------------------------------------------------ views

    JsonArray json(String uuid) {
        List<Friend> l = new ArrayList<>();
        for (Map.Entry<String, Long> e : state.friends.getOrDefault(uuid, Map.of()).entrySet()) {
            PresenceService.View v = hub.presence.view(uuid, e.getKey());
            l.add(new Friend(hub.accounts.ranked(e.getKey()), v.presence(), e.getValue(), v.text(), v.lastSeen()));
        }
        return Js.array(l, Friend::json);
    }

    JsonArray requestsJson(String uuid) {
        List<FriendRequest> l = new ArrayList<>();
        state.open(uuid).forEach((to, at) -> l.add(new FriendRequest(hub.accounts.profile(to), false, at, end(uuid, to))));
        for (Map.Entry<String, Map<String, Long>> e : state.requests.entrySet()) {
            if (state.asked(e.getKey(), uuid)) {
                l.add(new FriendRequest(hub.accounts.profile(e.getKey()), true, e.getValue().get(uuid), end(e.getKey(), uuid)));
            }
        }
        l.sort(Comparator.comparingLong(r -> -r.at));
        return Js.array(l, FriendRequest::json);
    }

    private long end(String from, String to) {
        return state.requestEnds.getOrDefault(from, Map.of()).getOrDefault(to, 0L);
    }

    JsonArray blockedJson(String uuid) {
        List<Profile> l = new ArrayList<>();
        for (String b : state.blocks.getOrDefault(uuid, Map.of()).keySet()) {
            l.add(hub.accounts.profile(b));
        }
        l.sort(Comparator.comparing(p -> p.name.toLowerCase(Locale.ROOT)));
        return Js.array(l, Profile::json);
    }

    /** Who has a request from or to the player. */
    Set<String> requestPeers(String uuid) {
        Set<String> s = new HashSet<>(state.requests.getOrDefault(uuid, Map.of()).keySet());
        for (Map.Entry<String, Map<String, Long>> e : state.requests.entrySet()) {
            if (e.getValue().containsKey(uuid)) {
                s.add(e.getKey());
            }
        }
        return s;
    }

    void sendFriends(String uuid) {
        if (hub.online(uuid)) {
            hub.sendTo(uuid, Js.op("friends").put("friends", json(uuid)).toString());
        }
    }

    /** The same within a second or a few: a friend of many has a new name or rank. */
    void sendLater(String uuid) {
        if (hub.online(uuid)) {
            waiting.add(uuid);
        }
    }

    /** Every second. */
    void sendWaiting() {
        int entries = 0;
        for (Iterator<String> it = waiting.iterator(); it.hasNext() && entries < WAITING_ENTRIES; ) {
            String uuid = it.next();
            it.remove();
            entries += of(uuid).size();
            sendFriends(uuid);
        }
    }

    void sendRequests(String uuid) {
        if (hub.online(uuid)) {
            hub.sendTo(uuid, Js.op("requests").put("requests", requestsJson(uuid)).toString());
        }
    }
}
