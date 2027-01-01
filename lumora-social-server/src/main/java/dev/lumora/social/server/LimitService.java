package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * All limits of the server: how long something may be, how many of something there may be, and how often an account may do
 * something. The founder changes them while the server runs ({@link SocialAdmin#changeSetting}), each one only within a
 * range that keeps the server usable. Guarded by the hub's lock.
 */
final class LimitService {
    private static final long MINUTE = 60_000;
    private static final long HOUR = 60 * MINUTE;
    private static final long DAY = 24 * HOUR;

    enum Limit {
        // never above the constants: clients cut there, and the columns of the database are no longer
        // friends: a new order of all of them has to fit into a frame of WsServer
        MESSAGE_LENGTH("messages.length.max", Rules.MESSAGE_MAX, 20, Rules.MESSAGE_MAX),
        GROUP_NAME("groups.name.max", Rules.GROUP_NAME_MAX, 3, Rules.GROUP_NAME_MAX),
        GROUP_DESCRIPTION("groups.description.max", Rules.GROUP_DESCRIPTION_MAX, 0, Rules.GROUP_DESCRIPTION_MAX),
        FRIENDS("friends.max", Rules.FRIENDS_MAX, 1, 1800),
        FRIEND_REQUESTS("friends.requests.max", 20, 1, 500),
        FRIEND_REQUESTS_INCOMING("friends.requests.incoming.max", 50, 1, 500),
        FOLDERS("friends.folders.max", Rules.FOLDERS_MAX, 0, Rules.FOLDERS_MAX),
        EXCEPTIONS("privacy.exceptions.max", Rules.PRIVACY_EXCEPTIONS_MAX, 0, 1000),
        /** Of one player in 24 hours. */
        REPORTS("reports.day.max", 5, 1, 100),
        GROUPS("groups.max", 30, 1, 200),
        GROUP_MEMBERS("groups.members.max", 100, 2, 500),
        GROUP_ROLES("groups.roles.max", 12, 2, 50),
        PARTY("party.max", 8, 2, 50),
        /** 1: clients without encryption may still write direct messages everybody who runs the server can read. */
        PLAIN_DM("chat.plain.dm", 1, 0, 1),
        /** 1: the same for the old groups; 0: they can only be read. */
        PLAIN_GROUP("chat.plain.group", 1, 0, 1),
        /**
         * Of one device in 24 hours, then its last resort. A device keeps the private parts of a limited number of packages, and
         * whoever takes many must not make it forget those that are still needed.
         */
        PACKAGES_DAY("keys.packages.day.max", 25, 1, 50),
        CONNECTIONS("connections.max", 6, 2, 16),
        FOLLOWING("follows.max", 200, 0, 1000),
        FOLLOWERS("follows.followers.max", 500, 0, 2000),
        /** Shared status lines of one connection: one for each addon that has one. */
        STATUS_KEYS("status.keys.max", 32, 1, 200),
        /** Of one file, in MB. Clients take no larger ones. */
        FILE_SIZE("files.size.max", 25, 1, 25),
        /** What one account may upload and download in 24 hours, in MB. */
        FILES_DAY("files.day.max", 250, 1, 10_000),
        FILES_DOWN("files.downloads.day.max", 2000, 10, 100_000),
        /** All files together, in GB. */
        FILES_TOTAL("files.total.max", 20, 1, 2000),
        FILES_KEEP("files.keep.days", 30, 1, 365),
        /** Guests in one shared world. */
        WORLD_GUESTS("worlds.guests.max", Rules.WORLD_GUESTS, 1, 50),
        /** Guests in all worlds together. 0: nobody can join any more. */
        WORLD_TUNNELS("worlds.tunnels.max", 50, 0, 2000),
        /** Of one guest, both directions together, in KB a second. */
        WORLD_SPEED("worlds.speed.max", 2048, 16, 100_000),
        /** What goes through the server for one account in a day, as host and as guest together, in MB. */
        WORLD_DATA("worlds.data.day.max", 20_000, 1, 1_000_000),

        RATE_MESSAGES("rate.messages", 12, 1, 1000, 10_000, "rate.messages"),
        RATE_MESSAGE_CHANGES("rate.messages.changes", 20, 1, 600, MINUTE, "rate.changes"),
        RATE_HISTORY("rate.messages.history", 240, 10, 2400, MINUTE, "rate.queries"),
        RATE_SEARCH("rate.messages.search", 30, 1, 600, MINUTE, "rate.queries"),
        RATE_FRIEND_REQUESTS("rate.friends.requests", 10, 1, 600, MINUTE, "rate.friend_requests"),
        RATE_CHANGES("rate.friends.changes", 60, 1, 600, MINUTE, "rate.changes"),
        RATE_BLOCKS("rate.friends.blocks", 30, 1, 600, MINUTE, "rate.changes"),
        RATE_SORTING("rate.friends.sorting", 240, 10, 2400, MINUTE, "rate.changes"),
        /** Changes every friend at once. Clients need it only if there is no room left between two. */
        RATE_ORDER("rate.friends.order", 10, 1, 60, MINUTE, "rate.changes"),
        RATE_CARDS("rate.friends.cards", 60, 1, 600, MINUTE, "rate.queries"),
        RATE_GROUPS("rate.groups.new", 5, 1, 200, 10 * MINUTE, "rate.groups"),
        RATE_GROUP_CHANGES("rate.groups.changes", 60, 1, 600, MINUTE, "rate.changes"),
        RATE_PARTY("rate.party.invites", 20, 1, 600, MINUTE, "rate.party"),
        RATE_PARTY_CHANGES("rate.party.changes", 60, 10, 600, MINUTE, "rate.changes"),
        RATE_WORLDS("rate.worlds.changes", 60, 10, 600, MINUTE, "rate.changes"),
        RATE_WORLD_INVITES("rate.worlds.invites", 20, 1, 600, MINUTE, "rate.changes"),
        RATE_WORLD_JOINS("rate.worlds.joins", 20, 1, 600, MINUTE, "rate.changes"),
        // clients send these by themselves, for everything that is read or played: only what no player does is too much
        RATE_PRESENCE("rate.presence", 120, 30, 1200, MINUTE, "rate.changes"),
        RATE_READ("rate.messages.read", 600, 60, 1200, MINUTE, "rate.changes"),
        RATE_SETTINGS("rate.settings", 30, 1, 600, MINUTE, "rate.changes"),
        RATE_PRIVACY("rate.privacy", 120, 1, 1200, MINUTE, "rate.changes"),
        RATE_PROFILE("rate.profile", 20, 1, 600, MINUTE, "rate.changes"),
        RATE_FIND("rate.players.find", 20, 1, 600, MINUTE, "rate.queries"),
        RATE_DISCOVER("rate.discover", 10, 1, 600, MINUTE, "rate.queries"),
        RATE_FEED("rate.activities", 30, 1, 600, MINUTE, "rate.queries"),
        RATE_FOLLOWS("rate.follows", 20, 1, 600, MINUTE, "rate.changes"),
        /** The same player, who is told each time. */
        RATE_FOLLOWS_PLAYER("rate.follows.player", 2, 1, 1000, DAY, "rate.changes"),
        RATE_NOTICES("rate.notifications", 120, 10, 1200, MINUTE, "rate.changes"),
        RATE_STATUS_TEXT("rate.status.text", 20, 1, 600, MINUTE, "rate.changes"),
        RATE_STATUS("rate.status.changes", 30, 1, 600, MINUTE, "rate.changes"),
        RATE_STATUS_QUERIES("rate.status.queries", 120, 10, 1200, MINUTE, "rate.queries"),
        RATE_COSMETICS("rate.cosmetics.changes", 30, 1, 600, MINUTE, "rate.changes"),
        RATE_COSMETICS_QUERIES("rate.cosmetics.queries", 60, 10, 600, MINUTE, "rate.queries"),
        RATE_BADGE_QUERIES("rate.badge.queries", 20, 10, 600, MINUTE, "rate.queries"),
        RATE_EMOTES("rate.emotes", 40, 1, 600, MINUTE, "rate.emotes"),

        /** New PCs and identities. Their keys are remembered for good, so there must not be many. */
        RATE_DEVICES_NEW("rate.devices.new", 20, 1, 1000, DAY, "rate.changes"),
        /** PCs that ask to be let in. Each time somebody can try to guess the code. */
        RATE_DEVICES_REGISTER("rate.devices.register", 5, 1, 1000, HOUR, "rate.changes"),
        RATE_DEVICES("rate.devices.changes", 60, 5, 1000, HOUR, "rate.changes"),
        RATE_DEVICES_QUERIES("rate.devices.queries", 60, 10, 1200, MINUTE, "rate.queries"),
        /** Lists and backups with a signature that is not of the identity. */
        RATE_SIGNATURES("rate.devices.signatures", 10, 1, 1000, HOUR, "rate.changes"),
        RATE_RECOVERY("rate.devices.recovery", 10, 1, 1000, DAY, "rate.queries"),
        /** One for each friend when a client starts. */
        RATE_IDENTITIES("rate.identities", 1200, 60, 4800, MINUTE, "rate.queries"),
        RATE_KEYS("rate.keys.publish", 30, 5, 1000, HOUR, "rate.changes"),
        RATE_CLAIMS("rate.keys.claims", 60, 1, 1200, MINUTE, "rate.queries"),
        /** Of one account from another one: nobody may use up somebody's packages. */
        RATE_CLAIMS_PLAYER("rate.keys.claims.player", 20, 1, 1000, HOUR, "rate.queries"),

        /** Also reactions, marks and changes: the server cannot tell them from messages. */
        RATE_CHAT("rate.chat.messages", 30, 1, 1000, 10_000, "rate.changes"),
        /** New groups and commits. They are large, and clients make few. */
        RATE_CHAT_GROUPS("rate.chat.groups", 400, 5, 2400, HOUR, "rate.changes"),
        /** The same for the chat with one player. */
        RATE_CHAT_GROUPS_PLAYER("rate.chat.groups.player", 20, 1, 1000, HOUR, "rate.changes"),
        /** In one group. Whoever brings in a hundred players needs two for each of them. */
        RATE_CHAT_GROUPS_GROUP("rate.chat.groups.group", 300, 5, 2400, HOUR, "rate.changes"),
        /** Codes of links. They cannot be guessed, but nobody needs many. */
        RATE_LINKS("rate.groups.links", 20, 1, 600, MINUTE, "rate.queries"),
        RATE_CHAT_QUERIES("rate.chat.queries", 600, 60, 4800, MINUTE, "rate.queries"),
        RATE_FILES("rate.files", 60, 5, 600, 10 * MINUTE, "rate.files"),
        /** Clients load the pictures of a chat by themselves, but only once. */
        RATE_FILES_OPEN("rate.files.open", 300, 10, 2400, MINUTE, "rate.queries"),
        /** For one player. */
        RATE_TYPING("rate.chat.typing", 1, 1, 10, 3000, "rate.changes");

        final String key;
        private final long standard;
        final long min;
        final long max;
        /** Rates: the time the number is for. 0: an amount. */
        final long windowMs;
        /** Rates: the refusal. */
        final String code;

        Limit(String key, long standard, long min, long max) {
            this(key, standard, min, max, 0, null);
        }

        Limit(String key, long standard, long min, long max, long windowMs, String code) {
            this.key = key;
            this.standard = standard;
            this.min = min;
            this.max = max;
            this.windowMs = windowMs;
            this.code = code;
        }

        long standard() {
            return this == RATE_MESSAGES ? Hub.messageBurst : standard;
        }
    }

    /** uuid (or that and another one) to the times of what the account did last; counts over all its connections. */
    private final Map<String, Map<Limit, ArrayDeque<Long>>> used = new HashMap<>();
    /** Only what differs from the standard. */
    private Map<Limit, Long> changed = new EnumMap<>(Limit.class);
    /** Stored values that make no sense are reported once. */
    private boolean reported;

    long get(Limit l) {
        Long v = changed.get(l);
        return v == null ? l.standard() : v;
    }

    int size(Limit l) {
        return (int) get(l);
    }

    /** The stored settings; what is out of range (written by hand or by another version) counts as not set. */
    void apply(Map<String, Long> stored) {
        Map<Limit, Long> next = new EnumMap<>(Limit.class);
        List<String> bad = new ArrayList<>();
        for (Limit l : Limit.values()) {
            Long v = stored.get(l.key);
            if (v == null) {
                continue;
            }
            if (v >= l.min && v <= l.max) {
                next.put(l, v);
            } else {
                bad.add(l.key);
            }
        }
        if (!bad.isEmpty() && !reported) {
            Log.warn("Stored limits out of range, using the standard: " + bad);
        }
        reported = !bad.isEmpty();
        changed = next;
    }

    /** The limit with this key and room for this value, else a refusal. */
    static Limit check(String key, long value) {
        for (Limit l : Limit.values()) {
            if (l.key.equals(key)) {
                if (value < l.min || value > l.max) {
                    throw new Hub.Refusal("limits.out_of_range", key, String.valueOf(l.min), String.valueOf(l.max));
                }
                return l;
            }
        }
        throw new Hub.Refusal("limits.unknown_key", Rules.clean(key, 64, false));
    }

    void set(Limit l, long value) {
        changed.put(l, value);
    }

    /** For the administration, sorted by key. */
    JsonObject json() {
        List<Limit> all = new ArrayList<>(List.of(Limit.values()));
        all.sort(Comparator.comparing(l -> l.key));
        return Js.obj().put("settings", Js.array(all, l -> Js.obj().put("key", l.key).put("value", get(l))
                .put("default", l.standard()).put("min", l.min).put("max", l.max).json())).json();
    }

    /** What the clients need to know while the player types. */
    JsonObject forClients() {
        return Js.obj().put("message", get(Limit.MESSAGE_LENGTH)).put("groupName", get(Limit.GROUP_NAME))
                .put("groupDescription", get(Limit.GROUP_DESCRIPTION)).put("groups", get(Limit.GROUPS))
                .put("groupMembers", get(Limit.GROUP_MEMBERS)).put("friends", get(Limit.FRIENDS)).put("folders", get(Limit.FOLDERS))
                .put("exceptions", get(Limit.EXCEPTIONS)).put("fileSize", get(Limit.FILE_SIZE)).put("fileDays", get(Limit.FILES_KEEP))
                .put("worldGuests", get(Limit.WORLD_GUESTS)).json();
    }

    /** The limit as an argument of a refusal. */
    String text(Limit l) {
        return String.valueOf(get(l));
    }

    /** Counts one use of a rate; refused if the account did it too often. */
    void take(String uuid, Limit l) {
        used(uuid, l).addLast(System.currentTimeMillis());
    }

    /** The same for something that is limited for each of the others. */
    void take(String uuid, String other, Limit l) {
        take(uuid + other, l);
    }

    /** Only refused if it was done too often, but not counted. */
    void check(String uuid, Limit l) {
        used(uuid, l);
    }

    private ArrayDeque<Long> used(String uuid, Limit l) {
        long now = System.currentTimeMillis();
        long max = get(l);
        ArrayDeque<Long> q = used.computeIfAbsent(uuid, k -> new EnumMap<>(Limit.class)).computeIfAbsent(l, k -> new ArrayDeque<>());
        while (!q.isEmpty() && now - q.peekFirst() > l.windowMs) {
            q.removeFirst();
        }
        if (q.size() >= max) {
            // the limit may have been lowered since: then more than one use has to be over first
            Iterator<Long> it = q.iterator();
            for (long over = q.size() - max; over > 0; over--) {
                it.next();
            }
            throw new Hub.Refusal(l.code, l == Limit.RATE_MESSAGES ? new String[]{text(l)} : new String[0])
                    .retryAfter(it.next() + l.windowMs + 1 - now);
        }
        return q;
    }

    /** The account is gone. */
    void forget(String uuid) {
        used.keySet().removeIf(k -> k.contains(uuid));
    }

    /** Drops what is older than its window. */
    void prune() {
        long now = System.currentTimeMillis();
        used.values().removeIf(rates -> {
            rates.entrySet().removeIf(e -> e.getValue().isEmpty() || now - e.getValue().peekLast() > e.getKey().windowMs);
            return rates.isEmpty();
        });
    }
}
