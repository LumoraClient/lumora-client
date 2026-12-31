package dev.lumora.core.chat.preview;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds the preview image, the title and the description a web page names in its head (Open Graph, Twitter card). */
final class PageImage {
    private static final Pattern TAG = Pattern.compile("<(meta|link)\\b([^>]{0,4096})>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTE = Pattern.compile("([a-zA-Z:_-]{1,40})\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))");
    private static final Pattern TITLE = Pattern.compile("<title[^>]{0,200}>([^<]{1,500})</title>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENTITY = Pattern.compile("&(#x?[0-9a-fA-F]{1,6}|[a-zA-Z]{2,6});");
    private static final Pattern YOUTUBE = Pattern.compile(
            "(?i)^https?://(?:(?:www\\.|m\\.|music\\.)?youtube\\.com/(?:watch\\?(?:[^#]*&)?v=|shorts/|live/|embed/)|youtu\\.be/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-]).*");
    private static final List<String> IMAGES = List.of("og:image:secure_url", "og:image:url", "og:image", "twitter:image",
            "twitter:image:src", "image_src");

    /** @param image address of the image, or null like the others */
    record Found(String image, String title, String description) {
    }

    private PageImage() {
    }

    static Found find(String html, URI page) {
        Map<String, String> values = new HashMap<>();
        Matcher m = TAG.matcher(html);
        while (m.find()) {
            Map<String, String> a = attributes(m.group(2));
            String key = m.group(1).equalsIgnoreCase("link") ? a.get("rel") : a.getOrDefault("property", a.get("name"));
            String value = m.group(1).equalsIgnoreCase("link") ? a.get("href") : a.get("content");
            if (key != null && value != null && !value.isBlank()) {
                values.putIfAbsent(key.toLowerCase(Locale.ROOT), value.strip());
            }
        }
        String title = values.get("og:title");
        if (title == null) {
            Matcher t = TITLE.matcher(html);
            title = t.find() ? unescape(t.group(1)).strip().replaceAll("\\s+", " ") : null;
        }
        String description = values.getOrDefault("og:description", values.get("description"));
        for (String k : IMAGES) {
            String v = values.get(k);
            if (v != null) {
                try {
                    return new Found(page.resolve(v.replace(" ", "%20")).toString(), title, description);
                } catch (IllegalArgumentException broken) {
                    // the next one
                }
            }
        }
        return new Found(null, title, description);
    }

    private static Map<String, String> attributes(String tag) {
        Map<String, String> out = new HashMap<>();
        Matcher m = ATTRIBUTE.matcher(tag);
        while (m.find()) {
            String v = m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4);
            out.putIfAbsent(m.group(1).toLowerCase(Locale.ROOT), unescape(v));
        }
        return out;
    }

    static String unescape(String s) {
        if (s.indexOf('&') < 0) {
            return s;
        }
        return ENTITY.matcher(s).replaceAll(r -> {
            String e = r.group(1);
            String c = switch (e.toLowerCase(Locale.ROOT)) {
                case "amp" -> "&";
                case "lt" -> "<";
                case "gt" -> ">";
                case "quot" -> "\"";
                case "apos" -> "'";
                case "nbsp" -> " ";
                default -> null;
            };
            if (c == null && e.startsWith("#")) {
                try {
                    int cp = e.charAt(1) == 'x' || e.charAt(1) == 'X' ? Integer.parseInt(e.substring(2), 16) : Integer.parseInt(e.substring(1));
                    c = Character.isValidCodePoint(cp) && cp >= 32 ? new String(Character.toChars(cp)) : "";
                } catch (NumberFormatException broken) {
                    c = null;
                }
            }
            return Matcher.quoteReplacement(c == null ? r.group() : c);
        });
    }

    /** The preview picture of a YouTube video, so its page is not loaded at all; null for other links. */
    static String youtube(String url) {
        Matcher m = YOUTUBE.matcher(url);
        return m.matches() ? "https://i.ytimg.com/vi/" + m.group(1) + "/hqdefault.jpg" : null;
    }
}
