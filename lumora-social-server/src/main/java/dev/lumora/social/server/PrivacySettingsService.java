package dev.lumora.social.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Privacy.Key;
import dev.lumora.social.model.Privacy.Level;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What players decide about their privacy. What it means is up to {@link PrivacyService}; here it is only changed and
 * shown to its owner. Everything unclear is refused: a setting that protects somebody is never guessed.
 */
final class PrivacySettingsService {
    private static final String CAP = "privacy";

    private final Hub hub;
    private final State state;

    PrivacySettingsService(Hub hub) {
        this.hub = hub;
        this.state = hub.state;
        hub.on("privacy.set", LimitService.Limit.RATE_PRIVACY, this::set);
        hub.on("privacy.exception", LimitService.Limit.RATE_PRIVACY, this::exception);
        hub.on("privacy.reset", LimitService.Limit.RATE_PRIVACY, this::reset);
    }

    private Js.Obj set(Hub.Request r) {
        Key key = keyArg(r.body());
        Level level = key.level(Js.str(r.body(), "level", ""));
        if (level == null) {
            throw new Hub.Refusal("privacy.invalid");
        }
        change(r.me(), key.id + "=" + level.id, () -> state.level(r.me(), key, level));
        return null;
    }

    private Js.Obj exception(Hub.Request r) {
        String me = r.me();
        String player = Hub.uuidArg(r.body());
        Key key = keyArg(r.body());
        JsonElement allow = r.body().get("allow");
        boolean off = allow != null && allow.isJsonNull();
        if (player.equals(me) || !off && (allow == null || !allow.isJsonPrimitive() || !allow.getAsJsonPrimitive().isBoolean())) {
            throw new Hub.Refusal("privacy.invalid");
        }
        if (!off && !known(me, player)) {
            throw new Hub.Refusal("player.unknown");
        }
        Boolean rule = off ? null : (Boolean) allow.getAsBoolean();
        if (rule != null && state.exception(me, player, key) == null && count(me) >= hub.limits.get(LimitService.Limit.EXCEPTIONS)) {
            throw new Hub.Refusal("privacy.too_many_exceptions", hub.limits.text(LimitService.Limit.EXCEPTIONS));
        }
        change(me, null, () -> state.exception(me, player, key, rule));
        return null;
    }

    /** Whether the player may be told that this account exists: a rule for it would. */
    private boolean known(String me, String player) {
        return hub.privacy.seesProfile(me, player) || state.users.containsKey(player)
                && (hub.friends.knows(me, player) || !hub.groups.shared(me, player).isEmpty()
                || state.exceptions.getOrDefault(me, Map.of()).containsKey(player));
    }

    private int count(String uuid) {
        return state.exceptions.getOrDefault(uuid, Map.of()).values().stream().mapToInt(Map::size).sum();
    }

    /** Everything back to the standard, also the rules for single players. */
    private Js.Obj reset(Hub.Request r) {
        String me = r.me();
        change(me, "reset", () -> {
            for (Key k : Key.values()) {
                state.level(me, k, k.standard);
            }
            for (String player : List.copyOf(state.exceptions.getOrDefault(me, Map.of()).keySet())) {
                state.dropExceptions(me, player);
            }
        });
        return null;
    }

    private static Key keyArg(JsonObject o) {
        Key key = Key.of(Js.str(o, "key", ""));
        if (key == null) {
            throw new Hub.Refusal("privacy.invalid");
        }
        return key;
    }

    /** @param logged for the protocol; null for a rule, which would say something about another player */
    private void change(String me, String logged, Runnable what) {
        Level requests = state.level(me, Key.REQUESTS);
        hub.presence.change(me, what);
        hub.audit(me, "privacy", null, logged == null ? "exception" : logged);
        if (requests != state.level(me, Key.REQUESTS)) {
            hub.accounts.sendSettings(me); // older clients know this one as a setting
        }
        send(me);
    }

    /** The account is gone, and with it what others set for it. */
    void forgetAccount(String uuid) {
        for (String owner : List.copyOf(state.exceptions.keySet())) {
            if (state.dropExceptions(owner, uuid)) {
                send(owner);
            }
        }
    }

    JsonObject json(String uuid) {
        Map<Key, Level> levels = new EnumMap<>(Key.class);
        for (Key k : Key.values()) {
            levels.put(k, state.level(uuid, k));
        }
        List<Privacy.Rule> rules = new ArrayList<>();
        state.exceptions.getOrDefault(uuid, Map.of()).forEach((player, own) -> own.forEach((key, allow) ->
                rules.add(new Privacy.Rule(hub.accounts.profile(player), key, allow))));
        rules.sort(Comparator.comparing((Privacy.Rule r) -> r.profile().name.toLowerCase(Locale.ROOT)).thenComparing(r -> r.profile().uuid)
                .thenComparing(Privacy.Rule::key));
        return new Privacy(levels, rules).json();
    }

    void send(String uuid) {
        if (hub.online(uuid)) {
            hub.sendTo(uuid, CAP, json(uuid).toString());
        }
    }

    void welcome(Hub.Client c) {
        if (c.caps.contains(CAP)) {
            c.conn.send(json(c.profile.uuid).toString());
        }
    }
}
