package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.PlayTime;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Privacy.Key;
import dev.lumora.social.model.ProfileInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What players write about themselves, and the time they spend in worlds.
 *
 * <p>The time says a lot about a person, so it is for nobody else until the player says so, and whoever does not want it to
 * be counted switches it off, which also deletes it. A number that grows tells that somebody is there: minutes spent
 * invisible are only in the player's own number, and others see the time only together with the online state and the
 * activity. The minutes of two friends count only while each of them sees that the other one is on the same server.
 */
final class ProfileService {
    static final String CAP = "profile";
    /** Minutes are kept together for so long before they are part of the state: that would be a row a minute for everybody. */
    private static final int KEPT_MINUTES = 10;

    /** Somebody who is in a world: what is not part of the state yet. */
    private static final class Run {
        final Counter own = new Counter();
        final Counter shown = new Counter();
        boolean alive;
    }

    private static final class Counter {
        /** All minutes since the player began. */
        long run;
        boolean begun;
        long minutes;
        long multiplayer;

        void add(boolean server) {
            begun |= run++ == 0;
            minutes++;
            multiplayer += server ? 1 : 0;
        }

        PlayTime take(PlayTime before) {
            PlayTime t = before.plus(minutes, multiplayer, begun, run);
            begun = false;
            minutes = 0;
            multiplayer = 0;
            return t;
        }
    }

    private final Hub hub;
    private final State state;
    private final Map<String, Run> runs = new HashMap<>();
    /** "a|b" with the smaller uuid first: minutes that are not part of the state yet. */
    private final Map<String, Long> together = new HashMap<>();
    /** Since when others can see that the player is there; gone with the last connection. */
    private final Map<String, Long> visibleSince = new HashMap<>();
    private int minutes;

    ProfileService(Hub hub) {
        this.hub = hub;
        this.state = hub.state;
        hub.onFor("profile.set", CAP, LimitService.Limit.RATE_PROFILE, this::set);
        hub.onFor("profile.count", CAP, LimitService.Limit.RATE_PROFILE, this::count);
    }

    // ------------------------------------------------------------------ what the player writes

    /** All of it at once. Whoever is muted may only take away. */
    private Js.Obj set(Hub.Request r) {
        ProfileInfo before = state.profileOf(r.me());
        ProfileInfo now = checked(r.body()).counting(before.count());
        if (adds(before, now)) {
            hub.accounts.checkMuted(r.me());
        }
        change(r.me(), now);
        return null;
    }

    private static boolean adds(ProfileInfo before, ProfileInfo now) {
        return !now.about().isEmpty() && !now.about().equals(before.about()) || !before.links().containsAll(now.links())
                || !before.servers().containsAll(now.servers());
    }

    /** Nothing is cut or left out in silence: the player would think it is there. */
    private static ProfileInfo checked(JsonObject o) {
        // room for a space and one character more, so that a longer one is noticed and not cut
        String about = Rules.clean(Js.str(o, "about", ""), Rules.PROFILE_ABOUT_MAX + 2, true);
        if (about.codePointCount(0, about.length()) > Rules.PROFILE_ABOUT_MAX) {
            throw new Hub.Refusal("profile.about_too_long", String.valueOf(Rules.PROFILE_ABOUT_MAX));
        }
        JsonElement links = o.get("links");
        for (JsonElement e : array(links)) {
            JsonObject l = e.isJsonObject() ? e.getAsJsonObject() : null;
            ProfileInfo.Service s = ProfileInfo.Service.of(Js.str(l, "service", ""));
            if (s == null || s.clean(Js.str(l, "name", "")) == null) {
                throw new Hub.Refusal("profile.link_invalid", Rules.clean(Js.str(l, "name", "?"), 40, false));
            }
        }
        JsonArray servers = array(o.get("servers"));
        for (JsonElement e : servers) {
            String s = e.isJsonPrimitive() ? e.getAsString() : "";
            if (Rules.server(s) == null) {
                throw new Hub.Refusal("profile.server_invalid", Rules.clean(s, 40, false));
            }
        }
        if (servers.size() > Rules.PROFILE_SERVERS_MAX) {
            throw new Hub.Refusal("profile.too_many_servers", String.valueOf(Rules.PROFILE_SERVERS_MAX));
        }
        List<String> interests = Js.strings(o, "interests");
        if (Rules.interests(interests).size() != interests.size()) {
            throw new Hub.Refusal("profile.interests_invalid", String.valueOf(Rules.INTERESTS_MAX));
        }
        return ProfileInfo.read(o);
    }

    private static JsonArray array(JsonElement e) {
        return e != null && e.isJsonArray() ? e.getAsJsonArray() : new JsonArray();
    }

