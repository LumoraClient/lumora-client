package dev.lumora.social.server;

import com.google.gson.JsonArray;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.FriendWorld;
import dev.lumora.social.model.Privacy.Key;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.SharedWorld;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Worlds players open for their friends, in memory only. Who sees and joins one is decided here; the connection of each guest
 * then runs through the {@link RelayServer}, so nobody learns an address.
 *
 * <p>Friends with {@link #CAP} are told of a world with {@code world}, and everything they may not know looks like a world that
 * is not there. Every second it is checked again whether each guest may still be there.
 */
final class WorldService {
    static final String CAP = "worlds";
    /** How long a world and its guests stay if the host has lost the connection to this server. Lowered by tests. */
    static long lostMs = 60_000;
    private static final long DAY = 24L * 3600 * 1000;
    private static final int INVITED_MAX = 200;

    private static final class World {
        final String id = Hub.randomId(12);
        final String host;
        /** The game it is open in; null while its connection is lost. */
        Hub.Client client;
        long lost;
        String version;
        String name;
        /** Every friend may join, otherwise only the invited ones. */
        boolean friends;
        int max;
        final Set<String> invited = new LinkedHashSet<>();
        /** Sent away by the host: until they are invited again there is no such world for them. */
        final Set<String> removed = new HashSet<>();
        final Map<String, RelayServer.Tunnel> guests = new LinkedHashMap<>();

        World(String host, Hub.Client client) {
            this.host = host;
            this.client = client;
        }
    }

    private final Hub hub;
    private RelayServer relay;
    /** By host. */
    private final Map<String, World> worlds = new HashMap<>();
    /** Host to friend to what the friend was told last; only worlds that are there for them. */
    private final Map<String, Map<String, String>> told = new HashMap<>();
    /** What went through the tunnels of each account today, in bytes: as the host and as a guest. */
    private final Map<String, Long> used = new HashMap<>();
    private long day;

    WorldService(Hub hub) {
        this.hub = hub;
        hub.on("world.open", LimitService.Limit.RATE_WORLDS, this::open);
        hub.on("world.close", LimitService.Limit.RATE_WORLDS, this::close);
        hub.onUnlessMuted("world.invite", LimitService.Limit.RATE_WORLD_INVITES, this::invite);
        hub.on("world.join", LimitService.Limit.RATE_WORLD_JOINS, this::join);
        hub.on("world.kick", LimitService.Limit.RATE_WORLDS, this::kick);
    }

    /** From now on worlds can be shared. */
    void listen(InetSocketAddress bind) throws IOException {
        relay = new RelayServer(bind);
        run();
    }

    boolean ready() {
        return relay != null;
    }

    /** The port of the tunnels. */
    int port() {
        return relay.port();
    }

    void stop() {
        if (relay != null) {
            relay.close();
        }
    }

    // ------------------------------------------------------------------ the host

    /** Opens the world, or changes how it is open. */
    private Js.Obj open(Hub.Request r) {
        if (!ready()) {
            throw new Hub.Refusal("world.off");
        }
        String version = Rules.clean(Js.str(r.body(), "version", ""), Rules.WORLD_VERSION_MAX, false);
        long max = Js.num(r.body(), "max", 1);
        if (version.isEmpty() || max < 1) {
            throw new Hub.Refusal("world.invalid");
        }
        World w = worlds.get(r.me());
        if (w != null && w.client == null && w.id.equals(Js.str(r.body(), "id", ""))) {
            w.client = r.client(); // back again, with everybody who is in it
        }
        if (w != null && w.client != r.client()) {
            end(w); // another game of the same player
            w = null;
        }
        if (w == null) {
            w = new World(r.me(), r.client());
            worlds.put(r.me(), w);
        }
        w.version = version;
        w.name = Rules.clean(Js.str(r.body(), "name", ""), Rules.WORLD_NAME_MAX, false);
        w.friends = Js.bool(r.body(), "friends", false);
        w.max = (int) Math.min(max, hub.limits.get(LimitService.Limit.WORLD_GUESTS));
        show(w);
        return null;
    }

    private Js.Obj close(Hub.Request r) {
        World w = worlds.get(r.me());
        if (w != null && w.client == r.client()) {
            end(w);
        }
        return null;
    }

    private World own(Hub.Request r) {
        World w = worlds.get(r.me());
        if (w == null || w.client != r.client()) {
            throw new Hub.Refusal("world.none");
        }
        return w;
    }

    private Js.Obj invite(Hub.Request r) {
        World w = own(r);
        String other = Hub.uuidArg(r.body());
        if (!hub.privacy.friends(r.me(), other)) {
            throw new Hub.Refusal("world.friends_only");
        }
        // offline, invisible, blocked, not allowed and with an older Lumora get the same answer, as in a party
        if (!hub.privacy.mayInviteToParty(r.me(), other) || hub.sessions(other).stream().noneMatch(c -> c.caps.contains(CAP))) {
            throw new Hub.Refusal("world.cannot_invite", hub.accounts.profile(other).name);
        }
        if (!w.invited.contains(other) && w.invited.size() >= INVITED_MAX) {
            throw new Hub.Refusal("world.full", String.valueOf(INVITED_MAX));
        }
        w.removed.remove(other);
        w.invited.add(other);
        show(w);
        FriendWorld seen = seen(other, r.me());
        if (seen == null) { // an invisible host is not there, and would be with an invitation
            w.invited.remove(other);
            show(w);
            throw new Hub.Refusal("world.hidden");
        }
        hub.sendTo(other, CAP, Js.op("world.invited").put("uuid", r.me()).put("world", seen.json()).toString());
        return null;
    }

    /** Sends a guest away or takes an invitation back. */
    private Js.Obj kick(Hub.Request r) {
        World w = own(r);
        String other = Hub.uuidArg(r.body());
        w.invited.remove(other);
        if (hub.privacy.friends(r.me(), other)) {
            w.removed.add(other);
        }
        RelayServer.Tunnel t = w.guests.remove(other);
        if (t != null) {
            t.end(Rules.TUNNEL_REMOVED);
        }
        show(w);
        return null;
    }

    // ------------------------------------------------------------------ guests

    private Js.Obj join(Hub.Request r) {
        String host = Hub.uuidArg(r.body());
        FriendWorld seen = ready() ? seen(r.me(), host) : null;
        if (seen == null) { // whatever the reason is
            throw new Hub.Refusal("world.unavailable");
        }
        World w = worlds.get(host);
        if (!w.version.equals(Js.str(r.body(), "version", ""))) {
            throw new Hub.Refusal("world.version", w.version);
        }
        RelayServer.Tunnel before = w.guests.get(r.me());
        if (before == null && w.guests.size() >= w.max) {
            throw new Hub.Refusal("world.full", String.valueOf(w.max));
        }
        if (usedUp(host) || usedUp(r.me())) {
            throw new Hub.Refusal("world.data");
        }
        if (relay.tunnels() >= hub.limits.get(LimitService.Limit.WORLD_TUNNELS)) {
            throw new Hub.Refusal("world.busy");
        }
        if (before != null) {
            before.end(1000);
        }
        RelayServer.Opened o = relay.open(t -> ended(host, r.me(), t));
        w.guests.remove(r.me());
        w.guests.put(r.me(), o.tunnel());
        w.client.conn.send(Js.op("world.guest").put("guest", hub.accounts.profile(r.me()).json()).put("ticket", o.hostTicket()).toString());
        show(w);
        return r.ok().put("ticket", o.guestTicket());
    }

    private void ended(String host, String guest, RelayServer.Tunnel t) {
        synchronized (hub) {
            count(host, guest, t);
            World w = worlds.get(host);
            if (w != null && w.guests.remove(guest, t)) {
                show(w);
            }
        }
    }

    /** Whether this guest may stay. What only hides the world from others does not matter to somebody who is in it. */
    private boolean allowed(World w, String guest) {
        return hub.privacy.friends(guest, w.host) && !hub.privacy.blocked(guest, w.host) && !hub.accounts.banned(guest)
                && !hub.accounts.banned(w.host);
    }

    // ------------------------------------------------------------------ what others see

    /** The world of {@code host} as {@code viewer} sees it, or null. */
    private FriendWorld seen(String viewer, String host) {
        World w = worlds.get(host);
        if (w == null || w.client == null || !allowed(w, viewer) || w.removed.contains(viewer)
                || !hub.privacy.may(viewer, host, Key.ONLINE)) {
            return null;
        }
        boolean invited = w.invited.contains(viewer);
        // whoever may not know on which server somebody plays does not see the world either
        if (!invited && !(w.friends && hub.privacy.may(viewer, host, Key.SERVER))) {
            return null;
        }
        return new FriendWorld(w.version, w.guests.size() + 1, w.max, hub.accounts.mutedUntil(host) != 0 ? "" : w.name, invited);
    }

    /** Tells the host and the friends how the world is now. */
    private void show(World w) {
        if (w.client != null) {
            w.client.conn.send(Js.op("world.mine").put("world", new SharedWorld(w.id, w.friends, w.max, profiles(w.guests.keySet()),
                    profiles(w.invited)).json()).toString());
        }
        tell(w.host);
    }

    private List<Profile> profiles(Set<String> uuids) {
        return uuids.stream().map(hub.accounts::profile).toList();
    }

    /** Tells each friend who sees something else now, and nobody else. */
    void tell(String host) {
        Map<String, String> before = told.getOrDefault(host, Map.of());
        if (before.isEmpty() && !worlds.containsKey(host)) {
            return;
        }
        Set<String> who = new LinkedHashSet<>(before.keySet());
        who.addAll(hub.friends.of(host));
        Map<String, String> after = new HashMap<>();
        for (String f : who) {
            if (!hub.online(f)) {
                continue;
            }
            FriendWorld w = seen(f, host);
            String now = w == null ? null : w.json().toString();
            if (now != null) {
                after.put(f, now);
            }
            if (!Objects.equals(now, before.get(f))) {
                hub.sendTo(f, CAP, Js.op("world").put("uuid", host).put("world", w == null ? null : w.json()).toString());
            }
        }
        if (after.isEmpty()) {
            told.remove(host);
        } else {
            told.put(host, after);
        }
    }

    /** All worlds the player sees. */
    void welcome(Hub.Client c) {
        if (!ready() || !c.caps.contains(CAP)) {
            return;
        }
        String me = c.profile.uuid;
        JsonArray list = new JsonArray();
        for (String host : List.copyOf(worlds.keySet())) {
            tell(host);
            FriendWorld w = host.equals(me) ? null : seen(me, host);
            if (w != null) {
                list.add(Js.obj().put("uuid", host).put("world", w.json()).json());
            }
        }
        c.conn.send(Js.op("worlds").put("worlds", list).toString());
    }

    // ------------------------------------------------------------------ the end

    /** A connection is gone: friends see no world any more, but its guests stay for a while. Within a change of the presence. */
    void gone(Hub.Client c) {
        World w = worlds.get(c.profile.uuid);
        if (w != null && w.client == c) {
            w.client = null;
            w.lost = System.currentTimeMillis();
        }
    }

    private void end(World w) {
        worlds.remove(w.host, w);
        w.guests.forEach((g, t) -> {
            count(w.host, g, t);
            t.end(Rules.TUNNEL_CLOSED);
        });
        w.guests.clear();
        if (w.client != null) {
            w.client.conn.send(Js.op("world.mine").toString());
        }
        tell(w.host);
    }

    /** Every second. */
    void run() {
        if (!ready()) {
            return;
        }
        relay.speed(hub.limits.get(LimitService.Limit.WORLD_SPEED) * 1024);
        long now = System.currentTimeMillis();
        if (now / DAY != day) {
            day = now / DAY;
            used.clear();
        }
        for (World w : List.copyOf(worlds.values())) {
            if (w.client == null && now - w.lost > lostMs || !hub.state.users.containsKey(w.host)) {
                end(w);
                continue;
            }
            List<String> leave = new ArrayList<>();
            w.guests.forEach((g, t) -> {
                count(w.host, g, t);
                boolean data = usedUp(w.host) || usedUp(g);
                if (data || !allowed(w, g)) {
                    t.end(data ? Rules.TUNNEL_DATA : Rules.TUNNEL_REMOVED);
                    leave.add(g);
                }
            });
            leave.forEach(w.guests::remove);
            if (w.invited.removeIf(i -> !hub.privacy.friends(i, w.host)) || !leave.isEmpty()) {
                show(w);
            } else {
                tell(w.host);
            }
        }
    }

    private void count(String host, String guest, RelayServer.Tunnel t) {
        long bytes = t.takeBytes();
        if (bytes > 0) {
            used.merge(host, bytes, Long::sum);
            used.merge(guest, bytes, Long::sum);
        }
    }

    private boolean usedUp(String uuid) {
        return used.getOrDefault(uuid, 0L) >= hub.limits.get(LimitService.Limit.WORLD_DATA) << 20;
    }
}
