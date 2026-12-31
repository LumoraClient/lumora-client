package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** What players see of each other in the game: cosmetics, emotes and the Lumora badge. Nothing of it is stored. */
final class CosmeticsService {
    private final Hub hub;
    /** Game sessions that watch a player (player UUID to sessions), told when the player's loadout or badge changes. */
    private final Map<String, Set<Hub.Client>> watchers = new HashMap<>();

    CosmeticsService(Hub hub) {
        this.hub = hub;
        hub.on("cosmetics.set", LimitService.Limit.RATE_COSMETICS, this::set);
        hub.on("cosmetics.watch", LimitService.Limit.RATE_COSMETICS_QUERIES, this::watch);
        hub.on("lumora.who", LimitService.Limit.RATE_BADGE_QUERIES, this::who);
        hub.on("emote.play", LimitService.Limit.RATE_EMOTES, r -> {
            String id = Rules.cosmeticId(Js.str(r.body(), "id", null));
            if (id == null) {
                throw new Hub.Refusal("emote.invalid");
            }
            return emote(r, id);
        });
        hub.on("emote.stop", LimitService.Limit.RATE_EMOTES, r -> emote(r, ""));
    }

    /** The cosmetics this game session wears; only kept while connected. */
    private Js.Obj set(Hub.Request r) {
        Hub.Client c = r.client();
        JsonArray loadout = Rules.cosmetics(r.body().get("loadout"));
        String scope = Rules.statusScope(Js.str(r.body(), "scope", "all"));
        Map<Hub.Client, Look> before = looks(r.me());
        c.cosmeticsScope = scope;
        c.cosmetics = loadout.size() == 0 || scope.equals("none") ? null : loadout;
        tell(r.me(), before);
        hub.discover.wears(r.me(), c.cosmetics, scope);
        return null;
    }

    /** The players near this session in the game: their loadouts now, changes later as "cosmetics". */
    private Js.Obj watch(Hub.Request r) {
        Hub.Client c = r.client();
        Set<String> next = Hub.uuidList(r.body(), "uuids", Rules.COSMETICS_WATCH_MAX);
        next.remove(r.me());
        for (String old : c.watching) {
            if (!next.contains(old)) {
                unwatch(old, c);
            }
        }
        JsonObject found = new JsonObject();
        JsonArray lumora = new JsonArray();
        for (String u : next) {
            watchers.computeIfAbsent(u, k -> new HashSet<>()).add(c);
            JsonArray l = visible(r.me(), u);
            if (l != null) {
                found.add(u, l);
            }
            if (recognized(r.me(), u)) {
                lumora.add(u);
            }
        }
        c.watching = next;
        return r.ok().put("loadouts", found).put("lumora", lumora).put("ranks", ranksOf(lumora));
    }

    private void unwatch(String player, Hub.Client c) {
        Set<Hub.Client> set = watchers.get(player);
        if (set != null) {
            set.remove(c);
            if (set.isEmpty()) {
                watchers.remove(player);
            }
        }
    }

    /** The session is over. */
    void end(Hub.Client c) {
        for (String w : c.watching) {
            unwatch(w, c);
        }
        c.watching.clear();
        c.cosmetics = null;
    }

    /** The loadout {@code viewer} may see of {@code player} (its game session), null if none. */
    private JsonArray visible(String viewer, String player) {
        for (Hub.Client s : hub.sessions(player)) {
            if (s.cosmetics != null && hub.privacy.seesShared(viewer, player, s.cosmeticsScope)) {
                return s.cosmetics;
            }
        }
        return null;
    }

    /** What a session sees of a player in the game: the loadout (null if none), the badge and the rank next to it. */
    record Look(JsonArray loadout, boolean lumora, String rank) {
    }

    /** What every session watching {@code player} sees now. */
    Map<Hub.Client, Look> looks(String player) {
        Map<Hub.Client, Look> l = new LinkedHashMap<>();
        for (Hub.Client w : watchers.getOrDefault(player, Set.of())) {
            if (w.profile != null) {
                boolean lumora = recognized(w.profile.uuid, player);
                l.put(w, new Look(visible(w.profile.uuid, player), lumora, lumora ? hub.accounts.rankId(player) : null));
            }
        }
        return l;
    }

    /** Tells those for whom something changed since {@code before}. Any other message would tell of the change itself. */
    void tell(String player, Map<Hub.Client, Look> before) {
        looks(player).forEach((w, now) -> {
            Look old = before.get(w);
            if (old == null) {
                return;
            }
            if (!Objects.equals(old.loadout, now.loadout)) {
                w.conn.send(Js.op("cosmetics").put("uuid", player).put("loadout", now.loadout == null ? new JsonArray() : now.loadout)
                        .toString());
            }
            if (old.lumora != now.lumora || !Objects.equals(old.rank, now.rank)) {
                w.conn.send(Js.op("recognized").put("uuid", player).put("lumora", now.lumora).put("rank", now.rank).toString());
            }
        });
    }

    // ------------------------------------------------------------------ badge

    /**
     * Whether {@code viewer} sees the Lumora badge at {@code player}, who has to be in the game with Lumora right now.
     * Only the yes/no and the Lumora rank leave the server.
     */
    private boolean recognized(String viewer, String player) {
        return hub.privacy.seesBadge(viewer, player) && hub.sessions(player).stream().anyMatch(Hub.Client::game);
    }

    /** Which of these players (the tab list) play with Lumora and show the badge; one-shot, no updates. */
    private Js.Obj who(Hub.Request r) {
        JsonArray lumora = new JsonArray();
        for (String u : Hub.uuidList(r.body(), "uuids", Rules.LUMORA_LOOKUP_MAX)) {
            if (recognized(r.me(), u)) {
                lumora.add(u);
            }
        }
        return r.ok().put("lumora", lumora).put("ranks", ranksOf(lumora));
    }

    /** The ranks of the players in a badge answer (only those who have one). */
    private JsonObject ranksOf(JsonArray lumora) {
        Js.Obj o = Js.obj();
        for (JsonElement e : lumora) {
            o.put(e.getAsString(), hub.accounts.rankId(e.getAsString()));
        }
        return o.json();
    }

    // ------------------------------------------------------------------ emotes

    /** An emote ("" ends it) to the players near the sender who may see it, no echo. */
    private Js.Obj emote(Hub.Request r, String id) {
        String me = r.me();
        String msg = Js.op("emote").put("uuid", me).put("id", id).toString();
        for (String t : Hub.uuidList(r.body(), "targets", Rules.EMOTE_TARGETS_MAX)) {
            if (!t.equals(me) && hub.privacy.seesShared(t, me, r.client().cosmeticsScope)) {
                for (Hub.Client c : hub.sessions(t)) {
                    if (c.game()) { // the launcher has no use for it
                        c.conn.send(msg);
                    }
                }
            }
        }
        return null;
    }
}