    /** Whether the time is counted. Off deletes what there is, also what was counted with friends. */
    private Js.Obj count(Hub.Request r) {
        JsonElement on = r.body().get("on");
        if (on == null || !on.isJsonPrimitive() || !on.getAsJsonPrimitive().isBoolean()) {
            throw new Hub.Refusal("settings.invalid");
        }
        if (!on.getAsBoolean()) {
            forgetTime(r.me());
        }
        change(r.me(), state.profileOf(r.me()).counting(on.getAsBoolean()));
        return null;
    }

    private void change(String me, ProfileInfo now) {
        if (!now.equals(state.profileOf(me))) {
            state.profile(me, now, hub.privacy.invisible(me)); // somebody who is offline could not change it
            send(me);
        }
    }

    /** The player is visible again: what was held back is there for others now. */
    void reveal(String uuid) {
        if (state.oldProfiles.containsKey(uuid)) {
            state.profile(uuid, state.profileOf(uuid), false);
        }
    }

    private void send(String uuid) {
        if (hub.online(uuid)) {
            hub.sendTo(uuid, CAP, own(uuid));
        }
    }

    private String own(String uuid) {
        return Js.op("profile").put("profile", state.profileOf(uuid).json()).toString();
    }

    void welcome(Hub.Client c) {
        if (c.caps.contains(CAP)) {
            c.conn.send(own(c.profile.uuid));
        }
    }

    /** A moderator takes away what a player wrote; what is only chosen and the time stay. False if there is nothing. */
    boolean clear(String uuid) {
        ProfileInfo p = state.profileOf(uuid);
        ProfileInfo empty = new ProfileInfo("", p.color(), p.banner(), List.of(), List.of(), p.interests(), p.count());
        if (p.equals(empty) && !state.oldProfiles.containsKey(uuid)) {
            return false;
        }
        state.profile(uuid, empty, false); // also what others still see of an invisible player
        send(uuid);
        hub.notice(uuid, "profile.cleared");
        return true;
    }

    // ------------------------------------------------------------------ what others see

    /** Each part as far as the viewer may see it. The caller has made sure that they may see the account at all. */
    JsonObject card(String viewer, String player) {
        PrivacyService may = hub.privacy;
        boolean own = viewer.equals(player);
        ProfileInfo p = own ? state.profileOf(player) : state.shownProfile(player);
        Js.Obj o = Js.obj().put("color", p.color()).put("banner", p.banner());
        if (!p.about().isEmpty() && may.seesPart(viewer, player, Key.ABOUT)) {
            o.put("about", p.about());
        }
        if (!p.interests().isEmpty() && may.seesPart(viewer, player, Key.ABOUT)) {
            o.put("interests", p.json().get("interests"));
        }
        if (!p.links().isEmpty() && may.seesPart(viewer, player, Key.LINKS)) {
            o.put("links", p.json().get("links"));
        }
        if (!p.servers().isEmpty() && may.seesPart(viewer, player, Key.FAVORITE_SERVERS)) {
            o.put("servers", p.json().get("servers"));
        }
        if (may.seesPart(viewer, player, Key.JOINED)) {
            o.put("joined", state.users.get(player).firstSeen);
        }
        if (state.profileOf(player).count()) {
            State.Played t = state.played.getOrDefault(player, State.Played.NONE);
            PlayTime time = own ? t.own() : t.shown();
            // the same as nothing: that it is counted but not shown is nobody's business
            if (time.total() > 0 && may.seesTime(viewer, player, Key.PLAYTIME)) {
                o.put("total", time.total());
            }
            if (time.total() > 0 && may.seesTime(viewer, player, Key.STATS)) {
                o.put("stats", Js.obj().put("multiplayer", time.multiplayer()).put("sessions", time.sessions())
                        .put("longest", time.longest()).json());
            }
        }
        long both = state.together(viewer, player);
        if (both > 0) {
            o.put("together", both);
        }
        hub.discover.card(viewer, player, o);
        long since = playing(viewer, player);
        return (since > 0 ? o.put("playing", since) : o).json();
    }

    /** Since when the player is in the game, as far as the viewer sees that. Not from before the player could be seen at all. */
    private long playing(String viewer, String player) {
        Presence.State now = hub.presence.seen(viewer, player).state;
        if (now.rank() < Presence.State.MENU.rank() || !hub.privacy.may(viewer, player, Key.ACTIVITY)) {
            return 0;
        }
        long since = hub.sessions(player).stream().filter(Hub.Client::game).mapToLong(c -> c.since).min().orElse(0);
        return since == 0 || viewer.equals(player) ? since : Math.max(since, visibleSince.getOrDefault(player, since));
    }

