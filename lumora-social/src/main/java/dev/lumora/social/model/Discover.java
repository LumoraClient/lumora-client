package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * What a player shares beyond the privacy settings, and who follows whom. Everything is off until the player switches it on.
 *
 * @param feed    activities others are told about
 * @param levels  whether the player sees levels of friendships
 * @param history whether servers visited together with friends are kept; both friends have to want it
 * @param hidden  how many players are not suggested any more
 */
public record Discover(Set<Activity.Kind> feed, boolean levels, boolean history, List<Profile> following, List<Profile> followers, int hidden) {
    public Discover {
        feed = Set.copyOf(feed);
        following = List.copyOf(following);
        followers = List.copyOf(followers);
    }

    public boolean follows(String uuid) {
        return following.stream().anyMatch(p -> p.uuid.equals(uuid));
    }

    /** Unknown kinds are left out. */
    public static Set<Activity.Kind> kinds(Collection<String> ids) {
        Set<Activity.Kind> kinds = EnumSet.noneOf(Activity.Kind.class);
        for (String id : ids) {
            Activity.Kind k = Activity.Kind.of(id);
            if (k != null) {
                kinds.add(k);
            }
        }
        return kinds;
    }

    /** In the order of the kinds. */
    public static List<String> ids(Set<Activity.Kind> kinds) {
        return kinds.stream().sorted().map(k -> k.id).toList();
    }

    /** Reads the push {@code discover}. */
    public static Discover read(JsonObject o) {
        return new Discover(kinds(Js.strings(o, "feed")), Js.bool(o, "levels", false), Js.bool(o, "history", false),
                Js.list(o, "following", Profile::read), Js.list(o, "followers", Profile::read), (int) Math.max(0, Math.min(100_000, Js.num(o, "hidden", 0))));
    }

    public JsonObject json() {
        return Js.op("discover").put("feed", Js.array(ids(feed), Js::prim)).put("levels", levels).put("history", history)
                .put("following", Js.array(following, Profile::json)).put("followers", Js.array(followers, Profile::json)).put("hidden", hidden).json();
    }
}
