package dev.lumora.core.cosmetics.ui;

import dev.lumora.core.FakeGraphics;
import dev.lumora.core.cosmetics.CosmeticDefinition;
import dev.lumora.core.cosmetics.CosmeticRegistry;
import dev.lumora.core.cosmetics.CosmeticsState;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CardPicturesTest {
    private final CosmeticRegistry registry = new CosmeticRegistry(null);
    private final List<String> uploads = new ArrayList<>();
    private final Queue<Runnable> work = new ArrayDeque<>();
    private int scale = 2;
    private boolean supported = true;
    private final CardPictures pictures;

    CardPicturesTest() {
        registry.loadBuiltIn();
        pictures = new CardPictures(registry, (path, w, h, argb) -> {
            assertEquals(w * h, argb.length);
            uploads.add(path + " " + w + "x" + h);
            return supported;
        }, work::add, () -> scale);
    }

    private List<String> frame(CosmeticsState.Options o, String... ids) {
        FakeGraphics g = new FakeGraphics();
        pictures.begin();
        for (String id : ids) {
            pictures.draw(g, registry.cosmetic(id), o, 0, 0, 30, 20);
        }
        return g.textures;
    }

    private void finish() {
        while (!work.isEmpty()) {
            work.remove().run();
        }
    }

    @Test
    void madeOnceAndKeptUntilItLooksDifferent() {
        CosmeticsState.Options o = CosmeticsState.Options.DEFAULT;
        assertEquals(List.of(), frame(o, "crown"));
        frame(o, "crown");
        assertEquals(1, work.size(), "asked for once");
        finish();
        assertEquals(List.of("lumora:cosmetics/card/crown"), frame(o, "crown"));
        frame(o.withSpeed(50), "crown");
        assertEquals(List.of("cosmetics/card/crown 60x40"), uploads);
        assertTrue(work.isEmpty(), "how fast it moves is not to be seen");
        // the old one stays until the new one is there
        assertEquals(1, frame(o.withColor(0xFFFF0000), "crown").size());
        finish();
        frame(o.withColor(0xFFFF0000), "crown");
        scale = 3;
        frame(o.withColor(0xFFFF0000), "crown");
        finish();
        frame(o.withColor(0xFFFF0000), "crown");
        assertEquals(List.of("cosmetics/card/crown 60x40", "cosmetics/card/crown 60x40", "cosmetics/card/crown 90x60"), uploads);
    }

    /** Emotes have pictures of their own, also one with the id of a cosmetic. */
    @Test
    void emotesToo() {
        for (int i = 0; i < 3; i++) {
            pictures.begin();
            assertTrue(pictures.draw(new FakeGraphics(), registry.emote("wave"), 0, 0, 30, 20));
            finish();
        }
        assertEquals(List.of("cosmetics/card/emote/wave 60x40"), uploads);
    }

    @Test
    void onlyAFewUploadsPerFrame() {
        String[] ids = registry.cosmetics().stream().filter(d -> d.model() != null).limit(10).map(CosmeticDefinition::id).toArray(String[]::new);
        frame(CosmeticsState.Options.DEFAULT, ids);
        finish();
        int before = 0;
        for (int i = 0; i < 3; i++) {
            frame(CosmeticsState.Options.DEFAULT, ids);
            assertTrue(uploads.size() - before <= 4, "uploads: " + uploads);
            before = uploads.size();
        }
        assertEquals(10, uploads.size());
    }

    /** Without runtime textures the card says so, and nothing is computed in vain. */
    @Test
    void versionsWithoutTextures() {
        supported = false;
        frame(CosmeticsState.Options.DEFAULT, "crown");
        finish();
        frame(CosmeticsState.Options.DEFAULT, "crown");
        assertFalse(pictures.draw(new FakeGraphics(), registry.cosmetic("halo"), CosmeticsState.Options.DEFAULT, 0, 0, 30, 20));
        assertTrue(work.isEmpty());
        assertEquals(1, uploads.size());
    }
}
