package dev.lumora.social.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Privacy.Key;
import dev.lumora.social.model.StatusText;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What players do right now and what they write about themselves, each viewer seeing only what is allowed to them, and the
 * status lines their addons share. Whatever changes one of these goes through {@link #change}: a player who becomes
 * invisible and one who goes offline then look the same down to the order of the messages.
 */
final class PresenceService {
    private final Hub hub;
    /** Player to friend to what the friend was told last: changes of invisible players nobody was told of. */
    private final Map<String, Map<String, View>> unsaid = new HashMap<>();

    PresenceService(Hub hub) {
        this.hub = hub;
        hub.on("presence", LimitService.Limit.RATE_PRESENCE, this::set);
        hub.on("presence.afk", LimitService.Limit.RATE_PRESENCE, this::setAfk);
        hub.on("status.text.set", LimitService.Limit.RATE_STATUS_TEXT, this::setText);
        hub.on("status.set", LimitService.Limit.RATE_STATUS, this::setStatus);
        hub.on("status.get", LimitService.Limit.RATE_STATUS_QUERIES, this::statuses);
    }

    private Js.Obj set(Hub.Request r) {
        Presence p = Presence.read(Js.obj(r.body(), "presence"));
        // the status somebody chose, afk and what is hidden are up to the server
        Presence now = p.state == Presence.State.OFFLINE ? r.client().idle() : new Presence(p.state, p.detail, p.version);
        if (!now.equals(r.client().presence)) {
            change(r.me(), () -> r.client().presence = now);
            if (now.state == Presence.State.MULTIPLAYER) {
                hub.discover.joined(r.me(), now.detail);
            }
        }
        return Hub.ANSWERED;
    }

    /** Whether somebody touches the game. The launcher cannot tell, so what it says does not count. */
    private Js.Obj setAfk(Hub.Request r) {
        Hub.Client c = r.client();
        boolean afk = Js.bool(r.body(), "afk", false);
        if (c.game() && afk != (c.afk != 0)) {
            change(r.me(), () -> c.afk = afk ? System.currentTimeMillis() : 0);
        }
        return null;
    }

    /** Highest presence of all sessions of a player. */
    Presence raw(String uuid) {
        Presence best = Presence.OFFLINE;
        for (Hub.Client c : hub.sessions(uuid)) {
            if (c.presence.state.rank() > best.state.rank()) {
                best = c.presence;
            }
        }
        return best;
    }

    /** Since when nobody has touched any of the player's games, 0 if somebody does or none is running. */
    long afk(String uuid) {
        long since = 0;
        for (Hub.Client c : hub.sessions(uuid)) {
            if (c.game()) {
                if (c.afk == 0) {
                    return 0;
                }
                since = Math.max(since, c.afk);
            }
        }
        return since;
    }

    /**
     * What {@code viewer} sees of a player: the activity with the chosen status (busy, away) as far as it is allowed, or
     * OFFLINE. All of it is applied here on the server, so the real state never reaches anybody who may not know it.
     */
    Presence seen(String viewer, String player) {
        Presence p = raw(player);
        if (!p.online() || !hub.privacy.may(viewer, player, Key.ONLINE)) {
            return Presence.OFFLINE;
        }
        p = p.withMode(hub.state.settingsOf(player).presenceMode);
        if (!hub.privacy.may(viewer, player, Key.SERVER)) {
            p = p.withoutServer();
        }
        return hub.privacy.may(viewer, player, Key.ACTIVITY) ? p.withAfk(afk(player)) : p.withoutActivity();
    }

    /** The own text if there is one that has not ended, else null. */
    StatusText ownText(String uuid) {
        State.Status s = hub.state.statuses.get(uuid);
        return s == null ? null : visible(s.own(), System.currentTimeMillis());
    }

    private static StatusText visible(StatusText t, long now) {
        return t != null && t.visible(now) ? t : null;
    }

    /** What {@code viewer} sees of a player at a moment. Also of one who is offline. */
    record View(Presence presence, StatusText text, long lastSeen) {
        /** Whether clients that know only the presence have nothing new to show. */
        boolean sameBefore(View v) {
            Presence p = v.presence;
            return p.state == presence.state && p.detail.equals(presence.detail) && p.version.equals(presence.version)
                    && p.mode.equals(presence.mode);
        }
    }

    View view(String viewer, String player) {
        return view(viewer, player, System.currentTimeMillis());
    }

    private View view(String viewer, String player, long now) {
        State.Status s = hub.state.statuses.get(player);
        State.User u = hub.state.users.get(player);
        return new View(seen(viewer, player),
                s != null && hub.privacy.may(viewer, player, Key.STATUS_TEXT) ? visible(s.shown(), now) : null,
                u != null && hub.privacy.seesLastSeen(viewer, player) ? u.lastVisible : 0);
    }

    // ------------------------------------------------------------------ changes

    /**
     * Runs something that can change what others see of a player: a login, the end of a connection, another status, another
     * setting. Then tells each of the friends and of the players near who sees something else now, and nobody else. What an
     * invisible player changes is told once the player is visible: whoever is offline changes nothing.
     */
    void change(String uuid, Runnable what) {
        change(uuid, what, false);
    }

    /** @param textOnly whether only the text goes, which also happens to a player who is offline */
    private void change(String uuid, Runnable what, boolean textOnly) {
        long now = System.currentTimeMillis();
        boolean invisible = hub.privacy.invisible(uuid);
        boolean seen = hub.online(uuid) && !hub.privacy.withdrawn(uuid);
        Map<String, View> friends = new HashMap<>();
        for (String f : hub.friends.of(uuid)) {
            if (hub.online(f)) {
                friends.put(f, view(f, uuid, now));
            }
        }
        Map<Hub.Client, CosmeticsService.Look> near = hub.cosmetics.looks(uuid);

        what.run();

        boolean seenNow = hub.online(uuid) && !hub.privacy.withdrawn(uuid);
        if (seen && !seenNow) {
            hub.state.users.get(uuid).lastVisible = now;
            hub.state.touch(State.Part.USER, uuid);
        }
        if (seen != seenNow) {
            hub.profiles.seen(uuid, seenNow);
        }
        if (!hub.online(uuid) || !invisible && hub.privacy.invisible(uuid)) {
            hub.parties.gone(uuid);
        } else {
            hub.parties.recheck(uuid);
        }
        if (textOnly) {
            tellOfText(uuid, friends, now);
        } else if (!invisible || !hub.privacy.invisible(uuid)) {
            tellFriends(uuid, friends, now);
        } else {
            friends.forEach((f, old) -> {
                if (hub.privacy.friends(f, uuid) && !view(f, uuid, now).equals(old)) {
                    unsaid.computeIfAbsent(uuid, k -> new HashMap<>()).putIfAbsent(f, old);
                }
            });
        }
        hub.cosmetics.tell(uuid, near);
        hub.worlds.tell(uuid);
        hub.conversations.showReads(uuid);
        hub.devices.tell(uuid);
    }

    private void tellFriends(String uuid, Map<String, View> before, long now) {
        Map<String, View> late = unsaid.getOrDefault(uuid, Map.of());
        unsaid.remove(uuid);
        Map<View, String> messages = new HashMap<>(); // most see the same
        for (String f : hub.friends.of(uuid)) {
            View old = before.get(f);
            View v = old == null ? null : view(f, uuid, now);
            // a friend who connected again meanwhile knows "old", all others what they were told last
            if (v != null && !(v.equals(old) && v.equals(late.getOrDefault(f, old)))) {
                tell(f, messages.computeIfAbsent(v, x -> push(uuid, x)), v.sameBefore(old));
            }
        }
    }

    /**
     * A text goes because of a mute: friends hear of that and of nothing else an invisible player changed meanwhile. For the
     * same reason without the time of the last visit, which is left as it is.
     */
    private void tellOfText(String uuid, Map<String, View> before, long now) {
        Map<String, View> late = unsaid.getOrDefault(uuid, Map.of());
        before.forEach((f, old) -> {
            View told = late.getOrDefault(f, old);
            View v = new View(told.presence, view(f, uuid, now).text, told.lastSeen);
            if (!Objects.equals(v.text, visible(told.text, now))) {
                JsonObject msg = Friend.push(uuid, v.presence, v.text, 0);
                msg.remove("lastSeen");
                tell(f, msg.toString(), true);
                if (late.containsKey(f)) {
                    late.put(f, v);
                }
            }
        });
    }

    private static String push(String uuid, View v) {
        return Friend.push(uuid, v.presence, v.text, v.lastSeen).toString();
    }

    private void tell(String friend, String msg, boolean sameBefore) {
        for (Hub.Client c : List.copyOf(hub.sessions(friend))) {
            if (c.caps.contains("status") || !sameBefore) {
                c.conn.send(msg);
            }
        }
    }

    void forgetAccount(String uuid) {
        unsaid.remove(uuid);
        unsaid.values().forEach(m -> m.remove(uuid));
    }

    /** The player is visible again: what was held back is there for others now. Within a {@link #change}. */
    void reveal(String uuid) {
        State.Status s = hub.state.statuses.get(uuid);
        if (s != null && !Objects.equals(s.own(), s.shown())) {
            hub.state.status(uuid, s.own(), s.own());
        }
        hub.profiles.reveal(uuid);
    }

    // ------------------------------------------------------------------ status texts

    /** What the player writes about himself; without text and emoji it goes, which a mute never stands in the way of. */
    private Js.Obj setText(Hub.Request r) {
        JsonObject o = r.body();
        long now = System.currentTimeMillis();
        // room for a space and one character more, so that a longer one is noticed and not cut
        String text = Rules.clean(Js.str(o, "text", ""), Rules.STATUS_TEXT_MAX + 2, false);
        String emoji = Js.str(o, "emoji", "");
        long until = Js.num(o, "until", 0);
        if (text.codePointCount(0, text.length()) > Rules.STATUS_TEXT_MAX || !Rules.emoji(emoji).equals(emoji) || until < 0
                || until > 0 && until <= now) {
            throw new Hub.Refusal("status.text_invalid", String.valueOf(Rules.STATUS_TEXT_MAX));
        }
        StatusText t = new StatusText(text, emoji, until);
        if (!t.isEmpty()) {
            hub.accounts.checkMuted(r.me());
        }
        State.Status old = hub.state.statuses.get(r.me());
        StatusText own = t.isEmpty() ? null : t;
        // somebody who is offline could not change it, so nobody sees that yet
        change(r.me(), () -> hub.state.status(r.me(), own, hub.privacy.invisible(r.me()) ? old == null ? null : old.shown() : own));
        hub.accounts.sendSettings(r.me());
        return null;
    }

    /** A mute began: what the player wrote goes, also while nobody is connected. */
    void dropText(String uuid) {
        if (hub.state.statuses.containsKey(uuid)) {
            change(uuid, () -> hub.state.status(uuid, null, null), true);
            hub.accounts.sendSettings(uuid);
        }
    }

    /** Forgets texts that ended. Nobody has to be told: the clients know the end. */
    void forgetTexts() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, State.Status> e : List.copyOf(hub.state.statuses.entrySet())) {
            StatusText own = visible(e.getValue().own(), now);
            StatusText shown = visible(e.getValue().shown(), now);
            if (!Objects.equals(own, e.getValue().own()) || !Objects.equals(shown, e.getValue().shown())) {
                hub.state.status(e.getKey(), own, shown);
            }
        }
    }

    // ------------------------------------------------------------------ status lines

    private static String keyArg(JsonObject o) {
        String k = Rules.statusKey(Js.str(o, "key", null));
        if (k == null) {
            throw new Hub.Refusal("status.invalid");
        }
        return k;
    }

    /** A short line an addon shows at the player's name (e.g. the song), only kept while connected. */
    private Js.Obj setStatus(Hub.Request r) {
        String key = keyArg(r.body());
        String text = Rules.clean(Js.str(r.body(), "text", ""), Rules.STATUS_MAX, false);
        String scope = Rules.statusScope(Js.str(r.body(), "scope", ""));
        if (text.isEmpty() || scope.equals("none")) {
            r.client().statuses.remove(key);
        } else {
            hub.accounts.checkMuted(r.me());
            if (!r.client().statuses.containsKey(key)
                    && r.client().statuses.size() >= hub.limits.get(LimitService.Limit.STATUS_KEYS)) {
                throw new Hub.Refusal("status.too_many", hub.limits.text(LimitService.Limit.STATUS_KEYS));
            }
            r.client().statuses.put(key, new String[]{text, scope});
        }
        return null;
    }

    /** The lines of players the asker sees in the game. */
    private Js.Obj statuses(Hub.Request r) {
        String key = keyArg(r.body());
        JsonObject found = new JsonObject();
        JsonElement asked = r.body().get("uuids");
        if (asked != null && asked.isJsonArray()) {
            int n = 0;
            for (JsonElement e : asked.getAsJsonArray()) {
                if (n++ >= Rules.STATUS_LOOKUP_MAX) {
                    break;
                }
                String other = e.isJsonPrimitive() ? Rules.uuid(e.getAsString()) : null;
                String text = other == null ? null : status(r.me(), other, key);
                if (text != null) {
                    found.addProperty(other, text);
                }
            }
        }
        return r.ok().put("statuses", found);
    }

    /** The status line {@code viewer} may see of {@code player} (any of the player's sessions), null if none. */
    private String status(String viewer, String player, String key) {
        for (Hub.Client s : hub.sessions(player)) {
            String[] st = s.statuses.get(key);
            if (st != null && hub.privacy.seesShared(viewer, player, st[1])) {
                return st[0];
            }
        }
        return null;
    }
}
