package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import java.util.Locale;

/**
 * What a player is doing, as shown to friends. {@code detail} is the server address (multiplayer, only if the player
 * shares it) or empty; {@code version} the Minecraft version of the running game.
 */
public final class Presence {
    public enum State {
        OFFLINE, LAUNCHER, MENU, SINGLEPLAYER, MULTIPLAYER;

        /** Higher wins when one account is connected from launcher and game at once. */
        public int rank() {
            return ordinal();
        }
    }

    public static final Presence OFFLINE = new Presence(State.OFFLINE, "", "");

    public final State state;
    public final String detail;
    public final String version;
    /** The status the player chose: "online", "busy" or "away" ("invisible" never leaves the server: it sends OFFLINE). */
    public final String mode;
    /** Since when nobody has touched the running game (epoch milliseconds), 0 if somebody does. */
    public final long afk;
    /** False if the player does not say what he is doing: then the state is {@link State#MENU}, which means nothing. */
    public final boolean activity;

    public Presence(State state, String detail, String version) {
        this(state, detail, version, "online");
    }

    public Presence(State state, String detail, String version, String mode) {
        this(state, detail, version, mode, 0, true);
    }

    public Presence(State state, String detail, String version, String mode, long afk, boolean activity) {
        this.state = state;
        this.detail = detail == null ? "" : detail;
        this.version = version == null ? "" : version;
        this.afk = state == State.OFFLINE ? 0 : Math.max(0, afk);
        this.activity = activity || state == State.OFFLINE;
        // clients that do not know afk show such a player as away
        this.mode = "busy".equals(mode) || "away".equals(mode) ? mode : this.afk != 0 ? "away" : "online";
    }

    /** The same activity with a chosen status. */
    public Presence withMode(String m) {
        return new Presence(state, detail, version, m, afk, activity);
    }

    /** The same activity of a player who is away from the game since {@code since}; the chosen status has to be set before. */
    public Presence withAfk(long since) {
        return new Presence(state, detail, version, mode, since, activity);
    }

    /** For those who may not see the server. */
    public Presence withoutServer() {
        return detail.isEmpty() ? this : new Presence(state, "", version, mode, afk, activity);
    }

    /**
     * For those who may only see that the player is online: also afk would tell that a game is running. A chosen "away" is kept
     * only without {@link #withAfk}, which looks the same.
     */
    public Presence withoutActivity() {
        return !online() || !activity ? this
                : new Presence(State.MENU, "", "", afk != 0 && "away".equals(mode) ? "online" : mode, 0, false);
    }

    public boolean online() {
        return state != State.OFFLINE;
    }

    public boolean inGame() {
        return state == State.MENU || state == State.SINGLEPLAYER || state == State.MULTIPLAYER;
    }

    public static Presence read(JsonObject o) {
        if (o == null) {
            return OFFLINE;
        }
        State s;
        try {
            s = State.valueOf(Js.str(o, "state", "OFFLINE").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            s = State.OFFLINE;
        }
        return new Presence(s, Rules.clean(Js.str(o, "detail", ""), Rules.PRESENCE_DETAIL_MAX, false),
                Rules.clean(Js.str(o, "version", ""), 16, false), Js.str(o, "mode", "online"),
                Js.num(o, "afk", 0), Js.bool(o, "activity", true));
    }

    public JsonObject json() {
        Js.Obj o = Js.obj().put("state", state.name()).put("detail", detail).put("version", version);
        if (!mode.equals("online")) {
            o.put("mode", mode);
        }
        if (afk != 0) {
            o.put("afk", afk);
        }
        if (!activity) {
            o.put("activity", false);
        }
        return o.json();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Presence p && p.state == state && p.detail.equals(detail) && p.version.equals(version) && p.mode.equals(mode)
                && p.afk == afk && p.activity == activity;
    }

    @Override
    public int hashCode() {
        return state.hashCode() * 31 + detail.hashCode();
    }
}
