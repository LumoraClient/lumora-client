package dev.lumora.social.alerts;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * What the player wants to be told about on this computer, where and with which sound. It never leaves the computer: quiet
 * hours say when somebody sleeps. Launcher and game share the file, see {@link AlertFile}.
 *
 * @param quietFrom minutes of the day, as {@code quietTo}; the same for both means never
 */
public record AlertSettings(boolean mute, boolean quiet, int quietFrom, int quietTo, Map<AlertKind, Choice> kinds) {
    public static final List<String> SOUNDS = List.of("none", "soft", "bright", "short");
    static final int SCHEMA = 1;
    private static final int DAY = 24 * 60;
    public static final AlertSettings STANDARD = read(new JsonObject());

    /** @param sound one of {@link #SOUNDS} */
    public record Choice(boolean desktop, boolean game, String sound) {
    }

    public AlertSettings {
        kinds = Collections.unmodifiableMap(new EnumMap<>(kinds));
    }

    public Choice of(AlertKind k) {
        return kinds.get(k);
    }

    public AlertSettings with(AlertKind k, Choice c) {
        Map<AlertKind, Choice> m = new EnumMap<>(kinds);
        m.put(k, c);
        return new AlertSettings(mute, quiet, quietFrom, quietTo, m);
    }

    public AlertSettings muted(boolean on) {
        return new AlertSettings(on, quiet, quietFrom, quietTo, kinds);
    }

    public AlertSettings quiet(boolean on, int from, int to) {
        return new AlertSettings(mute, on, Math.floorMod(from, DAY), Math.floorMod(to, DAY), kinds);
    }

    /** Whether nothing may pop up or sound at this minute of the day. */
    public boolean silent(int minute) {
        return mute || quiet && (quietFrom <= quietTo ? minute >= quietFrom && minute < quietTo : minute >= quietFrom || minute < quietTo);
    }

    /** What is missing or makes no sense is as in the beginning. */
    static AlertSettings read(JsonObject o) {
        JsonObject q = Js.obj(o, "quiet");
        JsonObject all = Js.obj(o, "kinds");
        Map<AlertKind, Choice> kinds = new EnumMap<>(AlertKind.class);
        for (AlertKind k : AlertKind.values()) {
            JsonObject c = all == null ? null : Js.obj(all, k.id);
            String sound = Js.str(c, "sound", k.sound);
            kinds.put(k, new Choice(Js.bool(c, "desktop", k.on), Js.bool(c, "game", k.on), SOUNDS.contains(sound) ? sound : k.sound));
        }
        return new AlertSettings(Js.bool(o, "mute", false), Js.bool(q, "on", false), minute(q, "from", 22 * 60), minute(q, "to", 7 * 60), kinds);
    }

    private static int minute(JsonObject q, String key, int standard) {
        long m = Js.num(q, key, standard);
        return m >= 0 && m < DAY ? (int) m : standard;
    }

    /** Puts everything into {@code o}; what this version does not know stays. */
    void write(JsonObject o) {
        o.addProperty("schema", SCHEMA);
        o.addProperty("mute", mute);
        JsonObject q = child(o, "quiet");
        q.addProperty("on", quiet);
        q.addProperty("from", quietFrom);
        q.addProperty("to", quietTo);
        JsonObject all = child(o, "kinds");
        kinds.forEach((k, c) -> {
            JsonObject x = child(all, k.id);
            x.addProperty("desktop", c.desktop);
            x.addProperty("game", c.game);
            x.addProperty("sound", c.sound);
        });
    }

    private static JsonObject child(JsonObject o, String key) {
        JsonObject c = Js.obj(o, key);
        if (c == null) {
            c = new JsonObject();
            o.add(key, c);
        }
        return c;
    }
}