    /** The player can be seen by others from now on, or not any more. */
    void seen(String uuid, boolean visible) {
        if (visible) {
            visibleSince.putIfAbsent(uuid, System.currentTimeMillis());
        } else {
            visibleSince.remove(uuid);
            Run r = runs.get(uuid);
            if (r != null) {
                store(uuid, r); // later it would be seen to grow
            }
        }
    }

    // ------------------------------------------------------------------ the time

    /** Every minute. */
    void minute() {
        runs.values().forEach(r -> r.alive = false);
        Map<String, List<String>> servers = new HashMap<>();
        for (String uuid : hub.players()) {
            Presence p = hub.presence.raw(uuid);
            boolean server = p.state == Presence.State.MULTIPLAYER;
            if (!server && p.state != Presence.State.SINGLEPLAYER || !state.profileOf(uuid).count()) {
                continue;
            }
            Run r = runs.computeIfAbsent(uuid, k -> new Run());
            r.alive = true;
            if (hub.privacy.withdrawn(uuid)) {
                r.shown.run = 0; // to others the player has left
            }
            if (hub.presence.afk(uuid) == 0) {
                r.own.add(server);
                if (!hub.privacy.withdrawn(uuid)) {
                    r.shown.add(server);
                }
                if (server && !p.detail.isEmpty()) {
                    servers.computeIfAbsent(p.detail.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(uuid);
                }
            }
        }
        servers.forEach((address, l) -> {
            if (l.size() > 1) {
                together(address, l);
            }
        });
        for (String uuid : List.copyOf(runs.keySet())) {
            if (!runs.get(uuid).alive) {
                end(uuid);
            }
        }
        if (++minutes % KEPT_MINUTES == 0) {
            store();
        }
    }

    private void together(String server, List<String> players) {
        Set<String> here = Set.copyOf(players);
        for (String a : players) {
            for (String b : hub.friends.of(a)) {
                if (a.compareTo(b) < 0 && here.contains(b) && sees(a, b) && sees(b, a)) {
                    together.merge(a + "|" + b, 1L, Long::sum);
                    hub.discover.together(a, b, server);
                }
            }
        }
    }

    private boolean sees(String viewer, String player) {
        Presence p = hub.presence.seen(viewer, player);
        return p.state == Presence.State.MULTIPLAYER && !p.detail.isEmpty();
    }

    /** The player is not in a world any more. */
    void end(String uuid) {
        Run r = runs.remove(uuid);
        if (r != null) {
            store(uuid, r);
        }
    }

    /** Everything counted so far becomes part of the state; also before the server stops. */
    void store() {
        runs.forEach(this::store);
        together.forEach((pair, m) -> {
            String a = pair.substring(0, 32);
            String b = pair.substring(33);
            if (hub.privacy.friends(a, b)) {
                state.together(a, b, state.together(a, b) + m);
            }
        });
        together.clear();
        hub.discover.store();
    }

    private void store(String uuid, Run r) {
        if (r.own.minutes > 0 && state.users.containsKey(uuid)) {
            State.Played t = state.played.getOrDefault(uuid, State.Played.NONE);
            PlayTime shown = r.shown.minutes > 0 ? r.shown.take(t.shown()) : t.shown();
            state.played(uuid, new State.Played(r.own.take(t.own()), shown));
            hub.discover.played(uuid, t.shown().total(), shown.total());
        }
    }

    private void forgetTime(String uuid) {
        runs.remove(uuid);
        together.keySet().removeIf(pair -> pair.contains(uuid));
        state.played(uuid, State.Played.NONE);
        for (String f : List.copyOf(hub.friends.of(uuid))) {
            state.together(uuid, f, 0);
        }
        hub.discover.forgetServers(uuid);
    }

    void forgetAccount(String uuid) {
        runs.remove(uuid);
        together.keySet().removeIf(pair -> pair.contains(uuid));
        visibleSince.remove(uuid);
    }

    /** All that is kept, for the export. */
    JsonObject export(String uuid) {
        store();
        State.Played t = state.played.getOrDefault(uuid, State.Played.NONE);
        JsonArray with = new JsonArray();
        for (String f : hub.friends.of(uuid)) {
            long m = state.together(uuid, f);
            if (m > 0) {
                with.add(Js.obj().put("uuid", f).put("name", hub.accounts.profile(f).name).put("minutes", m).json());
            }
        }
        JsonObject o = state.profileOf(uuid).json();
        o.add("playtime", t.own().json());
        o.add("playtimeForOthers", t.shown().json());
        o.add("playedWith", with);
        return o;
    }
}
