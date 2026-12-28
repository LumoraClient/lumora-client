package dev.lumora.social.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;

/** An accepted friend with the current presence. */
public final class Friend {
    public final Profile profile;
    public final Presence presence;
    public final long since;
    /** What the friend wrote about himself, or null; see {@link StatusText#visible}. */
    public final StatusText statusText;
    /** When the friend was last seen online (epoch milliseconds), 0 if that is unknown or not to be told. */
    public final long lastSeen;

    public Friend(Profile profile, Presence presence, long since) {
        this(profile, presence, since, null, 0);
    }

    public Friend(Profile profile, Presence presence, long since, StatusText statusText, long lastSeen) {
        this.profile = profile;
        this.presence = presence;
        this.since = since;
        this.statusText = statusText;
        this.lastSeen = Math.max(0, lastSeen);
    }

    public Friend withPresence(Presence p) {
        return new Friend(profile, p, since, statusText, lastSeen);
    }

    /** This after the push {@code presence}: without {@code statusText} or {@code lastSeen} the old one stays, null or 0 clears it. */
    public Friend withPush(JsonObject o) {
        JsonElement s = o.get("statusText");
        return new Friend(profile, Presence.read(Js.obj(o, "presence")), since,
                s == null ? statusText : s.isJsonObject() ? StatusText.read(s.getAsJsonObject()) : null, Js.num(o, "lastSeen", lastSeen));
    }

    /** The push {@code presence} with everything. */
    public static JsonObject push(String uuid, Presence presence, StatusText statusText, long lastSeen) {
        return Js.op("presence").put("uuid", uuid).put("presence", presence.json())
                .put("statusText", statusText == null ? JsonNull.INSTANCE : statusText.json()).put("lastSeen", lastSeen).json();
    }

    public static Friend read(JsonObject o) {
        Profile p = Profile.read(Js.obj(o, "profile"));
        return p == null ? null : new Friend(p, Presence.read(Js.obj(o, "presence")), Js.num(o, "since", 0),
                StatusText.read(Js.obj(o, "statusText")), Js.num(o, "lastSeen", 0));
    }

    public JsonObject json() {
        return Js.obj().put("profile", profile.json()).put("presence", presence.json()).put("since", since)
                .put("statusText", statusText == null ? null : statusText.json()).put("lastSeen", lastSeen).json();
    }
}
