package dev.lumora.core.extras;

import dev.lumora.api.input.Keys;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.chat.ChatApi;
import dev.lumora.core.chat.autotext.AutoText;
import dev.lumora.core.chat.autotext.AutoTexts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoText in the whole module: the window for a new one, its hotkey, the player menu and the switch. */
class AutoTextViewTest {
    @TempDir
    Path dir;
    private ChatFixture f;
    private AutoTexts texts;

    @BeforeEach
    void start() {
        f = new ChatFixture(dir);
        f.join("play.example.net");
        texts = f.chat.autoText().texts();
    }

    @AfterEach
    void stop() {
        f.close();
    }

    private AddonView open(AutoText a) {
        f.chat.autoText().edit(a);
        AddonView v = f.platform.screenStack.peek();
        assertNotNull(v);
        draw(v);
        return v;
    }

    private static FakeGraphics draw(AddonView v) {
        FakeGraphics g = new FakeGraphics();
        v.render(g, 480, 400, 0, 0);
        assertEquals(0, g.depth);
        return g;
    }

    private static void type(AddonView v, String s) {
        for (char c : s.toCharArray()) {
            v.charTyped(c);
        }
    }

    /** Window at x 80, 320 wide, its content from {@code top}: the hotkey field is 42 + 72 + 11 below. */
    private static void clickHotkey(AddonView v) {
        int height = 40 + 42 + 72 + 42 + 32 + 68 + 28;
        v.mouseClicked(200, (400 - height) / 2.0 + 40 + 42 + 72 + 15, 0);
    }

    @Test
    void aNewOneWithAHotkey() {
        AddonView v = open(null);
        type(v, "/spwn");
        v.keyPressed(Keys.LEFT, false, false);
        v.keyPressed(Keys.LEFT, false, false);
        type(v, "a");
        v.keyPressed(Keys.ENTER, false, false);
        assertEquals(0, texts.all().size(), "no hotkey yet");

        clickHotkey(v);
        f.platform.down.addAll(List.of(Keys.LEFT_CONTROL, Keys.G));
        v.keyPressed(Keys.LEFT_CONTROL, true, false);
        draw(v);
        v.keyPressed(Keys.G, true, false);
        v.charTyped('g');
        draw(v);
        f.platform.down.remove(Keys.G);
        draw(v);
        f.platform.down.clear();
        v.keyPressed(Keys.ENTER, false, false);
        assertEquals(1, texts.all().size());
        assertEquals("/spawn", texts.all().get(0).message());
        assertEquals(List.of(Keys.LEFT_CONTROL, Keys.G), texts.all().get(0).keys());
        assertNull(f.platform.screenStack.peek(), "closed");

        f.platform.acceptKeys = true;
        f.core.tick();
        f.platform.down.addAll(List.of(Keys.LEFT_CONTROL, Keys.G));
        f.core.tick();
        assertEquals(List.of("/spawn"), f.game.sent);
        f.platform.down.clear();
        f.core.tick();
        f.chat.autoText().on().set(false);
        f.platform.down.addAll(List.of(Keys.LEFT_CONTROL, Keys.G));
        f.core.tick();
        assertEquals(List.of("/spawn"), f.game.sent, "switched off: the hotkey is off too");
    }

    @Test
    void escapeStopsTheRecordingFirst() {
        AddonView v = open(null);
        clickHotkey(v);
        assertFalse(v.closeRequested());
        assertTrue(v.closeRequested());
    }

    @Test
    void anExistingOneKeepsItsPlace() {
        texts.put(new AutoText("t1", "Eins", "eins", true, null, true, ""));
        texts.put(new AutoText("t2", "Zwei", "zwei", true, null, true, ""));
        AddonView v = open(texts.all().get(0));
        assertTrue(draw(v).texts.contains("eins"));
        type(v, "!");
        v.keyPressed(Keys.ENTER, false, false);
        assertEquals(List.of("eins!", "zwei"), texts.all().stream().map(AutoText::message).toList());
    }

    @Test
    void theListAtTheChatInput() {
        texts.put(new AutoText("t1", "Spawn", "/spawn", false, List.of(Keys.G), true, ""));
        assertTrue(ChatApi.press("lumora-chat", "autotext"));
        assertTrue(ChatApi.panelOpen());
        f.chat.autoText().on().set(false);
        assertFalse(f.chat.autoText().on().get());
    }

    @Test
    void whatIsSentFitsTheServer() {
        f.game.commandLength = 1000;
        ChatModule.send(f.game, "  Hallo   Welt ");
        ChatModule.send(f.game, "x".repeat(300));
        ChatModule.send(f.game, "/give " + "x".repeat(300));
        ChatModule.send(f.game, "/say " + "x".repeat(300));
        assertFalse(ChatModule.send(f.game, " / "));
        assertEquals(List.of(10, 256, 306, 256), f.game.sent.stream().map(String::length).toList());
    }
}
