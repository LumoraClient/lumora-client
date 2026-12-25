package dev.lumora.core.chat.autotext;

import dev.lumora.api.input.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutoTextsTest {
    @TempDir
    Path dir;
    private Path file;
    private final Set<Integer> down = new HashSet<>();
    private final List<String> log = new ArrayList<>();
    private boolean playing = true;
    private String server = "";
    private String player = "";
    private AutoTexts texts;

    private final AutoTexts.Host host = new AutoTexts.Host() {
        @Override public boolean keyDown(int key) { return down.contains(key); }
        @Override public boolean acceptsKeys() { return playing; }
        @Override public String server() { return server; }
        @Override public String playerInFront() { return player; }
        @Override public void send(String text) { log.add("send " + text); }
        @Override public void type(String text) { log.add("type " + text); }
        @Override public void noPlayer(AutoText text) { log.add("nobody"); }
    };

    @BeforeEach
    void create() {
        file = dir.resolve("lumora").resolve("autotext.json");
        texts = new AutoTexts(host, file, log::add);
    }

    private static AutoText key(String id, String message, Integer... keys) {
        return new AutoText(id, "", message, false, List.of(keys), true, "");
    }

    private List<String> press(Integer... keys) {
        log.clear();
        down.addAll(List.of(keys));
        texts.tick();
        texts.tick();
        down.clear();
        texts.tick();
        return List.copyOf(log);
    }

    @Test
    void oneKeyPressSendsOnce() {
        texts.put(key("a", "/gamemode creative", Keys.KP_0 + 1));
        texts.put(key("b", "Hallo Freund", Keys.K));
        assertEquals(List.of("send /gamemode creative"), press(Keys.KP_0 + 1));
        assertEquals(List.of("send Hallo Freund"), press(Keys.K));
        assertEquals(List.of("send Hallo Freund"), press(Keys.K), "again after letting go");
        assertEquals(List.of(), press(Keys.J));
    }

    @Test
    void aKeyTypedInTheChatDoesNotFireWhenItCloses() {
        texts.put(key("a", "Hallo", Keys.K));
        playing = false;
        down.add(Keys.K);
        texts.tick();
        playing = true;
        texts.tick();
        assertEquals(List.of(), log);
        down.clear();
        texts.tick();
        assertEquals(List.of("send Hallo"), press(Keys.K));
    }

    @Test
    void theKeysJustRecordedDoNotFire() {
        down.add(Keys.K);
        texts.put(key("a", "Hallo", Keys.K));
        texts.tick();
        assertEquals(List.of(), log);
    }

    @Test
    void moreKeysWinOverOne() {
        texts.put(key("a", "kurz", Keys.G));
        texts.put(key("b", "lang", Keys.G, Keys.LEFT_CONTROL));
        assertEquals(List.of("send lang"), press(Keys.LEFT_CONTROL, Keys.G));
        assertEquals(List.of("send kurz"), press(Keys.G));
        assertEquals(List.of(), press(Keys.F1 + 2, Keys.G), "F3 + G belongs to Minecraft");
        assertEquals(List.of(Keys.LEFT_CONTROL, Keys.G), texts.all().get(1).keys(), "Ctrl first");
    }

    @Test
    void onlyOnItsServer() {
        texts.put(new AutoText("a", "", "/hub", false, List.of(Keys.H), true, "Example.net"));
        assertEquals(List.of(), press(Keys.H), "singleplayer");
        for (String s : List.of("example.net", "play.example.net:25570", "EXAMPLE.net:25565")) {
            server = s;
            assertEquals(List.of("send /hub"), press(Keys.H), s);
        }
        for (String s : List.of("myexample.net", "example.net.evil.org", "other.net")) {
            server = s;
            assertEquals(List.of(), press(Keys.H), s);
        }
        AutoText port = new AutoText("b", "", "x", true, null, true, "example.net:25570");
        assertTrue(port.worksOn("example.net:25570"));
        assertFalse(port.worksOn("example.net"));
    }

    @Test
    void theNameOfThePlayer() {
        texts.put(key("a", "/msg {name} Hallo {name}", Keys.K));
        assertEquals(List.of("nobody"), press(Keys.K));
        player = "Alex";
        assertEquals(List.of("send /msg Alex Hallo Alex"), press(Keys.K));
        log.clear();
        texts.run(texts.all().get(0), "Steve");
        texts.run(texts.all().get(0), "Click me!");
        assertEquals(List.of("send /msg Steve Hallo Steve", "nobody"), log);
    }

    @Test
    void onlyIntoTheChatField() {
        texts.put(new AutoText("a", "", "/msg ", false, List.of(Keys.K), false, ""));
        assertEquals(List.of("type /msg"), press(Keys.K));
    }

    @Test
    void savedAndRead() throws Exception {
        AutoText a = new AutoText("t1", "Spawn", "/spawn", false, List.of(Keys.G, Keys.LEFT_ALT), true, "example.net");
        AutoText b = new AutoText("t2", "", "Hallo {name} ü😀", true, List.of(Keys.G), false, "");
        texts.put(a);
        texts.put(b);
        assertEquals(List.of(a, b), new AutoTexts(host, file, log::add).all());
        assertEquals(List.of(), b.keys(), "no hotkey with the menu");
        assertEquals("t3", texts.newId());
        texts.put(new AutoText("t1", "Neu", "/spawn", true, null, true, ""));
        texts.remove("t2");
        assertEquals(List.of("Neu"), new AutoTexts(host, file, log::add).all().stream().map(AutoText::title).toList());
        assertEquals("t2", texts.newId());

        Files.writeString(file, "{\"texts\":[{\"id\":\"x\",\"message\":\"ok\",\"menu\":true},{\"id\":\"y\"},5,{\"id\":\"x\",\"message\":\"doppelt\",\"menu\":true}]}");
        assertEquals(List.of("ok"), new AutoTexts(host, file, log::add).all().stream().map(AutoText::title).toList(), "broken ones are left out");
        Files.writeString(file, "{\"texts\":");
        assertEquals(List.of(), new AutoTexts(host, file, log::add).all());
        try (var s = Files.list(file.getParent())) {
            assertTrue(s.anyMatch(p -> p.getFileName().toString().contains("corrupt")), "kept as a backup");
        }
    }

    @Test
    void complete() {
        assertFalse(key("a", "  ", Keys.K).complete());
        assertFalse(key("a", "/", Keys.K).complete());
        assertFalse(key("a", "x").complete());
        assertFalse(key("a", "x", Keys.ESCAPE).complete(), "Escape cannot be a hotkey");
        assertTrue(new AutoText("a", null, "x", true, null, true, null).complete());
    }
}
