package dev.lumora.social.server;

import com.google.gson.JsonElement;
import dev.lumora.social.Js;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;

/**
 * The plain German text next to every code the server sends, from {@code /lang/de_de.json}. Current clients show their
 * own text for the code; this one is for older clients and for codes a client does not know. {@code {0}} is the first
 * argument, {@code {0:time}} the same as a time in epoch milliseconds, {@code {0:duration}} as a time span in milliseconds.
 */
final class Texts {
    private static final Map<String, String> DE = load();

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm").withZone(ZoneId.of("Europe/Berlin"));

    private Texts() {
    }

    static String text(String code, String... args) {
        String t = DE.getOrDefault(code, code);
        for (int i = 0; i < args.length; i++) {
            String time = "{" + i + ":time}";
            if (t.contains(time)) {
                t = t.replace(time, TIME.format(Instant.ofEpochMilli(Long.parseLong(args[i]))));
            }
            String duration = "{" + i + ":duration}";
            if (t.contains(duration)) {
                t = t.replace(duration, duration(Long.parseLong(args[i])));
            }
            t = t.replace("{" + i + "}", args[i]);
        }
        return t;
    }

    /** "23 Std. 5 Min.", rounded up, so that it is never too early. */
    private static String duration(long ms) {
        long minutes = Math.max(1, (ms + 59_999) / 60_000);
        long hours = minutes / 60;
        String rest = DE.get("duration.minutes").replace("{0}", String.valueOf(minutes % 60));
        String h = DE.get("duration.hours").replace("{0}", String.valueOf(hours));
        return hours == 0 ? rest : minutes % 60 == 0 ? h : h + " " + rest;
    }

    static boolean has(String code) {
        return DE.containsKey(code);
    }

    private static Map<String, String> load() {
        try (InputStream in = Texts.class.getResourceAsStream("/lang/de_de.json")) {
            if (in == null) {
                throw new IOException("missing /lang/de_de.json");
            }
            Map<String, String> m = new HashMap<>();
            for (Map.Entry<String, JsonElement> e : Js.object(new String(in.readAllBytes(), StandardCharsets.UTF_8)).entrySet()) {
                m.put(e.getKey(), e.getValue().getAsString());
            }
            return Map.copyOf(m);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
