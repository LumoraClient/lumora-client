package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.cosmetics.CosmeticNames;
import dev.lumora.core.cosmetics.CosmeticRegistry;
import dev.lumora.core.cosmetics.CosmeticSlot;
import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.CosmeticsState;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CosmeticsViewTest {
    private static final int W = 640;
    private static final int H = 360;

    private final CosmeticRegistry registry = new CosmeticRegistry(null);
    private final Cosmetics cosmetics;
    private final CosmeticsView view;

    CosmeticsViewTest() {
        registry.loadBuiltIn();
        cosmetics = new Cosmetics(registry, new CosmeticsState(null));
        CosmeticNames names = new CosmeticNames(cosmetics, k -> "T");
        view = new CosmeticsView(cosmetics, new UiHost() {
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
            }

            @Override
            public void show(AddonView v) {
            }

            @Override
            public boolean drawPreview(HudGraphics g, int x, int y, int w, int h, float yaw, float pitch, float zoom) {
                return true;
            }

            @Override
            public CosmeticNames.Look previewName() {
                return names.look(cosmetics.previewWorn());
            }

            @Override
            public boolean inWorld() {
                return true;
            }

            @Override
            public int wheelSlots() {
                return 6;
            }

            @Override
            public void openSettings() {
            }
        });
    }

    private List<String> draw() {
        FakeGraphics g = new FakeGraphics();
        view.render(g, W, H, 0, 0);
        return g.texts;
    }

    /** Scrolled through, the sidebar shows every place; clicking each one lists only what fits there. */
    @Test
    void everyPlaceIsReachableAndFilters() {
        Set<String> clicked = new TreeSet<>();
        for (int step = 0; step < 40; step++) {
            for (int y = 40; y < H - 15; y += 6) {
                draw();
                int before = view.visible().size();
                view.mouseClicked(40, y, 0);
                List<dev.lumora.core.cosmetics.CosmeticDefinition> list = view.visible();
                Set<String> slots = new TreeSet<>();
                list.forEach(d -> slots.add(d.slot()));
                if (list.size() != before && slots.size() == 1) {
                    clicked.addAll(slots);
                }
                draw();
                view.mouseClicked(40, y, 0); // the same row again: filter off
            }
            draw();
            view.mouseScrolled(40, 100, -1);
        }
        for (CosmeticSlot s : CosmeticSlot.values()) {
            assertTrue(clicked.contains(s.id()), "place not reachable: " + s);
        }
        assertTrue(draw().contains("slot.emotes ›"), "emotes at the end of the places");
    }

    @Test
    void rightClickOnAPlaceTakesItOffAndThePreviewShowsTheName() {
        cosmetics.equip(registry.cosmetic("sneakers"));
        cosmetics.equip(registry.cosmetic("tag_heart"));
        cosmetics.equip(registry.cosmetic("title_legend"));
        cosmetics.setPreview(cosmetics.state().equipped());
        List<String> texts = draw();
        assertTrue(texts.contains("\u2665") && texts.contains("T"), texts.toString());
        for (int step = 0; step < 40 && cosmetics.state().isEquipped("sneakers"); step++) {
            for (int y = 40; y < H - 15; y += 6) {
                draw();
                view.mouseClicked(40, y, 1);
            }
            view.mouseScrolled(40, 100, -1);
        }
        assertFalse(cosmetics.state().isEquipped("sneakers"));
        assertEquals(Set.of("tag_heart", "title_legend"), cosmetics.previewSet(), "only what was clicked comes off");
    }
}
