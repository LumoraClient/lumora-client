package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.cosmetics.CosmeticRegistry;
import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.CosmeticsState;
import dev.lumora.core.cosmetics.EmoteDefinition;
import dev.lumora.core.cosmetics.EmoteDuration;
import dev.lumora.core.cosmetics.EmoteType;
import dev.lumora.core.cosmetics.Season;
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
    private int joinKey = Keys.B;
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

        @Override
        public String joinKey() {
            return "key" + joinKey;
        }

        @Override
        public String bindJoinKey(int key) {
            if (key == Keys.V) {
                return "Voice";
            }
            joinKey = key;
            return null;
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

    /** Clicks below the filters, row by row, until something happened. */
    private static boolean click(AddonView v, int button, java.util.function.BooleanSupplier done) {
        for (int y = 80; y < H; y += 5) {
            for (int x = 200; x < W - 20; x += 9) {
                draw(v, x, y);
                v.mouseClicked(x, y, button);
                v.mouseReleased(x, y, button);
                if (done.getAsBoolean()) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    void typesAndDurationsSortAndFilter() {
        EmotesView v = new EmotesView(cosmetics, host);
        List<EmoteDefinition> all = v.visible();
        assertEquals(registry.emotes().size(), all.size());
        for (int i = 1; i < all.size(); i++) {
            EmoteDefinition a = all.get(i - 1);
            EmoteDefinition b = all.get(i);
            int order = a.type() != b.type() ? a.type().compareTo(b.type()) : a.duration() != b.duration() ? a.duration().compareTo(b.duration())
                    : EmotesView.name(host, a).compareTo(EmotesView.name(host, b));
            assertTrue(order < 0, a.id() + " before " + b.id());
        }
        int found = 0;
        for (EmoteType t : EmoteType.values()) {
            draw(v, 0, 0);
            v.mouseClicked(30, 12 + 28 + 17 + 21 + 17 * t.ordinal() + 7, 0); // on the left
            assertTrue(v.visible().stream().allMatch(e -> e.type() == t) && !v.visible().isEmpty(), t.name());
            int ofType = v.visible().size();
            int sum = 0;
            for (EmoteDuration d : EmoteDuration.values()) {
                int x = 12 + 6 + 102 + 6 + 10 + d.ordinal() * 200; // under the search
                draw(v, 0, 0);
                v.mouseClicked(x, 12 + 28 + 19 + 7, 0);
                assertTrue(v.visible().stream().allMatch(e -> e.type() == t && e.duration() == d), t + " " + d);
                sum += v.visible().size();
                draw(v, 0, 0);
                v.mouseClicked(x, 12 + 28 + 19 + 7, 0);
            }
            assertEquals(ofType, sum);
            found += sum;
        }
        assertEquals(all.size(), found, "every emote has exactly one type and duration");
        assertEquals(List.of("fist_bump", "high_five", "hug", "rock_paper_scissors"), v.visible().stream().map(EmoteDefinition::id).toList());
    }

    /** Every line of the sidebar can be reached in a small window, too; a season lists only its own emotes. */
    @Test
    void typesAndSeasonsFitIntoASmallWindow() {
        EmotesView v = new EmotesView(cosmetics, host);
        java.util.Set<Season> seasons = java.util.EnumSet.noneOf(Season.class);
        java.util.Set<EmoteType> types = java.util.EnumSet.noneOf(EmoteType.class);
        for (int step = 0; step < 8; step++) {
            for (int y = 34; y < 150; y += 6) {
                v.render(new FakeGraphics(), 427, 240, 0, 0);
                v.mouseClicked(30, y, 0);
                List<EmoteDefinition> list = v.visible();
                if (!list.isEmpty() && list.get(0).season() != null && list.stream().allMatch(e -> e.season() == list.get(0).season())) {
                    seasons.add(list.get(0).season());
                } else if (!list.isEmpty() && list.stream().allMatch(e -> e.type() == list.get(0).type())) {
                    types.add(list.get(0).type());
                }
            }
            v.mouseScrolled(30, 60, -1);
        }
        for (Season s : Season.values()) {
            assertEquals(registry.emotes().stream().anyMatch(e -> e.season() == s), seasons.contains(s), s.name());
        }
        assertEquals(EmoteType.values().length, types.size());
    }

    /** The key to join others is chosen in the menu itself; the letter does not end up in the search. */
    @Test
    void theJoinKeyCanBeChosenFreely() {
        EmotesView v = new EmotesView(cosmetics, host);
        assertTrue(draw(v, 0, 0).contains("key" + Keys.B));
        int y = H - 12 - 6 - 40 - 4 - 10;
        v.mouseClicked(40, y, 0);
        assertTrue(draw(v, 0, 0).contains("join.press"));
        assertTrue(v.keyPressed(Keys.G, false, false));
        v.charTyped('g');
        assertEquals(Keys.G, joinKey);
        assertEquals(registry.emotes().size(), v.visible().size());
        draw(v, 0, 0);
        v.charTyped('w');
        assertTrue(v.visible().size() < registry.emotes().size(), "typing searches again");
        v.mouseClicked(40, y, 0);
        v.keyPressed(Keys.V, false, false);
        assertEquals(Keys.G, joinKey, "used by something else");
        assertTrue(draw(v, 0, 0).contains("join.taken"));
        v.mouseClicked(40, y, 0);
        assertTrue(v.keyPressed(Keys.ESCAPE, false, false), "only ends choosing");
        assertEquals(Keys.G, joinKey);
        assertFalse(v.keyPressed(Keys.ESCAPE, false, false));
        draw(v, 0, 0);
        v.mouseClicked(40, y, 0);
        v.keyPressed(Keys.DELETE, false, false);
        assertEquals(Keys.UNBOUND, joinKey);
    }

    @Test
    void theInfoPanelNamesTheTypeAndTapsTheBeat() {
        assertEquals("emote_type.synced · emote_duration.one_take", EmotesView.type(host, registry.emote("high_five")));
        assertEquals("emote_type.travel · emote_duration.infinity", EmotesView.type(host, registry.emote("fist_pump")));
        EmotesView v = new EmotesView(cosmetics, host);
        assertFalse(draw(v, 0, 0).contains("beat.tap"));
        "groove".chars().forEach(ch -> v.charTyped((char) ch));
        assertTrue(click(v, 0, () -> draw(v, 0, 0).contains("beat.tap")), "a dance is chosen");
        assertTrue(click(v, 0, () -> cosmetics.beat().counting(Cosmetics.now()) == 1));
        assertTrue(draw(v, 0, 0).contains("beat.taps"));
        cosmetics.beat().play(120, 0);
        assertTrue(draw(v, 0, 0).contains("beat.running"));
        assertTrue(click(v, 1, () -> !cosmetics.beat().running()), "a right click ends it");
    }

    /** The button at the bottom right of a card plays its emote and ends it again; the rest of the card only shows it. */
    @Test
    void theButtonOnACardPlaysIt() {
        EmotesView v = new EmotesView(cosmetics, host);
        "robot".chars().forEach(ch -> {
            draw(v, 0, 0);
            v.charTyped((char) ch);
        });
        assertEquals(List.of("robot"), v.visible().stream().map(EmoteDefinition::id).toList());
        // the list begins under the filters with a heading
        int x = 12 + 6 + 102 + 6;
        int y = 12 + 28 + 19 + 18;
        draw(v, 0, 0);
        v.mouseClicked(x + 20, y + 30, 0);
        assertEquals("robot", cosmetics.previewEmote().id());
        assertNull(cosmetics.currentEmote(), "only looked at");
        int[] at = null;
        for (int cy = y; cy < H - 70 && at == null; cy += 3) {
            for (int cx = x; cx < W - 190 && at == null; cx += 5) {
                draw(v, cx, cy);
                v.mouseClicked(cx, cy, 0);
                at = cosmetics.currentEmote() == null ? null : new int[] {cx, cy};
            }
        }
        assertTrue(at != null, "a button");
        assertEquals("robot", cosmetics.currentEmote().id());
        assertEquals(1, closed, "to be seen in the world");
        draw(v, 0, 0);
        v.mouseClicked(at[0], at[1], 0);
        assertNull(cosmetics.currentEmote());
        assertEquals(1, closed);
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
