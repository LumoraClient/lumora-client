package dev.lumora.core.social;

import dev.lumora.api.i18n.Translations;
import dev.lumora.core.LanguageFiles;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialText;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lumora Social and the player menu take every text from the language files of every version. */
class SocialTextsTest {
    private static final Path SOURCES = Path.of("src", "main", "java", "dev", "lumora", "core");
    private static final Path CLIENT = Path.of("..", "lumora-social", "src", "main", "java", "dev", "lumora", "social");
    private static final Path SERVER = Path.of("..", "lumora-social-server", "src", "main", "resources", "lang", "de_de.json");
    private static final Pattern PLACEHOLDER = Pattern.compile("%(?:\\d\\$)?s");

    private static void find(Set<String> found, String prefix, Path file, String pattern) throws IOException {
        Matcher m = Pattern.compile(pattern).matcher(Files.readString(file));
        int before = found.size();
        while (m.find()) {
            found.add(prefix + m.group(1));
        }
        assertTrue(found.size() > before, "no texts found in " + file);
    }

    /** The words for a time span are no message of the server, but part of one. */
    private static String key(String code) {
        return (code.startsWith("duration.") ? "lumora.social." : "lumora.social.server.") + code;
    }

    private static List<String> placeholders(String text) {
        List<String> l = new ArrayList<>();
        Matcher m = PLACEHOLDER.matcher(text);
        while (m.find()) {
            l.add(m.group());
        }
        return l;
    }

    @Test
    void everyTextIsInTheLanguageFiles() throws IOException {
        Set<String> used = new TreeSet<>();
        String call = "(?:\\bt\\(|\\btext\\(|\\b(?:entry|lumora)\\(\"[a-z]+\",|platform, null,)\\s*\"([a-z_.]+)\"";
        for (String file : List.of("social/SocialUi.java", "social/LumoraSocial.java", "interaction/PlayerInteraction.java",
                "interaction/PlayerMenuView.java", "session/SessionServiceImpl.java")) {
            find(used, "lumora.social.", SOURCES.resolve(file), call);
        }
        try (var parts = Files.list(SOURCES.resolve("social"))) {
            for (Path file : parts.toList()) {
                Matcher m = Pattern.compile(call).matcher(Files.readString(file));
                while (m.find()) {
                    used.add("lumora.social." + m.group(1));
                }
            }
        }
        for (String file : List.of("SocialClient.java", "MojangSession.java", "e2ee/DeviceKeys.java")) {
            find(used, "lumora.social.client.", CLIENT.resolve(file), "\\bclient\\(\"([a-z_]+)\"");
        }
        for (String file : List.of("e2ee/Chats.java", "e2ee/ChatFiles.java")) {
            find(used, "lumora.social.client.", CLIENT.resolve(file), "\\bfailure\\(\"([a-z_]+)\"");
        }
        Map<String, String> server = LanguageFiles.read(SERVER);
        server.keySet().forEach(code -> used.add(key(code)));
        assertTrue(used.size() > 190, used.toString());

        List<Path> files = LanguageFiles.all();
        assertEquals(32, files.size(), "German and English of 16 Minecraft versions: " + files);
        for (Path file : files) {
            Map<String, String> texts = LanguageFiles.read(file);
            Map<String, String> german = LanguageFiles.read(file.resolveSibling("de_de.json"));
            for (String key : used) {
                String text = texts.get(key);
                assertNotNull(text, file + " misses " + key);
                assertFalse(text.isBlank(), file + ": " + key);
                List<String> values = placeholders(text);
                assertEquals(placeholders(german.get(key)).stream().sorted().toList(), values.stream().sorted().toList(), file + ": values of " + key);
                assertFalse(PLACEHOLDER.matcher(text).replaceAll("").contains("%"), file + ": " + key);
            }
            texts.keySet().stream().filter(k -> k.startsWith("lumora.social."))
                    .forEach(k -> assertTrue(used.contains(k), file + " has the unused " + k));
            // the German of the game and the plain text the server sends along are the same
            server.forEach((code, text) -> assertEquals(text.replaceAll("\\{\\d(?::(?:time|duration))?}", "%s"),
                    PLACEHOLDER.matcher(german.get(key(code))).replaceAll("%s"), code));
        }
    }

