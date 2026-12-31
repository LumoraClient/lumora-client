package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.util.Locale;

/**
 * Something a player lets friends and followers know. Each kind is off until the player switches it on.
 *
 * @param at     when it happened in epoch milliseconds; no two of a player have the same
 * @param detail rank: its id; cosmetic: its id; server: the address; milestone: the hours
 */
public record Activity(long at, Kind kind, Profile player, String detail) {
    public enum Kind {
        /** A new Lumora rank. */
        RANK,
        /** A cosmetic that is worn for the first time. */
        COSMETIC,
        /** The player joined a server. */
        SERVER,
        /** So many hours in worlds. */
        MILESTONE;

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
    public static Activity read(JsonObject o) {
        Kind k = Kind.of(Js.str(o, "kind", ""));
        Profile p = Profile.read(Js.obj(o, "player"));
        return k == null || p == null ? null : new Activity(Js.num(o, "at", 0), k, p, Js.str(o, "detail", ""));
    }

    public JsonObject json() {
        return Js.obj().put("at", at).put("kind", kind.id).put("player", player.json()).put("detail", detail).json();
    }
}
