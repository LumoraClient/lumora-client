package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Notice;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * The history of what happened to a player, also while they were not there: requests, invitations and friendships. Everything
 * in it reached the player on another way too, so it can never tell more than they may know. When friends come and go is not
 * kept anywhere: that would be a diary about them. Messages are not in it either, the server cannot read them.
 *
 * <p>What is taken back leaves no trace: a request that is withdrawn or ends, and everything of a player who gets blocked.
 */
final class NotificationService {
    static final String CAP = "notify";
    static final long KEPT_MS = 90L * 24 * 3600 * 1000;

    private final Hub hub;
    private final State state;

    NotificationService(Hub hub) {
        this.hub = hub;
        this.state = hub.state;
        hub.onFor("notify.read", CAP, LimitService.Limit.RATE_NOTICES, r -> {
            Predicate<State.Note> which = which(r.body());
            change(r.me(), n -> which.test(n) ? n.asRead() : n);
            return null;
        });
        hub.onFor("notify.delete", CAP, LimitService.Limit.RATE_NOTICES, r -> {
            Predicate<State.Note> which = which(r.body());
            change(r.me(), n -> which.test(n) ? null : n);
            return null;
        });
    }

    /** {@code all: true}, or {@code ids}; anything else is a mistake and changes nothing. */
    private static Predicate<State.Note> which(JsonObject o) {
        if (Js.bool(o, "all", false)) {
            return n -> true;
        }
        JsonElement a = o.get("ids");
        Set<Long> ids = new HashSet<>();
        for (JsonElement e : a != null && a.isJsonArray() && a.getAsJsonArray().size() <= Rules.NOTICES_MAX ? a.getAsJsonArray() : new JsonArray()) {
            if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) {
                try {
                    ids.add(e.getAsLong());
                } catch (NumberFormatException ex) {
                    // no time of an entry
                }
            }
        }
        if (ids.isEmpty()) {
            throw new Hub.Refusal("notify.invalid");
        }
        return n -> ids.contains(n.id());
    }

    /** Something happened to {@code uuid} because of {@code player}. The same again takes the place of the one before. */
    void add(String uuid, Notice.Kind kind, String player) {
        if (!state.users.containsKey(uuid) || !state.users.containsKey(player)) {
            return;
        }
        List<State.Note> l = new ArrayList<>(state.notesOf(uuid));
        long id = Math.max(System.currentTimeMillis(), l.isEmpty() ? 0 : l.get(l.size() - 1).id() + 1);
        l.removeIf(n -> n.kind() == kind && n.player().equals(player));
        l.add(new State.Note(id, kind, player, false));
        state.notes(uuid, l.size() > Rules.NOTICES_MAX ? l.subList(l.size() - Rules.NOTICES_MAX, l.size()) : l);
        send(uuid);
    }

    /** The player answered: it is not new any more. */
    void answered(String uuid, Notice.Kind kind, String player) {
        change(uuid, n -> n.kind() == kind && n.player().equals(player) ? n.asRead() : n);
    }

    /** It is as if it had never been. */
    void takeBack(String uuid, Notice.Kind kind, String player) {
        change(uuid, n -> n.kind() == kind && n.player().equals(player) ? null : n);
    }

    /** Nothing of this player any more. */
    void forget(String uuid, String player) {
        change(uuid, n -> n.player().equals(player) ? null : n);
    }

    /** @param what gives the entry as it is to be, null to delete it */
    private void change(String uuid, UnaryOperator<State.Note> what) {
        List<State.Note> before = state.notesOf(uuid);
        List<State.Note> after = new ArrayList<>(before.size());
        for (State.Note n : before) {
            State.Note x = what.apply(n);
            if (x != null) {
                after.add(x);
            }
        }
        if (!after.equals(before)) {
            state.notes(uuid, after);
            send(uuid);
        }
    }

    /** From time to time. */
    void prune() {
        long before = System.currentTimeMillis() - KEPT_MS;
        for (String uuid : List.copyOf(state.notes.keySet())) {
            change(uuid, n -> n.id() < before ? null : n);
        }
    }

    void forgetAccount(String uuid) {
        for (String other : List.copyOf(state.notes.keySet())) {
            forget(other, uuid);
        }
    }

    /** Newest first. */
    JsonArray list(String uuid) {
        List<State.Note> l = state.notesOf(uuid);
        JsonArray a = new JsonArray();
        for (int i = l.size() - 1; i >= 0; i--) {
            State.Note n = l.get(i);
            a.add(new Notice(n.id(), n.kind(), hub.accounts.profile(n.player()), n.read()).json());
        }
        return a;
    }

    private String json(String uuid) {
        return Js.op("notices").put("list", list(uuid)).toString();
    }

    private void send(String uuid) {
        if (hub.online(uuid)) {
            hub.sendTo(uuid, CAP, json(uuid));
        }
    }

    void welcome(Hub.Client c) {
        if (c.caps.contains(CAP)) {
            c.conn.send(json(c.profile.uuid));
        }
    }
}
