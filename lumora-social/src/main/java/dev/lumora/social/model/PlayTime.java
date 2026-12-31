package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

/**
 * The time a player spent in worlds with Lumora, in minutes.
 *
 * @param multiplayer the part of it on servers
 * @param sessions    how often the player began to play
 * @param longest     the longest time without a break
 */
public record PlayTime(long total, long multiplayer, int sessions, long longest) {
    public static final PlayTime NONE = new PlayTime(0, 0, 0, 0);

    public PlayTime {
        total = Math.max(0, total);
        multiplayer = Math.max(0, Math.min(total, multiplayer));
        sessions = Math.max(0, sessions);
        longest = Math.max(0, Math.min(total, longest));
    }

    /** @param run how long the player has been playing now, these minutes included */
    public PlayTime plus(long minutes, long onServers, boolean begun, long run) {
        return new PlayTime(total + minutes, multiplayer + onServers, sessions + (begun ? 1 : 0), Math.max(longest, run));
    }

    public static PlayTime read(JsonObject o) {
        return new PlayTime(Js.num(o, "total", 0), Js.num(o, "multiplayer", 0), (int) Math.min(Integer.MAX_VALUE, Js.num(o, "sessions", 0)),
                Js.num(o, "longest", 0));
    }

    public JsonObject json() {
        return Js.obj().put("total", total).put("multiplayer", multiplayer).put("sessions", sessions).put("longest", longest).json();
    }
}
