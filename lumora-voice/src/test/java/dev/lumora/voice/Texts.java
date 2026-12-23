package dev.lumora.voice;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Test helper: the real language files, so tests see the texts a player sees and a missing key fails. */
public final class Texts {
    private static final Map<String, String> GERMAN = load("de_de");

    private Texts() {}

    public static Map<String, String> load(String language) {
        try (var in = Texts.class.getResourceAsStream("/assets/lumoravoice/lang/" + language + ".json")) {
            return new Gson().fromJson(new InputStreamReader(Objects.requireNonNull(in, language), StandardCharsets.UTF_8), new TypeToken<Map<String, String>>() { }.getType());
        } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    public static String german(String key, Object... args) {
        String pattern = GERMAN.get(key);
        if (pattern == null) throw new AssertionError("no text for " + key);
        return args.length == 0 ? pattern : String.format(Locale.ROOT, pattern, args);
    }
}
