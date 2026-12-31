package dev.lumora.social.server;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.Rank;
import dev.lumora.social.model.StatusText;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Accounts: names, settings, ranks and punishments. */
final class AccountService {
    private static final long REPORTS_KEPT = 180L * 24 * 3600 * 1000;
    /** Long enough to notice a login that was not the own one; it also says when somebody played. */
    private static final long LOGINS_KEPT = 30L * 24 * 3600 * 1000;
    /** Everything else in the protocol: punishments, ranks, builds, changes of keys. */
    private static final long AUDITS_KEPT = 365L * 24 * 3600 * 1000;

    private final Hub hub;
    private final State state;
    /**
     * Held while ranks, punishments, deletions and limits are read from the store or written there and then applied, so that
     * nothing old overwrites what is new. Always taken before the hub's lock, never while holding that.
     */
    final Object admin = new Object();
    /** Accounts locked out by the administrator. */
    private Set<String> banned = Set.of();
    /** uuid -> Lumora rank, only those above a normal user. */
    private Map<String, Rank> ranks = Map.of();
    private boolean ranksKnown;
    /** uuid -> role in the store, and what the roles may do. */
    private Map<String, String> roles = Map.of();
    private Map<String, Set<String>> permissions = Map.of();
    /** uuid -> punishments in force (those that ended are removed after a second). */
    private final Map<String, List<Persistence.Sanction>> sanctions = new HashMap<>();
    /** uuid -> {@link #mutedUntil} as the player was told last; a mute may end at any moment, also between two looks at it. */
    private final Map<String, Long> toldMutes = new HashMap<>();
    private boolean refreshFailed;
    /** New names of players who came invisible: others know the old one until they see the player again. */
    private final Map<String, String> hiddenNames = new HashMap<>();

    AccountService(Hub hub) {
        this.hub = hub;
        this.state = hub.state;
        hub.on("settings.set", LimitService.Limit.RATE_SETTINGS, this::set);
    }

    /** Regularly, off the hub's lock. A failure keeps what is known. Must not throw: the timer would never call it again. */
    void refresh() {
        try {
            load();
            refreshFailed = false;
        } catch (IOException | RuntimeException e) {
            if (!refreshFailed) {
                Log.warn("Reading ranks and bans failed: " + e);
            }
            refreshFailed = true;
        }
    }

    /** Reads what the store keeps about accounts and applies it. */
    void load() throws IOException {
        synchronized (admin) {
            while (true) {
                long finished = hub.deletions.finished();
                Persistence.Accounts a = hub.store.accounts();
                synchronized (hub) {
                    // a deletion that ended meanwhile may still be in what was read, and must not start again
                    if (finished == hub.deletions.finished()) {
                        apply(a);
                        return;
                    }
                }
            }
        }
    }

    private void apply(Persistence.Accounts a) {
        hub.limits.apply(a.settings());
        hub.deletions.apply(a.deletions());
        // before the ban counts: what friends saw until now would already be "offline", and nobody told them
        long now = System.currentTimeMillis();
        Set<String> out = new HashSet<>(a.banned());
        a.sanctions().stream().filter(s -> s.kind().equals("ban") && s.inForce(now)).forEach(s -> out.add(s.uuid()));
        out.forEach(u -> hub.end(u, "account.banned"));
        sanctions.clear();
        for (Persistence.Sanction s : a.sanctions()) {
            sanctions.computeIfAbsent(s.uuid(), k -> new ArrayList<>()).add(s);
        }
        tellMutes();
        banned = Set.copyOf(a.banned());

        Map<String, Rank> next = new HashMap<>();
        for (Map.Entry<String, String> e : a.ranks().entrySet()) {
            Rank r = Rank.of(e.getValue());
            if (r.shown()) {
                next.put(e.getKey(), r);
            }
        }
        roles = Map.copyOf(a.ranks());
        permissions = Map.copyOf(a.permissions());
        Map<String, Rank> before = ranks;
        Set<String> changed = new HashSet<>(before.keySet());
        changed.addAll(next.keySet());
        changed.removeIf(u -> before.get(u) == next.get(u));
        Map<String, Map<Hub.Client, CosmeticsService.Look>> near = new HashMap<>();
        changed.forEach(u -> near.put(u, hub.cosmetics.looks(u)));
        ranks = next;
        boolean known = ranksKnown; // when the server starts no rank is new
        ranksKnown = true;
        for (String u : changed) {
            if (state.users.containsKey(u)) {
                hub.sendTo(u, Js.op("self").put("self", self(u).json()).toString());
                hub.friends.of(u).forEach(hub.friends::sendLater);
                hub.groups.of(u).forEach(hub.groups::send);
                hub.circles.of(u).forEach(hub.circles::send);
                hub.cosmetics.tell(u, near.get(u));
                if (known && next.containsKey(u)) {
                    hub.discover.rank(u, next.get(u).id);
                }
            }
        }
    }

