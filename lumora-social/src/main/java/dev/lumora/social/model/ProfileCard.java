package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.util.List;

/**
 * The profile of a player as somebody may see it. A part that is not to be seen looks like one the player left empty.
 *
 * @param info     what the player wrote and chose
 * @param joined   when the player first came to Lumora, 0 if that is not to be seen
 * @param total    minutes in worlds, -1 if they are not to be seen
 * @param stats    the rest of {@link PlayTime} (its total is 0 if that is not to be seen), null if it is not to be seen
 * @param together minutes the two of you were on the same server, 0 for none
 * @param playing  since when the player is in the game, 0 if not or if that is not to be seen
 * @param friendship the level, null unless you want to see it
 * @param shared   servers the two of you were on, most time first; empty unless both of you want that to be kept
 */
public record ProfileCard(ProfileInfo info, long joined, long total, PlayTime stats, long together, long playing, Friendship friendship,
                          List<SharedServer> shared) {
    public static ProfileCard read(JsonObject o) {
        if (o == null) {
            return null;
        }
        long total = Js.num(o, "total", -1);
        JsonObject s = Js.obj(o, "stats");
        PlayTime stats = null;
        if (s != null) {
            long most = Math.max(Js.num(s, "multiplayer", 0), Js.num(s, "longest", 0)); // the total may be missing
            stats = new PlayTime(Math.max(total, most), Js.num(s, "multiplayer", 0),
                    (int) Math.min(Integer.MAX_VALUE, Js.num(s, "sessions", 0)), Js.num(s, "longest", 0));
        }
        return new ProfileCard(ProfileInfo.read(o), Js.num(o, "joined", 0), total, stats, Js.num(o, "together", 0), Js.num(o, "playing", 0),
                Friendship.read(Js.obj(o, "friendship")), List.copyOf(Js.list(o, "shared", SharedServer::read)));
    }
}
