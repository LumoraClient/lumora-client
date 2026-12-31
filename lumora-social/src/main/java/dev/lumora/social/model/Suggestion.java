package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import java.util.List;

/**
 * A player who wants to be discovered, with what the two of you have in common as far as it is to be seen.
 *
 * @param mutual how many friends you share, 0 also if that is not to be seen
 */
public record Suggestion(Profile player, int color, String banner, int mutual, List<String> interests, List<String> servers) {
    public Suggestion {
        interests = List.copyOf(interests);
        servers = List.copyOf(servers);
    }

    public static Suggestion read(JsonObject o) {
        Profile p = Profile.read(Js.obj(o, "player"));
        List<String> servers = Js.strings(o, "servers");
        servers.removeIf(s -> Rules.server(s) == null);
        return p == null ? null : new Suggestion(p, Rules.markColor(Js.num(o, "color", 0)), Rules.banner(Js.str(o, "banner", "")),
                (int) Math.max(0, Math.min(Rules.FRIENDS_MAX, Js.num(o, "mutual", 0))), Rules.interests(Js.strings(o, "interests")), servers);
    }

    public JsonObject json() {
        return Js.obj().put("player", player.json()).put("color", color).put("banner", banner).put("mutual", mutual)
                .put("interests", Js.array(interests, Js::prim)).put("servers", Js.array(servers, Js::prim)).json();
    }
}
