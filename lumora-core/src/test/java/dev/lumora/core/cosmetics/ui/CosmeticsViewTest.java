package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.cosmetics.CosmeticNames;
import dev.lumora.core.cosmetics.CosmeticOption;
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
            public void openSettings() {
            }
        });
    }

    private List<String> draw() {
        return draw(W, H).texts;
    }

    private FakeGraphics draw(int w, int h) {
        FakeGraphics g = new FakeGraphics();
        view.render(g, w, h, 0, 0);
        return g;
    }

    private CosmeticsState.Options options(String id) {
        return cosmetics.state().options(id);
    }

    /** From GUI scale 4 on a small window to a large one: nothing leaves the window, every setting can be reached. */
    @Test
    void everySettingIsReachableInEveryWindow() {
        for (int[] size : new int[][] {{320, 240}, {427, 240}, {480, 270}, {640, 360}, {960, 540}, {1920, 1080}}) {
            for (dev.lumora.core.cosmetics.CosmeticDefinition d : registry.cosmetics()) {
                view.customize = false;
                view.select(d);
                draw(size[0], size[1]);
                view.customize = true;
                FakeGraphics g = draw(size[0], size[1]);
                if (!d.customizable()) {
                    assertEquals(null, view.options.area(), d.id());
                    continue;
                }
                Set<CosmeticOption> seen = new TreeSet<>();
                for (int step = 0; step < 30; step++) {
                    for (int[] r : g.rects) {
                        assertTrue(r[0] >= 0 && r[2] <= size[0], d.id() + " " + size[0] + ": " + java.util.Arrays.toString(r));
                    }
                    for (CosmeticOption.Spec s : d.options()) {
                        if (view.options.sliderAt(s.option()) != null) {
                            seen.add(s.option());
                        }
                    }
                    int[] a = view.options.area();
                    assertTrue(a[3] >= 100, "room for the settings: " + a[3]);
                    view.mouseScrolled(a[0] + 1, a[1] + 1, -1);
                    g = draw(size[0], size[1]);
                }
                long sliders = d.options().stream().filter(s -> s.option().kind == CosmeticOption.Kind.SLIDER).count();
                assertEquals(sliders, seen.size(), d.id() + " at " + size[0] + "x" + size[1]);
            }
        }
    }

    /** A player name typed into the field counts with Enter or a click elsewhere; Escape leaves it as it was. */
    @Test
    void theNameOfAPlayerForTheSkin() {
        List<String> asked = new java.util.ArrayList<>();
        cosmetics.skins(name -> {
            asked.add(name);
            return new dev.lumora.social.PlayerSkins.Skin(dev.lumora.social.PlayerSkins.State.UNKNOWN, false, null);
        });
        view.select(registry.cosmetic("angel_mini_me"));
        view.customize = true;
        List<String> texts = draw();
        assertTrue(texts.contains("option.skin") && texts.contains("skin.own"), texts.toString());
        int[] f = view.options.skinField();
        assertTrue(view.mouseClicked(f[0] + 5, f[1] + 5, 0));
        for (char ch : "Net flix!HD".toCharArray()) {
            view.charTyped(ch);
        }
        draw();
        assertEquals(null, options("angel_mini_me").skin());
        assertEquals(List.of(), asked, "nobody is asked for half a name");
        assertTrue(view.keyPressed(dev.lumora.api.input.Keys.ENTER, false, false));
        assertEquals("NetflixHD", options("angel_mini_me").skin());
        texts = draw();
        assertTrue(texts.contains("NetflixHD") && texts.contains("skin.unknown"), texts.toString());
        // Escape
        view.mouseClicked(f[0] + 5, f[1] + 5, 0);
        view.keyPressed(dev.lumora.api.input.Keys.BACKSPACE, false, false);
        assertTrue(view.keyPressed(dev.lumora.api.input.Keys.ESCAPE, false, false));
        draw();
        assertEquals("NetflixHD", options("angel_mini_me").skin());
        // emptied, and a click beside it
        view.mouseClicked(f[0] + 5, f[1] + 5, 0);
        view.keyPressed(dev.lumora.api.input.Keys.BACKSPACE, true, false);
        view.mouseClicked(0, 0, 0);
        assertEquals(CosmeticsState.Options.DEFAULT, options("angel_mini_me"));
        assertTrue(draw().contains("skin.own"));
    }

    @Test
    void slidersDragScrollAndReset() {
        view.select(registry.cosmetic("top_hat"));
        assertTrue(draw().contains("option.customize"));
        view.customize = true;
        List<String> texts = draw();
        assertTrue(texts.indexOf("option.height") < texts.indexOf("option.side") && texts.contains("option.color") && texts.contains("option.done"), texts.toString());
        assertFalse(texts.contains("option.speed"), "not animated");
        int[] s = view.options.sliderAt(CosmeticOption.HEIGHT);
        // drag to the right end: as high as it goes
        assertTrue(view.mouseClicked(s[0] + s[2] / 2.0 + 20, s[1], 0));
        assertTrue(options("top_hat").y() > 0);
        assertTrue(view.mouseDragged(s[0] + s[2] + 50, s[1] + 40, 0));
        assertEquals(CosmeticsState.MAX_OFFSET, options("top_hat").y());
        assertTrue(view.mouseReleased(0, 0, 0));
        assertTrue(draw().contains("+8 px"));
        assertTrue(cosmetics.previewSet().contains("top_hat"));
        // the wheel moves it by one step, a right click takes it back
        view.mouseScrolled(s[0] + 5, s[1], -1);
        assertEquals(7.5f, options("top_hat").y());
        view.mouseClicked(s[0] + 5, s[1], 1);
        assertEquals(CosmeticsState.Options.DEFAULT, options("top_hat"));
        // forward is a smaller z
        int[] f = view.options.sliderAt(CosmeticOption.DEPTH);
        view.mouseClicked(f[0] + f[2] - 1, f[1], 0);
        view.mouseReleased(0, 0, 0);
        assertEquals(-CosmeticsState.MAX_OFFSET, options("top_hat").z());
        int[] z = view.options.sliderAt(CosmeticOption.SIZE);
        view.mouseClicked(z[0], z[1], 0);
        view.mouseReleased(0, 0, 0);
        assertEquals(50, options("top_hat").scale());
        // reset all: the wide button at the bottom of the panel
        int[] a = view.options.area();
        draw();
        view.mouseClicked(a[0] + a[2] / 2.0, a[1] + a[3] + 10, 0);
        assertEquals(CosmeticsState.Options.DEFAULT, options("top_hat"));
        // Escape closes the settings, then the menu
        assertFalse(view.closeRequested());
        assertFalse(view.customize);
        draw();
        assertTrue(view.closeRequested());
    }

    @Test
    void colourPicker() {
        view.select(registry.cosmetic("sunglasses"));
        view.customize = true;
        draw();
        ColorPicker p = view.options.picker();
        for (int y = view.options.area()[1]; y < view.options.area()[1] + view.options.area()[3] && !p.open(); y += 5) {
            draw();
            view.mouseClicked(view.options.area()[0] + 9, y, 0);
            view.mouseReleased(0, 0, 0);
        }
        assertTrue(p.open(), "opened by a click on its row");
        cosmetics.state().setOptions("sunglasses", null);
        draw();
        // the top right corner of the square is the pure hue
        view.mouseClicked(p.x + 6 + 91, p.y + 6, 0);
        int picked = options("sunglasses").color();
        assertEquals(255, Math.max(picked >> 16 & 255, Math.max(picked >> 8 & 255, picked & 255)), Integer.toHexString(picked));
        view.mouseDragged(p.x + 6, p.y + 6 + 63, 0);
        assertEquals(0xFF000000, options("sunglasses").color(), "bottom: black, which is a colour too");
        view.mouseReleased(0, 0, 0);
        // hex by keyboard, not into the search
        for (int i = 0; i < 7; i++) {
            view.keyPressed(dev.lumora.api.input.Keys.BACKSPACE, false, false);
        }
        for (char c : "ff80x00".toCharArray()) {
            view.charTyped(c);
        }
        assertEquals(0xFFFF8000, options("sunglasses").color());
        assertTrue(draw().contains("#FF8000"));
        // back to the original colours, then a click beside it closes it
        view.mouseClicked(p.x + 100, p.y + ColorPicker.H - 12, 0);
        assertEquals(0, options("sunglasses").color());
        view.mouseClicked(p.x - 3, p.y, 0);
        assertFalse(p.open());
    }

    /** Changing something shows it on the player, also when it was taken out of the preview before. */
    @Test
    void aChangeShowsTheCosmetic() {
        view.select(registry.cosmetic("halo"));
        view.select(registry.cosmetic("halo"));
        assertFalse(cosmetics.previewSet().contains("halo"));
        view.customize = true;
        draw();
        int[] s = view.options.sliderAt(CosmeticOption.HEIGHT);
        view.mouseScrolled(s[0] + 5, s[1], 1);
        assertTrue(cosmetics.previewSet().contains("halo"));
        assertFalse(cosmetics.state().isEquipped("halo"), "only tried");
        assertEquals(0.5f, options("halo").y());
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
        CosmeticSlot[] places = CosmeticSlot.values();
        List<String> bottom = draw();
        assertTrue(bottom.contains("slot." + places[places.length - 1].id()), "the last place at the end");
        assertFalse(bottom.stream().anyMatch(t -> t.startsWith("slot.emotes")), "emotes have their own menu");
    }

    /** The animated names stand under their two headings, other lists have none. */
    @Test
    void nameTagsHaveHeadings() {
        draw(); // the search field takes letters once it is there
        "fx_".chars().forEach(ch -> view.charTyped((char) ch));
        assertEquals(dev.lumora.core.cosmetics.NameFx.Effect.values().length, view.visible().size());
        List<String> texts = draw();
        assertTrue(texts.contains("names.effect") && !texts.contains("names.style"), "the effects come first");
        for (int i = 0; i < 40; i++) {
            view.mouseScrolled(250, 200, -1);
            texts.addAll(draw());
        }
        assertTrue(texts.contains("names.style"));
        assertTrue(texts.stream().anyMatch(t -> t.startsWith("item.fx_dec")), "the last card can be reached");
        "\b\b\b".chars().forEach(ch -> view.keyPressed(dev.lumora.api.input.Keys.BACKSPACE, false, false));
        "puppy".chars().forEach(ch -> view.charTyped((char) ch));
        assertFalse(draw().stream().anyMatch(t -> t.startsWith("names.")));
    }

    /** A season lists only what belongs to it, sorted into the categories; "All" shows everything again. */
    @Test
    void seasonsHaveTheirOwnList() {
        int all = view.visible().size();
        assertFalse(draw().contains("category.headwear"));
        view.mouseClicked(40, 198, 0); // season.new_year
        List<dev.lumora.core.cosmetics.CosmeticDefinition> list = view.visible();
        assertTrue(list.size() >= 19 && list.size() < all, "New Year: " + list.size());
        assertTrue(list.stream().allMatch(d -> d.season() == dev.lumora.core.cosmetics.Season.NEW_YEAR));
        for (int i = 1; i < list.size(); i++) {
            assertTrue(list.get(i - 1).category().compareTo(list.get(i).category()) <= 0, "by category");
        }
        assertTrue(draw().contains("category.headwear"), "a heading above the cards (too long for the sidebar here)");
        draw();
        view.mouseClicked(40, 138, 0); // category.pets
        assertTrue(view.visible().stream().allMatch(d -> d.category() == dev.lumora.core.cosmetics.CosmeticCategory.PETS));
        assertTrue(view.visible().stream().anyMatch(d -> d.season() == null), "the season no longer counts");
        draw();
        view.mouseClicked(40, 48, 0); // category.all
        assertEquals(all, view.visible().size());
    }

    @Test
    void rightClickOnAPlaceTakesItOffAndThePreviewShowsTheName(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        for (String[] own : new String[][] {{"heart", "{\"symbol\": \"\u2665\"}"}, {"legend", "{\"title\": \"T\"}"}}) {
            java.nio.file.Files.writeString(java.nio.file.Files.createDirectories(dir.resolve("cosmetics/" + own[0])).resolve("cosmetic.json"), own[1]);
        }
        registry.loadCustom(dir);
        cosmetics.equip(registry.cosmetic("sneakers"));
        cosmetics.equip(registry.cosmetic("custom:heart"));
        cosmetics.equip(registry.cosmetic("custom:legend"));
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
        assertEquals(Set.of("custom:heart", "custom:legend"), cosmetics.previewSet(), "only what was clicked comes off");
    }
}
