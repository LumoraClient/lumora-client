package dev.lumora.voice;

import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

/** Every text a player sees is in the language files, in German and English; none is in the code. */
class LanguageFilesTest {
    private static final Path SOURCES = Path.of("src", "main", "java");
    private static final Pattern LITERAL = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\""), PLACEHOLDER = Pattern.compile("%(?:\\d+\\$)?s");
    private static final Pattern COMMENT = Pattern.compile("/\\*.*?\\*/|(?m)^\\s*//[^\\n]*$", Pattern.DOTALL);

    /** File and string literal of the whole module, without comments. */
    private static List<Map.Entry<String, String>> literals() throws Exception {
        var out = new ArrayList<Map.Entry<String, String>>();
        try (var files = Files.walk(SOURCES)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                var literal = LITERAL.matcher(COMMENT.matcher(Files.readString(file)).replaceAll(""));
                while (literal.find()) out.add(Map.entry(file.getFileName().toString(), literal.group(1)));
            }
        }
        assertTrue(out.size() > 300, "sources found: " + out.size());
        return out;
    }

    @Test void bothLanguagesHaveTheSameKeysAndPlaceholders() {
        var german = Texts.load("de_de"); var english = Texts.load("en_us");
        assertEquals(new TreeSet<>(german.keySet()), new TreeSet<>(english.keySet()));
        german.forEach((key, text) -> {
            assertFalse(text.isBlank() || english.get(key).isBlank(), key);
            assertEquals(PLACEHOLDER.matcher(text).results().count(), PLACEHOLDER.matcher(english.get(key)).results().count(), key);
            // a bare percent sign breaks Minecraft's formatting
            assertFalse(PLACEHOLDER.matcher(text + english.get(key)).replaceAll("").contains("%"), key);
        });
    }

    @Test void everyKeyInTheCodeHasAText() throws Exception {
        var german = Texts.load("de_de"); int checked = 0;
        for (var literal : literals()) {
            String key = literal.getValue();
            if (!key.matches("lumoravoice\\.[a-z_.]*[a-z_]") || key.matches("lumoravoice\\.(json|smoke)")) continue;
            assertTrue(german.containsKey(key), literal.getKey() + ": " + key);
            checked++;
        }
        assertTrue(checked > 200, "keys found: " + checked);
    }

    @Test void noGermanTextIsInTheCode() throws Exception {
        for (var literal : literals()) assertFalse(Pattern.compile("[äöüÄÖÜß„“]").matcher(literal.getValue()).find(), literal.getKey() + ": " + literal.getValue());
    }
}
