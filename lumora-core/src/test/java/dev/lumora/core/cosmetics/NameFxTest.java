package dev.lumora.core.cosmetics;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NameFxTest {
    private static NameFx.Line line(String text, String name) {
        NameFx.LineBuilder b = new NameFx.LineBuilder();
        text.codePoints().forEach(cp -> b.add(new String(Character.toChars(cp)), 0xAA0000, 6));
        return b.build(name);
    }

    private static NameFx.Style style(NameFx.Effect e) {
        return NameFx.Style.of(e, "mint", CosmeticsState.Options.DEFAULT);
    }

    private record Glyph(String glyph, int index, float x, float y, int argb, int layer) {
    }

    private static List<Glyph> draw(NameFx.Line line, NameFx.Style s, double time) {
        List<Glyph> out = new ArrayList<>();
        NameFx.draw(line, s, time, (g, i, x, y, argb, layer) -> out.add(new Glyph(g, i, x, y, argb, layer)));
        return out;
    }

    /** Every effect changes over time (the plain gradient does not), stays near the name and hands out sane values. */
    @Test
    void everyEffectMovesAndStaysAtTheName() {
        NameFx.Line line = line("BetterLazy", "BetterLazy");
        for (NameFx.Effect e : NameFx.Effect.values()) {
            assertEquals(e, NameFx.Effect.of(e.id()));
            java.util.Set<List<Glyph>> looks = new java.util.HashSet<>();
            for (int f = 0; f < 600; f++) {
                List<Glyph> glyphs = draw(line, style(e), 100 + f / 30.0);
                looks.add(glyphs);
                for (Glyph g : glyphs) {
                    assertTrue(g.x > -24 && g.x < line.width() + 24, e + " x " + g.x);
                    assertTrue(g.y > -26 && g.y < 26, e + " y " + g.y);
                    assertTrue(g.index >= -1 && g.index < line.length(), e + " index");
                    assertTrue(g.layer >= NameFx.BELOW && g.layer <= NameFx.ABOVE, e + " layer");
                }
                assertTrue(glyphs.size() < 100, e + " draws too much: " + glyphs.size());
            }
            assertTrue(e == NameFx.Effect.GRADIENT ? looks.size() == 1 : looks.size() > 1, e + " looks: " + looks.size());
        }
    }

    /** Rank and clan tags around the name keep their colour and place in every effect. */
    @Test
    void onlyTheNameIsAnimated() {
        NameFx.Line line = line("[VIP] Lazy *", "Lazy");
        for (NameFx.Effect e : NameFx.Effect.values()) {
            List<Glyph> glyphs = draw(line, style(e), 12.3);
            for (int i = 0; i < line.length(); i++) {
                boolean inName = i >= 6 && i < 10;
                assertEquals(inName, line.animated(i));
                if (!inName) {
                    int at = i;
                    assertTrue(glyphs.contains(new Glyph(line.glyph(at), at, at * 6, 0, 0xFFAA0000, NameFx.MAIN)), e + " changed " + at);
                }
            }
            int[] colors = NameFx.colors(line, style(e), 12.3);
            assertEquals(0xAA0000, colors[0]);
            assertNotEquals(0xAA0000, colors[7], e + " has no colour in the tab list");
        }
    }

    /** Names a server replaced completely (nicknames) are animated as a whole; empty ones do nothing. */
    @Test
    void nicknamesAndEmptyNames() {
        assertTrue(line("Nick", "Lazy").animated(0));
        assertTrue(line("Nick", null).animated(3));
        for (NameFx.Effect e : NameFx.Effect.values()) {
            assertTrue(draw(line("", "Lazy"), style(e), 5).isEmpty());
            assertFalse(draw(line("A", "A"), style(NameFx.Effect.GRADIENT), 5).isEmpty());
            draw(line("A", "A"), style(e), 5);
        }
    }

    @Test
    void speedAndStrengthComeFromTheOptions() {
        CosmeticsState.Options fast = CosmeticsState.Options.DEFAULT.withOffset(8, 8, 0);
        CosmeticsState.Options slow = CosmeticsState.Options.DEFAULT.withOffset(-8, -8, 0);
        assertEquals(1, style(NameFx.Effect.WAVE).speed(), 1e-6);
        assertEquals(0.5, style(NameFx.Effect.WAVE).intensity(), 1e-6);
        assertEquals(4, NameFx.Style.of(NameFx.Effect.WAVE, "mint", fast).speed(), 1e-6);
        assertEquals(0.25, NameFx.Style.of(NameFx.Effect.WAVE, "mint", slow).speed(), 1e-6);
        assertEquals(400, NameFx.percent(0, 8));
        assertEquals(50, NameFx.percent(1, 0));
        assertEquals(10, NameFx.percent(1, -8));
    }
}
