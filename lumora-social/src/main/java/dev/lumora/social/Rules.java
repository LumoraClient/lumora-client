package dev.lumora.social;

import dev.lumora.social.model.Profile;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Limits and input rules shared by client and server. The server enforces them; the client applies them before
 * sending so the user sees the limit while typing.
 */
public final class Rules {
    /** Protocol version; a server rejects clients with another major version. */
    public static final int PROTOCOL = 1;

    /**
     * The random id of a login, joined at Mojang like a Minecraft server: 40 characters, the first one "0". Mojang takes
     * no longer ones. The hash of a Minecraft server is written as a number and never starts with a zero, so a proof for
     * one of the two can never be used for the other.
     */
    private static final Pattern LOGIN_ID = Pattern.compile("0[0-9a-f]{39}");

    public static final int MESSAGE_MAX = 500;
    public static final int GROUP_NAME_MAX = 32;
    public static final int GROUP_DESCRIPTION_MAX = 300;
    public static final int ROLE_NAME_MAX = 20;
    public static final int ROLES_MAX = 12;
    public static final int GROUP_MEMBERS_MAX = 100;
    public static final int GROUPS_PER_USER_MAX = 30;
    public static final int FRIENDS_MAX = 500;
    /** The text a player writes about himself, in code points. */
    public static final int STATUS_TEXT_MAX = 80;
    /** Folders for friends, players with an own privacy rule and mutual friends on a player card. */
    public static final int FOLDERS_MAX = 50;
    public static final int PRIVACY_EXCEPTIONS_MAX = 200;
    public static final int MUTUAL_MAX = 100;
    /** Gap between the positions of two friends, so that moving one of them changes only that one. */
    public static final int POSITION_STEP = 1024;
    private static final int POSITION_LIMIT = 1_000_000_000;
    /** What stays on the computer of the player: a note, tags and the name of a folder, in code points. */
    public static final int NOTE_MAX = 500;
    public static final int TAGS_MAX = 10;
    public static final int TAG_MAX = 24;
    public static final int FOLDER_NAME_MAX = 32;
    public static final int REPORT_TEXT_MAX = 1000;
    /** What players write about themselves in the profile, in code points, and how many favorite servers they show. */
    public static final int PROFILE_ABOUT_MAX = 300;
    public static final int PROFILE_SERVERS_MAX = 3;
    /** Patterns behind the head of a profile; clients draw them. The first one is the standard. */
    public static final List<String> BANNERS = List.of("plain", "gradient", "waves", "blocks", "stars", "stripes");
    /** What players like to do, chosen from this list: it can be compared and nobody has to look at it. */
    public static final List<String> INTERESTS = List.of("survival", "hardcore", "building", "creative", "redstone", "technical", "exploring",
            "farming", "modded", "pvp", "bedwars", "skywars", "skyblock", "minigames", "parkour", "speedrun", "roleplay", "economy", "events",
            "streaming");
    public static final int INTERESTS_MAX = 5;
    /** Players in one list of suggestions, activities in one page, servers kept of two friends. */
    public static final int SUGGESTIONS_MAX = 30;
    public static final int ACTIVITY_PAGE = 50;
    public static final int SHARED_SERVERS_MAX = 10;
    /** Entries of the history of notifications the server keeps for an account. */
    public static final int NOTICES_MAX = 100;
    /** Why a player is reported. */
    public static final List<String> REPORT_REASONS = List.of("spam", "insult", "cheating", "name", "skin", "profile", "other");
    /** Members of a party, the leader and open invitations included. */
    public static final int PARTY_MAX = 8;
    /** A world shared with friends. */
    public static final int WORLD_NAME_MAX = 64;
    public static final int WORLD_VERSION_MAX = 32;
    /** Guests a world has room for: an opened world of Minecraft takes 8 players, the host included. */
    public static final int WORLD_GUESTS = 7;
    /** Why the server ended the connection to the world of a friend (close codes): sent away or no friend any more. */
    public static final int TUNNEL_REMOVED = 4001;
    /** The host shares the world no longer. */
    public static final int TUNNEL_CLOSED = 4002;
    /** One of the two has used up what goes through the server in a day. */
    public static final int TUNNEL_DATA = 4003;
    /** The other side did not come. */
    public static final int TUNNEL_NOBODY = 4004;
    public static final int PRESENCE_DETAIL_MAX = 64;
    /** A shared status line (e.g. the song an addon shows under the name), in code points. */
    public static final int STATUS_MAX = 96;
    /** Players asked for in one status lookup. */
    public static final int STATUS_LOOKUP_MAX = 100;
    /** Cosmetics a player shows at once, players one client watches, players one emote reaches. */
    public static final int COSMETICS_MAX = 32;
    public static final int COSMETICS_WATCH_MAX = 128;
    public static final int EMOTE_TARGETS_MAX = 64;
    /** Players asked for in one Lumora-badge lookup (the tab list). */
    public static final int LUMORA_LOOKUP_MAX = 256;
    /** Largest cosmetic offset in pixels per axis. */
    public static final double COSMETIC_OFFSET_MAX = 8;
    /** Size, opacity and animation speed of a cosmetic in percent (100 is normal), its turns in degrees. */
    public static final int COSMETIC_SCALE_MIN = 50;
    public static final int COSMETIC_SCALE_MAX = 150;
    public static final int COSMETIC_OPACITY_MIN = 30;
    public static final int COSMETIC_SPEED_MIN = 25;
    public static final int COSMETIC_SPEED_MAX = 200;
    public static final int COSMETIC_TILT_MAX = 45;
    public static final int COSMETIC_TURN_MAX = 180;
    /** Who sees a shared status: every Lumora player, only friends, nobody (cleared). */
    public static final List<String> STATUS_SCOPES = List.of("all", "friends", "none");
    private static final Pattern STATUS_KEY = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern COSMETIC_ID = Pattern.compile("[a-z0-9_./-]{1,64}");
    private static final Pattern VARIANT_ID = Pattern.compile("[a-z0-9_-]{1,32}");
    private static final Pattern COSMETIC_COLOR = Pattern.compile("#[0-9A-Fa-f]{6}");
    public static final int HISTORY_PAGE = 50;
    /** Messages kept per conversation on the server. */
    public static final int HISTORY_KEPT = 1000;

