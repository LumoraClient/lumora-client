package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import java.util.List;

/**
 * An encrypted group as far as the server knows it: who is in it and who is invited. Its name, its look and the names of the
 * roles are only on the devices of the members ({@link dev.lumora.social.e2ee.Chats.Roster}).
 */
public record Circle(String id, String owner, long created, List<Seat> members, List<Invited> invites, List<Entrance> links) {
    public record Seat(Profile profile, long joined) {
    }

    /** @param until epoch milliseconds */
    public record Invited(Profile profile, long until) {
    }

    /**
     * A link, without its code.
     *
     * @param by   who made it
     * @param uses how many may join with it, 0 for any number
     */
    public record Entrance(String id, String by, long uses, long used, long until) {
    }

    /** Null for a group from before encryption, whose ID is shorter. */
    public static Circle read(JsonObject o) {
        String id = Rules.uuid(Js.str(o, "id", null));
        return id == null ? null : new Circle(id, Js.str(o, "owner", ""), Js.num(o, "created", 0), List.copyOf(Js.list(o, "members", m -> {
            Profile p = Profile.read(Js.obj(m, "profile"));
            return p == null ? null : new Seat(p, Js.num(m, "joined", 0));
        })), List.copyOf(Js.list(o, "invites", i -> {
            Profile p = Profile.read(Js.obj(i, "profile"));
            return p == null ? null : new Invited(p, Js.num(i, "until", 0));
        })), List.copyOf(Js.list(o, "links", l -> new Entrance(Js.str(l, "id", ""), Js.str(l, "by", ""), Js.num(l, "uses", 0),
                Js.num(l, "used", 0), Js.num(l, "until", 0)))));
    }

    public String conv() {
        return Conv.group(id);
    }

    /** The member with this UUID, or null. */
    public Profile member(String uuid) {
        for (Seat s : members) {
            if (s.profile.uuid.equals(uuid)) {
                return s.profile;
            }
        }
        return null;
    }
}
