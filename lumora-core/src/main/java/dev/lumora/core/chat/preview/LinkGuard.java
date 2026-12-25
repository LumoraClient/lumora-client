package dev.lumora.core.chat.preview;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;

/**
 * Which addresses a link preview may load. Loading a page tells its owner the player's IP address, and anybody can write a
 * link into the chat, so: only http and https on their normal ports, never this computer or the home network, and by
 * default only well-known sites.
 */
public final class LinkGuard {
    /** Sites (with all their subdomains) that are loaded without the setting "all sites". */
    static final List<String> KNOWN = List.of(
            "youtube.com", "youtu.be", "ytimg.com", "imgur.com", "discordapp.com", "discordapp.net", "discord.com", "discord.gg",
            "github.com", "githubusercontent.com", "githubassets.com", "gyazo.com", "prnt.sc", "prntscr.com", "ibb.co",
            "postimg.cc", "tenor.com", "giphy.com", "reddit.com", "redd.it", "redditmedia.com", "redditstatic.com",
            "twitter.com", "x.com", "twimg.com", "twitch.tv", "jtvnw.net", "ttvnw.net", "wikipedia.org", "wikimedia.org",
            "minecraft.net", "minecraft.wiki", "mojang.com", "modrinth.com", "curseforge.com", "forgecdn.net", "planetminecraft.com",
            "namemc.com", "spigotmc.org", "papermc.io", "steampowered.com", "steamstatic.com", "steamcommunity.com",
            "jardateien.de");

    private LinkGuard() {
    }

    /** The address if it may be asked at all (before its IP is known), or null. */
    public static URI parse(String url) {
        if (url == null || url.length() > 2048) {
            return null;
        }
        String u = url.strip();
        if (u.regionMatches(true, 0, "www.", 0, 4)) {
            u = "https://" + u;
        }
        try {
            URI uri = new URI(u.replace(" ", "%20").replace("|", "%7C"));
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = host(uri);
            if (!scheme.equals("http") && !scheme.equals("https") || host.isEmpty() || uri.getRawUserInfo() != null) {
                return null; // "https://known.com@other.com" is only used to deceive
            }
            int port = uri.getPort();
            if (port != -1 && port != (scheme.equals("http") ? 80 : 443)) {
                return null;
            }
            if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".lan")
                    || host.endsWith(".internal") || host.endsWith(".home.arpa") || host.indexOf('.') < 0 && host.indexOf(':') < 0) {
                return null;
            }
            // the host as it is checked: Java remembers the addresses of exactly this name for the request that follows
            String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
            return new URI(scheme + "://" + host + (port == -1 ? "" : ":" + port) + path + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
        } catch (URISyntaxException e) {
            return null;
        }
    }

    static String host(URI uri) {
        String h = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        return h.endsWith(".") ? h.substring(0, h.length() - 1) : h;
    }

    public static boolean known(URI uri) {
        String h = host(uri);
        for (String k : KNOWN) {
            if (h.equals(k) || h.endsWith("." + k)) {
                return true;
            }
        }
        return false;
    }

    /** Whether an IP address is on the internet and not this computer, the home network or another special range. */
    public static boolean isPublic(InetAddress a) {
        if (a == null || a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isMulticastAddress()) {
            return false;
        }
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) {
            return publicV4(b, 0);
        }
        if (a instanceof Inet6Address) {
            int first = b[0] & 0xFF;
            if ((first & 0xFE) == 0xFC) {
                return false; // unique local
            }
            boolean zeros = true;
            for (int i = 0; i < 10; i++) {
                zeros &= b[i] == 0;
            }
            if (zeros) {
                return false; // ::, ::1 and IPv4 written as IPv6
            }
            if (first == 0x00 && (b[1] & 0xFF) == 0x64 && (b[2] & 0xFF) == 0xFF && (b[3] & 0xFF) == 0x9B) {
                return publicV4(b, 12); // NAT64
            }
            if (first == 0x20 && b[1] == 0x02) {
                return publicV4(b, 2); // 6to4
            }
            return (first & 0xE0) == 0x20 && !(first == 0x20 && b[1] == 0x01 && b[2] == 0 && b[3] == 0); // global, not Teredo
        }
        return false;
    }

    private static boolean publicV4(byte[] b, int at) {
        int a = b[at] & 0xFF;
        int c = b[at + 1] & 0xFF;
        int d = b[at + 2] & 0xFF;
        return !(a == 0 || a == 10 || a == 127 || a >= 224 || a == 100 && c >= 64 && c < 128 || a == 169 && c == 254
                || a == 172 && c >= 16 && c < 32 || a == 192 && c == 168 || a == 192 && c == 0 && (d == 0 || d == 2)
                || a == 198 && (c == 18 || c == 19) || a == 198 && c == 51 && d == 100 || a == 203 && c == 0 && d == 113);
    }
}
