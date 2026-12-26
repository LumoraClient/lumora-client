package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.cosmetics.CosmeticRegistry;
import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.CosmeticsState;
import dev.lumora.core.cosmetics.EmoteDefinition;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The emote menu, separate from the cosmetics menu, and the emote wheel with its pages. */
class EmotesViewTest {
    private static final int W = 640;
    private static final int H = 360;

    private final CosmeticRegistry registry = new CosmeticRegistry(null);
    private final Cosmetics cosmetics;
    private final List<AddonView> shown = new ArrayList<>();
    private int closed;
    private final UiHost host = new UiHost() {
        @Override
        public String tr(String key, Object... args) {
            return key.replace("lumora.cosmetics.", "");
        }

        @Override
        public String clipboard() {
            return "";
        }

        @Override
        public void close(AddonView v) {
            closed++;
        }

        @Override
        public void show(AddonView v) {
            shown.add(v);
        }

        @Override
        public boolean drawPreview(HudGraphics g, int x, int y, int w, int h, float yaw, float pitch, float zoom) {
            return true;
        }

        @Override
        public boolean inWorld() {
            return true;
        }

        @Override
        public void openSettings() {
        }
    };

    EmotesViewTest() {
        registry.loadBuiltIn();
        cosmetics = new Cosmetics(registry, new CosmeticsState(null));
    }

    private void own(int emotes) {
        cosmetics.state().arrangeWheel(registry.emotes().stream().limit(emotes).map(EmoteDefinition::id).toList());
    }

    private static List<String> draw(AddonView v, int mx, int my) {
        FakeGraphics g = new FakeGraphics();
        v.render(g, W, H, mx, my);
        return g.texts;
    }

    /** No click anywhere in one menu leads to the other one, and neither names the other. */
    @Test
    void cosmeticsAndEmotesAreSeparateMenus() {
        own(8);
        CosmeticsView worn = new CosmeticsView(cosmetics, host);
        List<String> texts = draw(worn, 0, 0);
        assertTrue(texts.contains("title"));
        assertFalse(texts.stream().anyMatch(t -> t.contains("emote")), texts.toString());
        for (int y = 2; y < H; y += 5) {
            for (int x = 2; x < W; x += 7) {
                worn.mouseClicked(x, y, 0);
                worn.mouseReleased(x, y, 0);
                draw(worn, x, y);
            }
        }
        assertEquals(List.of(), shown);
        EmotesView emotes = new EmotesView(cosmetics, host);
        texts = draw(emotes, 0, 0);
        assertTrue(texts.contains("title_emotes"));
        assertFalse(texts.contains("title"));
        for (int y = 2; y < H; y += 5) {
            for (int x = 2; x < W; x += 7) {
                emotes.mouseClicked(x, y, 0);
                emotes.mouseReleased(x, y, 0);
                draw(emotes, x, y);
            }
        }
        assertFalse(shown.isEmpty(), "the wheel editor");
        assertTrue(shown.stream().allMatch(v -> v instanceof EmoteWheelView), shown.toString());
    }

    @Test
    void theWheelTurnsAsManyPagesAsNeeded() {
        own(8);
        EmoteWheelView wheel = new EmoteWheelView(cosmetics, host);
        assertFalse(draw(wheel, 0, 0).contains("wheel.empty"));
        for (int i = 0; i < 5; i++) {
            wheel.mouseScrolled(0, 0, -1);
        }
        // page 2 of 2: two emotes, four free slots that do nothing
        assertEquals(4, draw(wheel, 0, 0).stream().filter("wheel.empty"::equals).count());
        wheel.keyPressed(Keys.NUM_0 + 3, false, false);
        wheel.keyPressed(Keys.NUM_0 + 7, false, false);
        assertEquals(0, closed);
        assertNull(cosmetics.currentEmote());
        wheel.keyPressed(Keys.NUM_0 + 2, false, false);
        assertEquals(1, closed);
        assertEquals(registry.emotes().get(7), cosmetics.currentEmote());
        assertEquals(List.of(), shown);
        own(6);
        assertFalse(draw(new EmoteWheelView(cosmetics, host), 0, 0).contains("wheel.next"), "one page has no page buttons");
    }
}