    /** Whether the account may do this ({@code lumora.social.*}) right now. */
    boolean allowed(String uuid, String permission) {
        return !banned(uuid) && permissions.getOrDefault(roles.getOrDefault(uuid, "user"), Set.of()).contains(permission);
    }

    // ------------------------------------------------------------------ punishments

    boolean banned(String uuid) {
        return banned.contains(uuid) || sanctions.containsKey(uuid) && !inForce(uuid, "ban").isEmpty();
    }

    /** Locked out by the administrator of the server, for good and without an entry of its own. */
    boolean lockedOut(String uuid) {
        return banned.contains(uuid);
    }

    /** All in force. */
    List<Persistence.Sanction> inForce(String uuid) {
        long now = System.currentTimeMillis();
        return sanctions.getOrDefault(uuid, List.of()).stream().filter(s -> s.inForce(now)).toList();
    }

    private List<Persistence.Sanction> inForce(String uuid, String kind) {
        return inForce(uuid).stream().filter(s -> s.kind().equals(kind)).toList();
    }

    /** The one in force with this id, or null. */
    Persistence.Sanction inForce(long id) {
        long now = System.currentTimeMillis();
        return sanctions.values().stream().flatMap(List::stream).filter(s -> s.id() == id && s.inForce(now)).findFirst().orElse(null);
    }

    /** Until when the account is muted: 0 if it is not, -1 for good. */
    long mutedUntil(String uuid) {
        long until = 0;
        for (Persistence.Sanction s : inForce(uuid, "mute")) {
            if (s.expires() == 0) {
                return -1;
            }
            until = Math.max(until, s.expires());
        }
        return until;
    }

    void checkMuted(String uuid) {
        long until = mutedUntil(uuid);
        if (until < 0) {
            throw new Hub.Refusal("account.muted");
        }
        if (until > 0) {
            throw new Hub.Refusal("account.muted_until", String.valueOf(until));
        }
    }

    /** A stored punishment takes effect. */
    void punish(Persistence.Sanction s) {
        if (s.kind().equals("ban")) {
            hub.end(s.uuid(), "account.banned"); // before it counts, see apply; the lock is held until then
        }
        sanctions.computeIfAbsent(s.uuid(), k -> new ArrayList<>()).add(s);
        switch (s.kind()) {
            case "ban" -> {
            }
            case "mute" -> tellMutes();
            default -> hub.notice(s.uuid(), "account.warned", s.reason());
        }
    }

    /** A punishment was ended early. */
    void lifted(Persistence.Sanction s) {
        sanctions.getOrDefault(s.uuid(), new ArrayList<>()).remove(s);
        tellMutes();
    }

    /** Every second: forgets those that are over and tells the players who may write again. */
    void endSanctions() {
        long now = System.currentTimeMillis();
        sanctions.values().removeIf(l -> {
            l.removeIf(s -> !s.inForce(now));
            return l.isEmpty();
        });
        tellMutes();
    }

    /** Tells every player whose mute began, ended or has another end. */
    private void tellMutes() {
        Set<String> all = new HashSet<>(toldMutes.keySet());
        all.addAll(sanctions.keySet());
        for (String uuid : all) {
            long until = mutedUntil(uuid);
            Long told = until == 0 ? toldMutes.remove(uuid) : toldMutes.put(uuid, until);
            if (until == (told == null ? 0 : told)) {
                continue;
            }
            if (until != 0) {
                hub.sessions(uuid).forEach(c -> c.statuses.clear()); // shared lines are texts to others as well
                hub.presence.dropText(uuid);
            }
            send(uuid);
        }
    }

    /**
     * What is only kept while a punishment is in force goes with it, and reports go half a year after they were closed. Off the
     * hub's lock, must not throw.
     */
    void forgetOld() {
        try {
            hub.store.forgetSanctions();
            hub.store.forgetReports(System.currentTimeMillis() - REPORTS_KEPT);
            hub.store.forgetAudits(System.currentTimeMillis() - LOGINS_KEPT, System.currentTimeMillis() - AUDITS_KEPT);
        } catch (IOException | RuntimeException e) {
            Log.warn("Removing old punishments and reports failed: " + e);
        }
    }

    // ------------------------------------------------------------------ state of the account

    /** The state of the own account: whether a deletion is asked for, and until when it is muted. */
    String json(String uuid) {
        return Js.op("account").put("deletion", hub.deletions.json(uuid)).put("mutedUntil", mutedUntil(uuid)).toString();
    }

