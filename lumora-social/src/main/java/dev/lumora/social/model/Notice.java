package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.util.List;
import java.util.Locale;

/**
 * One entry of the history the server keeps for a player: what happened while they were perhaps not there. Never a text of a
 * message, and nothing about when friends come and go.
 *
 * @param id when it happened in epoch milliseconds; no two entries of an account have the same
 */
public record Notice(long id, Kind kind, Profile player, boolean read) {
    public enum Kind {
        FRIEND_REQUEST, FRIEND_ACCEPTED, FRIEND_REMOVED, PARTY_INVITE, GROUP_INVITE, FOLLOWER;

        public final String id = name().toLowerCase(Locale.ROOT);

        /** Null for an unknown id. */
        public static Kind of(String id) {
            for (Kind k : values()) {
                if (k.id.equals(id)) {
                    return k;
                }
            }
            return null;
        }
    }

    /** Null for a kind this version does not know. */
    static Notice read(JsonObject o) {
        Kind k = Kind.of(Js.str(o, "kind", ""));
        Profile p = Profile.read(Js.obj(o, "player"));
        return k == null || p == null ? null : new Notice(Js.num(o, "id", 0), k, p, Js.bool(o, "read", false));
    }

    public JsonObject json() {
        return Js.obj().put("id", id).put("kind", kind.id).put("player", player.json()).put("read", read).json();
    }

    /** Reads the push {@code notices}, newest first. */
    public static List<Notice> list(JsonObject o) {
        return List.copyOf(Js.list(o, "list", Notice::read));
    }
}
