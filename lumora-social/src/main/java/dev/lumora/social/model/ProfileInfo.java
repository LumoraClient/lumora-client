package dev.lumora.social.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What players write and choose for their profile. Others see each part only as far as the player allows it.
 *
 * @param color   one of {@link Rules#COLORS}, 0 for none
 * @param banner  one of {@link Rules#BANNERS}
 * @param servers addresses of favorite servers, chosen by hand and never collected
 * @param interests some of {@link Rules#INTERESTS}
 * @param count   whether the server counts the time in worlds
 */
public record ProfileInfo(String about, int color, String banner, List<Link> links, List<String> servers, List<String> interests, boolean count) {
    public static final ProfileInfo NONE = new ProfileInfo("", 0, Rules.BANNERS.get(0), List.of(), List.of(), List.of(), true);

    /** Where else a player can be found. Never an address: only a name, so that a profile cannot lead to any page. */
    public enum Service {
        DISCORD("[a-z0-9_][a-z0-9_.]{1,31}", null),
        YOUTUBE("[A-Za-z0-9_][A-Za-z0-9_.-]{2,29}", "https://www.youtube.com/@"),
        TWITCH("[A-Za-z0-9_]{3,25}", "https://www.twitch.tv/"),
        TIKTOK("[A-Za-z0-9_][A-Za-z0-9_.]{1,23}", "https://www.tiktok.com/@"),
        INSTAGRAM("[A-Za-z0-9_][A-Za-z0-9_.]{0,29}", "https://www.instagram.com/"),
        X("[A-Za-z0-9_]{1,15}", "https://x.com/"),
        GITHUB("[A-Za-z0-9][A-Za-z0-9-]{0,38}", "https://github.com/");

        public final String id = name().toLowerCase(Locale.ROOT);
        private final Pattern name;
        private final String page;

        Service(String name, String page) {
            this.name = Pattern.compile(name);
            this.page = page;
        }

        /** Null for an unknown id. */
        public static Service of(String id) {
            for (Service s : values()) {
                if (s.id.equals(id)) {
                    return s;
                }
            }
            return null;
        }

        /** The name as it is stored, without the "@" many write in front; null if this service has no such names. */
        public String clean(String value) {
            String v = value == null ? "" : value.strip();
            v = v.startsWith("@") ? v.substring(1) : v;
            v = this == DISCORD ? v.toLowerCase(Locale.ROOT) : v;
            return name.matcher(v).matches() ? v : null;
        }
    }

    /** @param name as {@link Service#clean} gives it */
    public record Link(Service service, String name) {
        /** The page of the player, null where a service has none. */
        public String page() {
            return service.page == null ? null : service.page + name;
        }

        /** Null for a service this version does not know and for a name that is none. */
        static Link read(JsonObject o) {
            Service s = Service.of(Js.str(o, "service", ""));
            String name = s == null ? null : s.clean(Js.str(o, "name", ""));
            return name == null ? null : new Link(s, name);
        }

        JsonObject json() {
            return Js.obj().put("service", service.id).put("name", name).json();
        }
    }

    public ProfileInfo {
        links = List.copyOf(links);
        servers = List.copyOf(servers);
        interests = List.copyOf(interests);
    }

    /** Whether there is nothing to store. */
    public boolean isEmpty() {
        return equals(NONE);
    }

    public ProfileInfo counting(boolean on) {
        return new ProfileInfo(about, color, banner, links, servers, interests, on);
    }

    /** What is wrong in the message is left out; one of each service and each server only once. */
    public static ProfileInfo read(JsonObject o) {
        List<Link> links = new ArrayList<>();
        Set<Service> known = new HashSet<>();
        for (Link l : Js.list(o, "links", Link::read)) {
            if (known.add(l.service)) {
                links.add(l);
            }
        }
        List<String> servers = new ArrayList<>();
        JsonElement a = o == null ? null : o.get("servers");
        for (JsonElement e : a != null && a.isJsonArray() ? a.getAsJsonArray() : new JsonArray()) {
            String s = e.isJsonPrimitive() ? Rules.server(e.getAsString()) : null;
            if (s != null && !servers.contains(s) && servers.size() < Rules.PROFILE_SERVERS_MAX) {
                servers.add(s);
            }
        }
        return new ProfileInfo(Rules.clean(Js.str(o, "about", ""), Rules.PROFILE_ABOUT_MAX, true), Rules.markColor(Js.num(o, "color", 0)),
                Rules.banner(Js.str(o, "banner", "")), links, servers, Rules.interests(Js.strings(o, "interests")), Js.bool(o, "count", true));
    }

    public JsonObject json() {
        return Js.obj().put("about", about).put("color", color).put("banner", banner).put("links", Js.array(links, Link::json))
                .put("servers", Js.array(servers, Js::prim)).put("interests", Js.array(interests, Js::prim)).put("count", count).json();
    }
}
