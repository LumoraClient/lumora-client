package dev.lumora.core.cosmetics;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NameRowTest {
    private static final String TEXT = "[VIP] BetterLazy> hi";
    private static final int FROM = 6;
    private static final int TO = 16;

    private static NameFx.Line line(String text, int from, int to) {
        NameFx.LineBuilder b = new NameFx.LineBuilder();
        text.codePoints().forEach(cp -> b.add(new String(Character.toChars(cp)), 0xAA0000, cp == 't' ? 4 : 6));
        return b.build(from, to);
    }

    private static NameFx.Style style(NameFx.Effect e, float strength) {
        return NameFx.Style.of(e, "mint", CosmeticsState.Options.DEFAULT.withOffset(0, strength, 0));
    }

    /** Also at full strength every effect stays in its row and away from the text beside the name, and still moves. */
    @Test
    void everyEffectStaysInItsRow() {
        NameFx.Line line = line(TEXT, FROM, TO);
        float start = line.x[FROM];
        float end = line.x[TO];
        for (NameFx.Effect e : NameFx.Effect.values()) {
            Set<String> looks = new HashSet<>();
            for (int f = 0; f < 900; f++) {
                StringBuilder look = new StringBuilder();
                int layer = 0;
                for (NameRow.Run r : NameRow.runs(line, style(e, 8), 100 + f / 30.0)) {
                    assertTrue(r.layer() >= layer, e + " order");
                    layer = r.layer();
                    look.append(r.layer()).append(r.x()).append(' ').append(r.y()).append(r.color(1));
                    for (int i = 0; i < r.size(); i++) {
                        int c = r.codePoint(i);
                        look.append((char) c).append(r.rgb(i));
                        assertTrue(r.index(i) == -1 || r.index(i) >= FROM && r.index(i) < TO, e + " index");
                        // only dots have room above: they are drawn at the bottom of their cell
                        assertTrue(r.y() >= (c == '.' ? -5 : c == '\u2022' ? -2 : -1), e + " y " + r.y());
                        assertTrue(r.y() <= (c == '\u2022' ? 2 : 1), e + " y " + r.y());
                    }
                    assertTrue(r.x() >= start - 2 && r.x() < end + 1, e + " x " + r.x());
                }
                looks.add(look.toString());
            }
            assertTrue(e == NameFx.Effect.GRADIENT ? looks.size() == 1 : looks.size() > 1, e + " looks " + looks.size());
        }
    }

    /** Letters that only change their colour are one text, each with its own colour. */
    @Test
    void neighboursAreOneText() {
        NameFx.Line line = line(TEXT, FROM, TO);
        List<NameRow.Run> runs = NameRow.runs(line, style(NameFx.Effect.SCROLLING, 0), 5);
        assertEquals(1, runs.size());
        NameRow.Run r = runs.get(0);
        assertEquals(line.x[FROM], r.x());
        StringBuilder s = new StringBuilder();
        Set<Integer> colors = new HashSet<>();
        for (int i = 0; i < r.size(); i++) {
            assertEquals(FROM + i, r.index(i));
            s.appendCodePoint(r.codePoint(i));
            colors.add(r.rgb(i));
        }
        assertEquals("BetterLazy", s.toString());
        assertTrue(colors.size() > 3);
        // glow: four faint copies and the name; the copies at the edges keep one pixel distance
        assertTrue(NameRow.runs(line, style(NameFx.Effect.GLOWING, 0), 5).size() <= 8);
    }

    /** Tab list and chat: the colour of the server, too. */
    @Test
    void keepsTheColourOfTheServer() {
        for (NameFx.Effect e : new NameFx.Effect[] {NameFx.Effect.BLINKING, NameFx.Effect.WAVE, NameFx.Effect.SAKURA}) {
            for (NameRow.Run r : NameRow.runs(line(TEXT, FROM, TO), NameFx.Style.of(e, null, CosmeticsState.Options.DEFAULT), 5)) {
                for (int i = 0; i < r.size(); i++) {
                    assertTrue(r.index(i) < 0 || r.rgb(i) == 0xAA0000, e + " changes the colour");
                }
            }
        }
    }

    @Test
    void opacityOfTheLine() {
        NameRow.Run r = NameRow.runs(line(TEXT, FROM, TO), style(NameFx.Effect.GRADIENT, 0), 5).get(0);
        assertEquals(0xFFFFFFFF, r.color(1));
        assertEquals(0x80FFFFFF, r.color(0.5f));
        assertEquals(0, r.color(0.05f));
    }

    /** The cursor of the typewriter never covers the character after the name. */
    @Test
    void cursorKeepsOffTheText() {
        for (String text : new String[]{"<BetterLazy> hi", "<BetterLazy hi", "<BetterLazy"}) {
            NameFx.Line line = line(text, 1, 11);
            float end = line.x[10] + 6;
            boolean atEnd = false;
            boolean inside = false;
            for (int f = 0; f < 600; f++) {
                for (NameRow.Run r : NameRow.runs(line, style(NameFx.Effect.TYPEWRITER, 0), f / 30.0)) {
                    if (r.index(0) < 0) {
                        assertEquals('|', r.codePoint(0));
                        atEnd |= r.x() >= end;
                        inside |= r.x() < end;
                    }
                }
            }
            assertTrue(inside);
            assertEquals(!text.contains(">"), atEnd, text);
        }
    }

    @Test
    void nothingToAnimate() {
        assertTrue(NameRow.runs(line("abc", 1, 1), style(NameFx.Effect.FIRE, 0), 1).isEmpty());
        assertFalse(NameRow.runs(line("i", 0, 1), style(NameFx.Effect.SAKURA, 0), 1).isEmpty());
    }
}
