package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

/**
 * An invitation of this player to the encrypted group {@code id}. What it is called came with a message of the one who invites.
 *
 * @param from    null if he is not known any more
 * @param until   epoch milliseconds
 * @param members how many are in the group
 */
public record GroupInvite(String id, Profile from, long until, int members) {
    public static GroupInvite read(JsonObject o) {
        String id = Rules.uuid(Js.str(o, "id", null));
        return id == null ? null : new GroupInvite(id, Profile.read(Js.obj(o, "from")), Js.num(o, "until", 0),
                (int) Js.num(o, "members", 0));
    }
}
