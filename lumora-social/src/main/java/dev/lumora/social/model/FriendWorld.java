package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

/**
 * The world of a friend this player can join through the Lumora server.
 *
 * @param version the Minecraft version, which has to be the same
 * @param players everybody in it, the host included
 * @param max     guests it has room for
 * @param name    empty unless the host shows it
 * @param invited whether the host invited this player
 */
public record FriendWorld(String version, int players, int max, String name, boolean invited) {
    public static FriendWorld read(JsonObject o) {
        return o == null ? null : new FriendWorld(Rules.clean(Js.str(o, "version", ""), Rules.WORLD_VERSION_MAX, false),
                (int) Js.num(o, "players", 1), (int) Js.num(o, "max", 1),
                Rules.clean(Js.str(o, "name", ""), Rules.WORLD_NAME_MAX, false), Js.bool(o, "invited", false));
    }

    public JsonObject json() {
        return Js.obj().put("version", version).put("players", players).put("max", max).put("name", name).put("invited", invited).json();
    }

    public boolean full() {
        return players > max;
    }
}