    void send(String uuid) {
        hub.sendTo(uuid, json(uuid));
    }

    Rank rank(String uuid) {
        return ranks.getOrDefault(uuid, Rank.USER);
    }

    // ------------------------------------------------------------------ names

    /** A verified login; whether others see a new name since the last one. */
    boolean seen(Profile p) {
        long now = System.currentTimeMillis();
        State.User u = state.users.get(p.uuid);
        boolean renamed = false;
        if (u == null) {
            u = new State.User(p.uuid, p.name);
            u.firstSeen = now;
            state.users.put(p.uuid, u);
            hub.writeStateNext();
        } else if (hub.privacy.invisible(p.uuid)) {
            hiddenNames.put(p.uuid, p.name);
        } else if (!u.name.equals(p.name)) {
            u.name = p.name;
            renamed = true;
        }
        u.lastSeen = now;
        state.touch(State.Part.USER, p.uuid);
        return renamed;
    }

    /** A connection of the player ended. */
    void left(String uuid) {
        State.User u = state.users.get(uuid);
        if (u != null) {
            u.lastSeen = System.currentTimeMillis();
            state.touch(State.Part.USER, uuid);
        }
    }

    /** Tells everybody who sees the name. */
    void renamed(String uuid) {
        hub.friends.of(uuid).forEach(hub.friends::sendLater);
        hub.groups.of(uuid).forEach(hub.groups::send);
        hub.circles.of(uuid).forEach(hub.circles::send);
        hub.friends.requestPeers(uuid).forEach(hub.friends::sendRequests);
    }

    Profile profile(String uuid) {
        State.User u = state.users.get(uuid);
        return new Profile(uuid, u == null ? "?" : u.name);
    }

    /** The profile with the Lumora rank, for the player, friends and members of a shared group. */
    Profile ranked(String uuid) {
        Profile p = profile(uuid);
        return new Profile(p.uuid, p.name, rank(uuid));
    }

    /** The player as the player sees itself. */
    Profile self(String uuid) {
        return new Profile(uuid, hiddenNames.getOrDefault(uuid, profile(uuid).name), rank(uuid));
    }

    /** The rank as sent, null for a normal user. */
    String rankId(String uuid) {
        Rank r = ranks.get(uuid);
        return r == null ? null : r.id;
    }

    // ------------------------------------------------------------------ settings

    private Js.Obj set(Hub.Request r) {
        String me = r.me();
        JsonObject o = r.body();
        String policy = Js.str(o, "requestPolicy", null);
        String mode = Js.str(o, "presenceMode", null);
        if (o.has("requestPolicy") && (policy == null || !State.REQUEST_POLICIES.contains(policy))
                || o.has("presenceMode") && (mode == null || !State.PRESENCE_MODES.contains(mode))) {
            throw new Hub.Refusal("settings.invalid"); // never guess a setting that protects somebody
        }
        boolean hidden = hub.privacy.invisible(me);
        String policyBefore = state.settingsOf(me).requestPolicy;
        State.Settings s = state.editSettings(me);
        hub.presence.change(me, () -> {
            if (policy != null) {
                s.requestPolicy = policy;
            }
            if (mode != null) {
                s.presenceMode = mode;
            }
            if (o.has("showBadge")) {
                s.showBadge = Js.bool(o, "showBadge", true);
            }
            s.updated = System.currentTimeMillis();
            if (hidden && !hub.privacy.invisible(me)) {
                hub.presence.reveal(me);
            }
        });
        if (hidden && !hub.privacy.invisible(me)) {
            State.User u = state.users.get(me);
            String name = hiddenNames.remove(me);
            if (name != null && !name.equals(u.name)) {
                u.name = name;
                state.touch(State.Part.USER, me);
                renamed(me);
            }
        }
        sendSettings(me);
        if (!policyBefore.equals(s.requestPolicy)) {
            hub.privacySettings.send(me);
        }
        return null;
    }

    void forgetAccount(String uuid) {
        hiddenNames.remove(uuid);
    }

    JsonObject settingsJson(String uuid) {
        State.Settings s = state.settingsOf(uuid);
        StatusText t = hub.presence.ownText(uuid);
        return Js.obj().put("requestPolicy", s.requestPolicy).put("presenceMode", s.presenceMode).put("showBadge", s.showBadge)
                .put("statusText", t == null ? JsonNull.INSTANCE : t.json()).json();
    }

    void sendSettings(String uuid) {
        hub.sendTo(uuid, Js.op("settings").put("settings", settingsJson(uuid)).put("blocked", hub.friends.blockedJson(uuid)).toString());
    }
}