    /** Icons a group or role may use; clients draw them, unknown keys fall back to "circle". */
    public static final List<String> ICONS = List.of("circle", "crown", "shield", "sword", "star", "bow", "pickaxe",
            "heart", "flame", "bolt", "gem", "flag");
    /** Colors a group or role may use (RGB), same palette in launcher and game. */
    public static final List<Integer> COLORS = List.of(0x18B4CC, 0x4F7CFF, 0x8B5CF6, 0xEC4899, 0xF2555A, 0xF5B342,
            0x3DD68C, 0x22C3A6, 0x98A1AD, 0xE8EAED);

    /** Entries of a list of capabilities that count. */
    private static final int CAPS_MAX = 32;
    private static final Pattern CAP = Pattern.compile("[a-z0-9.]{1,32}");

    /** An emoji travels as its gemoji name: each side draws it in its own way. */
    private static final Pattern EMOJI = Pattern.compile("[a-z0-9_+-]{1,40}");

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern UUID = Pattern.compile("[0-9a-f]{32}");
    /** Host with at least one dot, perhaps with a port. */
    private static final Pattern SERVER = Pattern.compile("(?=.{4,70}$)[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+(:[0-9]{1,5})?");

    private Rules() {
    }

    /**
     * Normalises user text: control and format characters (including bidi overrides and zero-width characters) are
     * removed, Minecraft formatting codes (§) are dropped, whitespace runs collapse (newlines become spaces unless
     * {@code multiline}), and the result is cut to {@code max} code points.
     */
    public static String clean(String s, int max, boolean multiline) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(Math.min(s.length(), max * 2));
        int count = 0;
        boolean space = false;
        for (int i = 0; i < s.length() && count < max; ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '§') {
                if (i < s.length()) {
                    i += Character.charCount(s.codePointAt(i)); // the formatting code after it
                }
                continue;
            }
            if (cp == '\n' && multiline) {
                // at most one empty line in a row
                int len = b.length();
                if (len >= 2 && b.charAt(len - 1) == '\n' && b.charAt(len - 2) == '\n') {
                    continue;
                }
                while (b.length() > 0 && b.charAt(b.length() - 1) == ' ') {
                    b.setLength(b.length() - 1);
                }
                b.append('\n');
                count++;
                space = false;
                continue;
            }
            int type = Character.getType(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                space = true;
                continue;
            }
            if (type == Character.CONTROL || type == Character.FORMAT || type == Character.UNASSIGNED
                    || type == Character.PRIVATE_USE || type == Character.SURROGATE) {
                continue;
            }
            if (space && b.length() > 0 && b.charAt(b.length() - 1) != '\n') {
                b.append(' ');
                count++;
                if (count >= max) {
                    break;
                }
            }
            space = false;
            b.appendCodePoint(cp);
            count++;
        }
        return b.toString().strip();
    }

    public static boolean validName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    /** Profile UUIDs travel without dashes, lower case. */
    public static String uuid(String s) {
        if (s == null) {
            return null;
        }
        String u = s.replace("-", "").toLowerCase(Locale.ROOT);
        return UUID.matcher(u).matches() ? u : null;
    }

    /** What the other side offers or understands ({@code hello.caps}, {@code welcome.caps}); what is no valid id is skipped. */
    public static java.util.Set<String> caps(com.google.gson.JsonElement in) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        if (in != null && in.isJsonArray()) {
            for (com.google.gson.JsonElement e : in.getAsJsonArray()) {
                if (out.size() >= CAPS_MAX) {
                    break;
                }
                if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() && CAP.matcher(e.getAsString()).matches()) {
                    out.add(e.getAsString());
                }
            }
        }
        return out;
    }

    /** The key of a shared status (an addon id), or null if it is not one. */
    public static String statusKey(String s) {
        return s != null && STATUS_KEY.matcher(s).matches() ? s : null;
    }

    /** A new random id for a login. */
    public static String newLoginId(java.security.SecureRandom random) {
        byte[] b = new byte[20];
        random.nextBytes(b);
        return "0" + java.util.HexFormat.of().formatHex(b).substring(1);
    }

    /** Whether joining this id at Mojang can only be meant for a Lumora server. */
    public static boolean isLoginId(String s) {
        return s != null && LOGIN_ID.matcher(s).matches();
    }

    /** A cosmetic or emote id of the built-in set ({@code [a-z0-9_./-]}, 1 to 64 characters), or null. */
    public static String cosmeticId(String s) {
        return s != null && COSMETIC_ID.matcher(s).matches() ? s : null;
    }

    /**
     * A cleaned loadout: at most {@link #COSMETICS_MAX} entries {@code {"id", "variant"?, "offset"?: [x, y, z]}} with
     * valid ids, valid variants and offsets clamped to {@link #COSMETIC_OFFSET_MAX} in half pixels, plus the
     * {@link #cosmeticOptions other settings}; anything else is dropped. Never null.
     */
    public static com.google.gson.JsonArray cosmetics(com.google.gson.JsonElement in) {
        com.google.gson.JsonArray out = new com.google.gson.JsonArray();
        if (in == null || !in.isJsonArray()) {
            return out;
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (com.google.gson.JsonElement e : in.getAsJsonArray()) {
            if (out.size() >= COSMETICS_MAX) {
                break;
            }
            if (!e.isJsonObject()) {
                continue;
            }
            com.google.gson.JsonObject o = e.getAsJsonObject();
            String id = o.has("id") && o.get("id").isJsonPrimitive() ? cosmeticId(o.get("id").getAsString()) : null;
            if (id == null || !seen.add(id)) {
                continue;
            }
            com.google.gson.JsonObject c = new com.google.gson.JsonObject();
            c.addProperty("id", id);
            if (o.has("variant") && o.get("variant").isJsonPrimitive() && VARIANT_ID.matcher(o.get("variant").getAsString()).matches()) {
                c.addProperty("variant", o.get("variant").getAsString());
            }
            if (o.has("offset") && o.get("offset").isJsonArray() && o.getAsJsonArray("offset").size() == 3) {
                com.google.gson.JsonArray off = new com.google.gson.JsonArray();
                boolean any = false;
                for (com.google.gson.JsonElement v : o.getAsJsonArray("offset")) {
                    double d = v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber() ? v.getAsDouble() : 0;
                    if (Double.isNaN(d) || Double.isInfinite(d)) {
                        d = 0;
                    }
                    d = Math.round(Math.max(-COSMETIC_OFFSET_MAX, Math.min(COSMETIC_OFFSET_MAX, d)) * 2) / 2.0;
                    any |= d != 0;
                    off.add(new com.google.gson.JsonPrimitive(d));
                }
                if (any) {
                    c.add("offset", off);
                }
            }
            cosmeticOptions(o, c);
            out.add(c);
        }
        return out;
    }

    /**
     * Copies the valid settings of one cosmetic that differ from the default, whole numbers clamped to their range:
     * {@code "scale"}, {@code "opacity"}, {@code "speed"} (percent), {@code "rot": [forward, turn, sideways]} (degrees),
     * {@code "color": "#RRGGBB"} and {@code "glow": true|false}.
     */
    public static void cosmeticOptions(com.google.gson.JsonObject from, com.google.gson.JsonObject to) {
        percent(from, to, "scale", COSMETIC_SCALE_MIN, COSMETIC_SCALE_MAX);
        percent(from, to, "opacity", COSMETIC_OPACITY_MIN, 100);
        percent(from, to, "speed", COSMETIC_SPEED_MIN, COSMETIC_SPEED_MAX);
        if (from.has("rot") && from.get("rot").isJsonArray() && from.getAsJsonArray("rot").size() == 3) {
            com.google.gson.JsonArray rot = new com.google.gson.JsonArray();
            boolean any = false;
            for (int i = 0; i < 3; i++) {
                int max = i == 1 ? COSMETIC_TURN_MAX : COSMETIC_TILT_MAX;
                int v = whole(from.getAsJsonArray("rot").get(i), 0, -max, max);
                any |= v != 0;
                rot.add(new com.google.gson.JsonPrimitive(v));
            }
            if (any) {
                to.add("rot", rot);
            }
        }
        com.google.gson.JsonElement color = from.get("color");
        if (color != null && color.isJsonPrimitive() && COSMETIC_COLOR.matcher(color.getAsString()).matches()) {
            to.addProperty("color", color.getAsString().toUpperCase(Locale.ROOT));
        }
        com.google.gson.JsonElement glow = from.get("glow");
        if (glow != null && glow.isJsonPrimitive() && glow.getAsJsonPrimitive().isBoolean()) {
            to.addProperty("glow", glow.getAsBoolean());
        }
    }

    private static void percent(com.google.gson.JsonObject from, com.google.gson.JsonObject to, String key, int min, int max) {
        int v = whole(from.get(key), 100, min, max);
        if (v != 100) {
            to.addProperty(key, v);
        }
    }

    /** A number rounded and clamped, {@code fallback} for anything else. */
    private static int whole(com.google.gson.JsonElement e, int fallback, int min, int max) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) {
            return fallback;
        }
        double d = e.getAsDouble();
        return Double.isNaN(d) || Double.isInfinite(d) ? fallback : (int) Math.round(Math.max(min, Math.min(max, d)));
    }

    /** A known status scope, "none" for anything else. */
    public static String statusScope(String s) {
        return STATUS_SCOPES.contains(s) ? s : "none";
    }

    public static String icon(String key) {
        return ICONS.contains(key) ? key : "circle";
    }

    private static final int[] NAME_COLORS = {0xA78BFA, 0xF472B6, 0x4ADE80, 0xFBBF24, 0x38BDF8, 0x818CF8, 0xFB7185, 0x2DD4BF};

    /** Stable per-player name color (RGB), the same in launcher and game. */
    public static int nameColor(String uuid) {
        return NAME_COLORS[Math.floorMod(uuid == null ? 0 : uuid.hashCode(), NAME_COLORS.length)];
    }

    /** The color of a friend or folder: one of {@link #COLORS}, 0 (none) for anything else. */
    public static int markColor(long rgb) {
        return rgb > 0 && rgb <= 0xFFFFFF && COLORS.contains((int) rgb) ? (int) rgb : 0;
    }

    /** The address of a Minecraft server in lower case, or null if it is none. */
    public static String server(String s) {
        String v = s == null || s.length() > 100 ? "" : s.strip().toLowerCase(Locale.ROOT);
        return SERVER.matcher(v).matches() ? v : null;
    }

    /** Those that are known, each once and not too many. */
    public static List<String> interests(java.util.Collection<String> in) {
        return in.stream().filter(INTERESTS::contains).distinct().limit(INTERESTS_MAX).toList();
    }

    /** A known banner, the standard for anything else. */
    public static String banner(String id) {
        return BANNERS.contains(id) ? id : BANNERS.get(0);
    }

    private static final Pattern PLAYER_LINK = Pattern.compile("lumora:player/([0-9a-f]{32})(?![0-9a-z])");

    /** What a player gives to others so that they find the profile; {@link #linkedPlayer} reads it again. */
    public static String playerLink(Profile p) {
        return p.name + " (lumora:player/" + p.uuid + ")";
    }

    /** The uuid from the link to a profile somewhere in {@code text}, or null. The name in front of it may be a lie. */
    public static String linkedPlayer(String text) {
        Matcher m = PLAYER_LINK.matcher(text == null || text.length() > 4000 ? "" : text);
        return m.find() ? m.group(1) : null;
    }

    /** The gemoji name of an emoji, "" for anything else. */
    public static String emoji(String name) {
        return name != null && EMOJI.matcher(name).matches() ? name : "";
    }

    /** A position in a list, far enough from the ends of an int that a gap can be added. */
    public static int position(long p) {
        return (int) Math.max(-POSITION_LIMIT, Math.min(POSITION_LIMIT, p));
    }

    public static int color(long rgb) {
        int c = (int) (rgb & 0xFFFFFF);
        return COLORS.contains(c) ? c : COLORS.get(0);
    }
}
