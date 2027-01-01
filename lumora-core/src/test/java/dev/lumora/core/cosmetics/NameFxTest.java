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

    /** Every effect goes with every style: its colours and light on the letters the style moves, exchanges or hides. */
    @Test
    void effectAndStyleTogether() {
        NameFx.Line line = line("[VIP] BetterLazy", "BetterLazy");
        for (NameFx.Effect colors : NameFx.Effect.values()) {
            for (NameFx.Effect moves : NameFx.Effect.values()) {
                if (!colors.colorsOnly() || moves.colorsOnly()) {
                    continue;
                }
                String what = colors + " + " + moves;
                NameFx.Style both = NameFx.Style.of(style(colors), style(moves));
                java.util.Set<List<Glyph>> looks = new java.util.HashSet<>();
                for (double t = 0; t < 6; t += 0.37) {
                    List<Glyph> all = draw(line, both, t);
                    looks.add(all);
                    List<Glyph> alone = draw(line, style(moves), t);
                    // the same letters at the same places as the style alone
                    assertEquals(alone.stream().filter(g -> g.layer == NameFx.MAIN).map(g -> g.glyph + g.index + "@" + g.x + "," + g.y).toList(),
                            all.stream().filter(g -> g.layer == NameFx.MAIN).map(g -> g.glyph + g.index + "@" + g.x + "," + g.y).toList(), what);
                    // the same sparks
                    assertEquals(alone.stream().filter(g -> g.index < 0).toList(), all.stream().filter(g -> g.index < 0).toList(), what);
                }
                assertTrue(looks.size() > 1, what);
            }
        }
        // a wave: colours exactly those of the rainbow, heights those of the wave
        for (double t = 0; t < 3; t += 0.31) {
            int[] want = NameFx.colors(line, style(NameFx.Effect.RAINBOW), t);
            int[] got = NameFx.colors(line, NameFx.Style.of(style(NameFx.Effect.RAINBOW), style(NameFx.Effect.WAVE)), t);
            org.junit.jupiter.api.Assertions.assertArrayEquals(want, got);
        }
        // the outline moves along with its letter
        List<Glyph> all = draw(line, NameFx.Style.of(style(NameFx.Effect.OUTLINE), style(NameFx.Effect.BOUNCE)), 1.2);
        Glyph letter = all.stream().filter(g -> g.index == 8 && g.layer == NameFx.MAIN).findFirst().orElseThrow();
        List<Glyph> border = all.stream().filter(g -> g.index == 8 && g.layer == NameFx.BELOW).toList();
        assertEquals(4, border.size());
        assertEquals(letter.y, border.stream().mapToDouble(g -> g.y).average().orElseThrow(), 1e-5);
        assertEquals(letter.x, border.stream().mapToDouble(g -> g.x).average().orElseThrow(), 1e-5);
        // alone each stays what it was
        assertEquals(style(NameFx.Effect.WAVE), NameFx.Style.of(null, style(NameFx.Effect.WAVE)));
        assertEquals(style(NameFx.Effect.NEON), NameFx.Style.of(style(NameFx.Effect.NEON), null));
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
            if (e != NameFx.Effect.OUTLINE && !style(e).palette().keepsLetters()) { // the colour of an outline is for the border
                assertNotEquals(0xAA0000, colors[7], e + " has no colour in the tab list");
            }
        }
    }

    /** Without a chosen colour only the effects that are about colours change the one of the server. */
    @Test
    void lettersKeepTheColourOfTheServer() {
        NameFx.Line line = line("[VIP] Lazy", "Lazy");
        // light falls on the letters now and then, the rest of the time they are as the server wants them
        java.util.Set<NameFx.Effect> light = java.util.EnumSet.of(NameFx.Effect.SHIMMER, NameFx.Effect.NEON, NameFx.Effect.METALLIC,
                NameFx.Effect.GLITCH, NameFx.Effect.RADAR, NameFx.Effect.BINARY, NameFx.Effect.ITERATING, NameFx.Effect.FLIPPING,
                NameFx.Effect.HOLOGRAM, NameFx.Effect.MATRIX, NameFx.Effect.ELECTRIC, NameFx.Effect.DECODE, NameFx.Effect.FIREWORK_GLOW,
                NameFx.Effect.FIREWORKS, NameFx.Effect.SPARKLER, NameFx.Effect.COUNTDOWN);
        for (NameFx.Effect e : NameFx.Effect.values()) {
            NameFx.Style plain = NameFx.Style.of(e, null, CosmeticsState.Options.DEFAULT);
            int same = 0;
            int other = 0;
            for (double t = 0; t < 20; t += 0.07) {
                for (Glyph g : draw(line, plain, t)) {
                    if (g.index >= 6 && g.layer == NameFx.MAIN) {
                        if ((g.argb & 0xFFFFFF) == 0xAA0000) {
                            same++;
                        } else {
                            other++;
                        }
                    }
                }
            }
            if (e.recolors()) {
                assertTrue(other > same, e + " has no colours");
            } else if (light.contains(e)) {
                assertTrue(same > 0 || e == NameFx.Effect.METALLIC || e == NameFx.Effect.RADAR, e + " never shows the colour of the server");
            } else {
                assertEquals(0, other, e + " changes the colour of the server");
            }
            // a picked colour still counts
            if (e != NameFx.Effect.OUTLINE) {
                NameFx.Style picked = NameFx.Style.of(e, null, CosmeticsState.Options.DEFAULT.withColor(0xFF00C040));
                assertTrue(draw(line, picked, 1.3).stream().noneMatch(g -> g.index >= 6 && g.layer == NameFx.MAIN && (g.argb & 0xFFFFFF) == 0xAA0000), e + " ignores the picked colour");
            }
        }
    }

    /** Blinking leaves the colours of the style worn with it alone, too. */
    @Test
    void effectsWithoutColoursKeepThoseOfTheStyle() {
        NameFx.Line line = line("Lazy", "Lazy");
        NameFx.Style blink = NameFx.Style.of(NameFx.Effect.BLINKING, "server", CosmeticsState.Options.DEFAULT);
        NameFx.Style wave = style(NameFx.Effect.WAVE);
        NameFx.Style still = NameFx.Style.of(NameFx.Effect.WAVE, "server", CosmeticsState.Options.DEFAULT);
        for (double t = 0; t < 3; t += 0.31) {
            List<Glyph> alone = draw(line, wave, t);
            List<Glyph> both = draw(line, NameFx.Style.of(blink, wave), t);
            for (int i = 0; i < 4; i++) {
                assertEquals(alone.get(i).argb & 0xFFFFFF, both.get(i).argb & 0xFFFFFF);
            }
            assertTrue(draw(line, NameFx.Style.of(blink, still), t).stream().allMatch(g -> (g.argb & 0xFFFFFF) == 0xAA0000));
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
