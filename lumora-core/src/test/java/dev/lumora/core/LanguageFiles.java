package dev.lumora.core;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import dev.lumora.api.i18n.Translations;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** The language files of the version adapters, for tests of texts. */
public final class LanguageFiles {
    private LanguageFiles() {
    }

    /** {@code de_de.json} and {@code en_us.json} of every Minecraft version. */
    public static List<Path> all() {
        try (Stream<Path> walk = Files.walk(Path.of("..", "client"))) {
            return walk.filter(p -> p.toString().replace('\\', '/').matches(".*/src/main/resources/assets/lumora/lang/(de_de|en_us)\\.json"))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Map<String, String> read(Path file) {
        try {
            return new Gson().fromJson(Files.readString(file), new TypeToken<Map<String, String>>() { }.getType());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The texts as the game of one version shows them. */
    public static Translations translations(String language) {
        Map<String, String> texts = read(Path.of("..", "client", "mc1.21", "src", "main", "resources", "assets", "lumora", "lang",
                language + ".json"));
        return new Translations() {
            @Override
            public String translate(String key, Object... args) {
                return String.format(texts.getOrDefault(key, key), args);
            }

            @Override
            public boolean has(String key) {
                return texts.containsKey(key);
            }

            @Override
            public String language() {
                return language;
            }
        };
    }
}
