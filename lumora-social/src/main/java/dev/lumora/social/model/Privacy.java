package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Who may do or see what: a level for each {@link Key} and rules for single players, which count before the level. */
public final class Privacy {
    /** From the widest to the narrowest. */
    public enum Level {
        EVERYONE, FRIENDS_OF_FRIENDS, FRIENDS, NOBODY;

        public final String id = name().toLowerCase(java.util.Locale.ROOT);

        /** Null for an unknown id. */
        public static Level of(String id) {
            for (Level l : values()) {
                if (l.id.equals(id)) {
                    return l;
                }
            }
            return null;
        }
    }

    /** What a level is set for, with the levels that have an effect and the one without a choice. */
    public enum Key {
        REQUESTS(Level.EVERYONE, Level.EVERYONE, Level.FRIENDS_OF_FRIENDS, Level.NOBODY),
        MESSAGES(Level.FRIENDS, Level.FRIENDS, Level.NOBODY),
        GROUPS(Level.FRIENDS, Level.FRIENDS, Level.NOBODY),
        ONLINE(Level.FRIENDS, Level.values()),
        LAST_SEEN(Level.FRIENDS, Level.values()),
        ACTIVITY(Level.FRIENDS, Level.values()),
        SERVER(Level.FRIENDS, Level.values()),
        STATUS_TEXT(Level.FRIENDS, Level.values()),
        PARTY(Level.FRIENDS, Level.values()),
        PROFILE(Level.EVERYONE, Level.values()),
        FRIEND_LIST(Level.NOBODY, Level.values()),
        SEARCH(Level.EVERYONE, Level.EVERYONE, Level.FRIENDS_OF_FRIENDS, Level.NOBODY),
        // the parts of a profile; what is counted is for nobody else until the player says so
        ABOUT(Level.FRIENDS, Level.values()),
        LINKS(Level.FRIENDS, Level.values()),
        FAVORITE_SERVERS(Level.FRIENDS, Level.values()),
        JOINED(Level.FRIENDS, Level.values()),
        PLAYTIME(Level.NOBODY, Level.values()),
        STATS(Level.NOBODY, Level.values()),
        /** Being suggested to others. */
        DISCOVER(Level.NOBODY, Level.EVERYONE, Level.FRIENDS_OF_FRIENDS, Level.NOBODY),
        FOLLOW(Level.NOBODY, Level.values()),
        /** The activities, as far as the player shares any. */
        FEED(Level.FRIENDS, Level.values());

        /** What a server without profiles does not know. */
        public static final List<Key> OF_PROFILE = List.of(ABOUT, LINKS, FAVORITE_SERVERS, JOINED, PLAYTIME, STATS);

        /** What a server without the discovery of players does not know. */
        public static final List<Key> OF_DISCOVER = List.of(DISCOVER, FOLLOW, FEED);

        /**
         * @param profiles whether the server has profiles; an older one refuses the levels of their parts
         * @param discover the same for {@link #OF_DISCOVER}
         */
        public boolean known(boolean profiles, boolean discover) {
            return (profiles || !OF_PROFILE.contains(this)) && (discover || !OF_DISCOVER.contains(this));
        }

        public final String id = name().toLowerCase(java.util.Locale.ROOT);
        public final Level standard;
        public final List<Level> levels;

        Key(Level standard, Level... levels) {
            this.standard = standard;
            this.levels = List.of(levels);
        }

        /** Null for an unknown id. */
        public static Key of(String id) {
            for (Key k : values()) {
                if (k.id.equals(id)) {
                    return k;
                }
            }
            return null;
        }

        /** The level with this id if it has an effect here, else null. */
        public Level level(String id) {
            Level l = Level.of(id);
            return l != null && levels.contains(l) ? l : null;
        }
    }

    /** A rule for one player. */
    public record Rule(Profile profile, Key key, boolean allow) {
        static Rule read(JsonObject o) {
            Profile p = Profile.read(Js.obj(o, "profile"));
            Key k = Key.of(Js.str(o, "key", ""));
            // without a clear yes it is a no
            return p == null || k == null ? null : new Rule(p, k, Js.bool(o, "allow", false));
        }

        JsonObject json() {
            return Js.obj().put("profile", profile.json()).put("key", key.id).put("allow", allow).json();
        }
    }

    public static final Privacy STANDARD = new Privacy(Map.of(), List.of());

    private final Map<Key, Level> levels;
    public final List<Rule> exceptions;

    /** A key without a level has the standard one. */
    public Privacy(Map<Key, Level> levels, List<Rule> exceptions) {
        Map<Key, Level> all = new EnumMap<>(Key.class);
        for (Key k : Key.values()) {
            Level l = levels.get(k);
            all.put(k, l != null && k.levels.contains(l) ? l : k.standard);
        }
        this.levels = Collections.unmodifiableMap(all);
        this.exceptions = List.copyOf(exceptions);
    }

    public Level level(Key key) {
        return levels.get(key);
    }

    /** Reads the push {@code privacy}. */
    public static Privacy read(JsonObject o) {
        JsonObject l = Js.obj(o, "levels");
        Map<Key, Level> levels = new EnumMap<>(Key.class);
        for (Key k : Key.values()) {
            String id = Js.str(l, k.id, null);
            if (id != null) {
                Level level = k.level(id);
                // a newer server may know a level this version does not: show the narrowest instead of a wrong promise
                levels.put(k, level == null ? Level.NOBODY : level);
            }
        }
        return new Privacy(levels, new ArrayList<>(Js.list(o, "exceptions", Rule::read)));
    }

    /** The push {@code privacy}. */
    public JsonObject json() {
        Js.Obj l = Js.obj();
        levels.forEach((k, v) -> l.put(k.id, v.id));
        return Js.op("privacy").put("levels", l.json()).put("exceptions", Js.array(exceptions, Rule::json)).json();
    }
}