    @Test
    void codesOfTheServerAreShownInTheLanguageOfTheGame() {
        SocialText t = new SocialText("friend.already", List.of("Alex"), "Alex ist schon dein Freund.");
        assertEquals("Alex is already your friend.", new SocialTexts(LanguageFiles.translations("en_us")).text(t));
        assertEquals("Alex ist schon dein Freund.", new SocialTexts(LanguageFiles.translations("de_de")).text(t));
        SocialTexts texts = new SocialTexts(LanguageFiles.translations("en_us"));
        assertEquals("Neuer Fehler", texts.text(new SocialText("future.code", List.of(), "Neuer Fehler")), "unknown code: the text of the server");
        assertEquals("Connection reset", texts.text(new SocialText("", List.of(), "Connection reset")));
        assertEquals("100 % is already your friend.", texts.text(new SocialText("friend.already", List.of("100 %"), "")));
        assertEquals(" is already your friend.", texts.text(new SocialText("friend.already", List.of(), "x")), "a missing value");
        assertEquals("Not sent", texts.text(new SocialText("client.not_sent", List.of(), "client.not_sent")));
        String until = texts.text(new SocialText("account.muted_until", List.of("1798300000000"), ""));
        assertTrue(until.startsWith("You are muted until Dec ") && until.contains("2026"), until);
        assertEquals("This player declined your request. You can ask again in 45 min.",
                texts.text(new SocialText("friend.cooldown", List.of("2690000"), "")));
        assertEquals("This player declined your request. You can ask again in 24 h.",
                texts.text(new SocialText("friend.cooldown", List.of("86340000"), "")));
        assertEquals("You are muted until soon.", texts.text(new SocialText("account.muted_until", List.of("soon"), "")));
    }

    @Test
    void failuresTellTheReasonOfTheServer() {
        SocialTexts texts = new SocialTexts(LanguageFiles.translations("en_us"));
        SocialClient.SocialException e = new SocialClient.SocialException(new SocialText("msg.empty", List.of(), "Leere Nachricht"));
        assertEquals("Leere Nachricht", e.getMessage(), "the plain text");
        assertEquals("Empty message", texts.reason(e));
        assertEquals("Empty message", texts.reason(new CompletionException(e)));
        assertEquals("", texts.reason(new CompletionException(new TimeoutException())));
    }

    /** Drawing asks Minecraft once per text, and again after the language changed. */
    @Test
    void textsForDrawingAreKeptUntilTheLanguageChanges() {
        Translations[] now = {LanguageFiles.translations("en_us")};
        int[] asked = {0};
        SocialTexts texts = new SocialTexts(new Translations() {
            @Override
            public String translate(String key, Object... args) {
                asked[0]++;
                return now[0].translate(key, args);
            }

            @Override
            public boolean has(String key) {
                return now[0].has(key);
            }

            @Override
            public String language() {
                return now[0].language();
            }
        });
        SocialText full = new SocialText("party.full", List.of("8"), "");
        for (int frame = 0; frame < 3; frame++) {
            assertEquals(frame == 0, texts.frame());
            assertEquals("FRIENDS", texts.get("friends"));
            assertEquals("3 members", texts.get("members.many", "3"));
            assertEquals("The party is full (8).", texts.get(full));
        }
        assertEquals(3, asked[0]);
        now[0] = LanguageFiles.translations("de_de");
        assertTrue(texts.frame());
        assertEquals("FREUNDE", texts.get("friends"));
        assertEquals("3 Mitglieder", texts.get("members.many", "3"));
        assertEquals("Die Party ist voll (8).", texts.get(full));
        assertFalse(texts.frame());
    }
}
