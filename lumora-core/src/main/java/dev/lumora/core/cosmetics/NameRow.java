package dev.lumora.core.cosmetics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * An animated name in a row of text (tab list, chat). It shows the same effects as the name over the head
 * ({@link NameFx}), but nothing leaves the row: letters move by at most one pixel, sparks and petals pass behind the
 * name instead of above and below it, and nothing reaches into the text beside the name. Characters that stay next to
 * each other come as one run, so most effects need one or two texts instead of one per letter.
 */
public final class NameRow {
    /** Minecraft leaves out text fainter than this. */
    private static final int FAINTEST = 26;
    /** How far a letter may go up or down: the row of pixels that is free between two lines. */
    private static final float ROOM = 1;

    /** Characters of one height and opacity standing next to each other; drawn as one text from {@link #x()}. */
    public static final class Run {
        private final int layer;
        private final float x;
        private final float y;
        private final int alpha;
        private int[] chars = new int[4];
        private int[] index = new int[4];
        private int[] rgb = new int[4];
        private int size;
        /** Where the next letter would have to stand, {@code NaN} if none may follow. */
        private float end;

        private Run(int layer, float x, float y, int alpha) {
            this.layer = layer;
            this.x = x;
            this.y = y;
            this.alpha = alpha;
        }

        private void add(int c, int i, int color, float next) {
            if (size == chars.length) {
                chars = java.util.Arrays.copyOf(chars, size * 2);
                index = java.util.Arrays.copyOf(index, size * 2);
                rgb = java.util.Arrays.copyOf(rgb, size * 2);
            }
            chars[size] = c;
            index[size] = i;
            rgb[size++] = color;
            end = next;
        }

        /** {@link NameFx#BELOW}, {@link NameFx#MAIN} or {@link NameFx#ABOVE}. */
        public int layer() {
            return layer;
        }

        /** From the start of the line. */
        public float x() {
            return x;
        }

        /** From the normal height, down is positive. */
        public float y() {
            return y;
        }

        public int size() {
            return size;
        }

        public int codePoint(int i) {
            return chars[i];
        }

        /** The character of the line it stands for, {@code -1} for a spark. */
        public int index(int i) {
            return index[i];
        }

        public int rgb(int i) {
            return rgb[i];
        }

        /** White with the opacity of the run in a text of this opacity (0 to 1); 0 if too faint to be drawn. */
        public int color(float opacity) {
            int a = Math.round(alpha * opacity);
            return a < FAINTEST ? 0 : a << 24 | 0xFFFFFF;
        }
    }

    private NameRow() {
    }

    /** The animated part of {@code line} at {@code time} (seconds), in the order to draw it; the rest is left out. */
    public static List<Run> runs(NameFx.Line line, NameFx.Style style, double time) {
        List<Run> out = new ArrayList<>();
        int n = line.glyphs.length;
        int from = line.from;
        int to = line.to;
        if (from >= to) {
            return out;
        }
        float start = line.x[from];
        float end = to < n ? line.x[to] : line.width;
        boolean room = to == n || line.glyphs[to].isBlank();
        // what flies through the row from above or below fades at its edges
        boolean falling = switch (style.effect()) {
            case MATRIX, SAKURA, SNOWFALL, HEARTS, NOTES, BUBBLES, RAIN, CONFETTI, CHAMPAGNE -> true;
            default -> false;
        };
        NameFx.draw(line, style, time, (glyph, i, x, y, argb, layer) -> {
            int c = glyph.codePointAt(0);
            if (i >= 0) {
                if (i >= from && i < to) {
                    float cell = (i + 1 < n ? line.x[i + 1] : line.width) - line.x[i];
                    add(out, layer, c, i, clamp(x, start - 1, Math.max(start - 1, end - cell + 1)),
                            layer == NameFx.BELOW ? clamp(y, -ROOM, ROOM) : soft(y), argb, glyph.equals(line.glyphs[i]) ? cell : Float.NaN);
                }
                return;
            }
            if (c == '_') {
                // the cursor: thin, so it fits behind the name; not over a character that follows
                if (x < end - 0.01f || room) {
                    add(out, layer, '|', i, x, 0, argb, Float.NaN);
                }
                return;
            }
            if (c == '|') {
                add(out, layer, c, i, clamp(x, start - 1, end), 0, argb, Float.NaN);
                return;
            }
            if (c >= '0' && c <= '9') {
                // a countdown or a year in place of the name
                add(out, layer, c, i, clamp(x, start - 1, Math.max(start - 1, end - 5)), soft(y), argb, Float.NaN);
                return;
            }
            // sparks: the space they need beside the name is folded into it
            boolean dot = c == '.';
            boolean small = dot || c == '\u2022';
            float own = dot ? 2 : small ? 4 : 8;
            float u = clamp((x - start + 6) / (end - start + 12), 0, 1);
            float sx = end - start <= own ? (start + end - own) / 2 : start + u * (end - start - own);
            float sy = dot ? clamp(y * 0.42f, -5, ROOM) : small ? clamp(y * 0.25f, -2, 2) : soft(y);
            float seen = falling ? Math.max(0, 1 - Math.abs(y) / 12) : small ? 0.9f : 0.6f;
            add(out, layer, c, i, sx, sy, Math.round((argb >>> 24) * seen) << 24 | argb & 0xFFFFFF, Float.NaN);
        });
        out.sort(Comparator.comparingInt(r -> r.layer));
        return out;
    }

    /** @param cell width of the letter, {@code NaN} if nothing may follow it in the same run */
    private static void add(List<Run> out, int layer, int c, int i, float x, float y, int argb, float cell) {
        int alpha = argb >>> 24;
        if (alpha == 0) {
            return;
        }
        if (!Float.isNaN(cell)) {
            // a glow draws every letter a few times: the run to continue is one of the last ones
            for (int r = out.size() - 1; r >= Math.max(0, out.size() - 8); r--) {
                Run run = out.get(r);
                if (run.layer == layer && run.y == y && run.alpha == alpha && run.index[run.size - 1] == i - 1
                        && Math.abs(run.end - x) < 0.01f) {
                    run.add(c, i, argb & 0xFFFFFF, run.end + cell);
                    return;
                }
            }
        }
        Run run = new Run(layer, x, y, alpha);
        run.add(c, i, argb & 0xFFFFFF, x + cell);
        out.add(run);
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    /** Small movements stay nearly as they are, large ones end at {@link #ROOM}. */
    private static float soft(float y) {
        return clamp(y / (1 + Math.abs(y) / 1.1f), -ROOM, ROOM);
    }
}
