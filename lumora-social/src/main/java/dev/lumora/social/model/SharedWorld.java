package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.util.List;

/**
 * The world this player shares, as the server sees it.
 *
 * @param id      to go on with it after the connection was lost for a moment
 * @param friends whether every friend may join, otherwise only the invited ones
 * @param max     how many guests have room
 */
public record SharedWorld(String id, boolean friends, int max, List<Profile> guests, List<Profile> invited) {
    public static SharedWorld read(JsonObject o) {
        return o == null ? null : new SharedWorld(Js.str(o, "id", ""), Js.bool(o, "friends", false), (int) Js.num(o, "max", 1),
                List.copyOf(Js.list(o, "guests", Profile::read)), List.copyOf(Js.list(o, "invited", Profile::read)));
    }

    public JsonObject json() {
        return Js.obj().put("id", id).put("friends", friends).put("max", max).put("guests", Js.array(guests, Profile::json))
                .put("invited", Js.array(invited, Profile::json)).json();
    }
}
