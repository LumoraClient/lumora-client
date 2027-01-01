package dev.lumora.core.cosmetics;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Animated player names: works out for one moment where every character of a name stands, which colour it has and what
 * floats around it (sparks, petals, digits). The version adapter only draws the single characters it is given, so an
 * effect looks the same in every Minecraft version. Pure functions of the time: nothing is kept between frames.
 */
public final class NameFx {
    /** Drawn below the name (outlines, glow, shadow), the name itself, drawn above it (sparks). */
    public static final int BELOW = 0;
    public static final int MAIN = 1;
    public static final int ABOVE = 2;

    private static final String[] GLITCH = {"#", "%", "&", "$", "/", "=", "+", "?", "!", "x"};
    private static final String CODE = "0123456789ABCDEF#%&$?";
    private static final int DARK = 0x101014;

    public enum Effect {
        GRADIENT, SCROLLING, RAINBOW, WAVE, BOUNCE, SHAKING, GLOWING, GLITCH, TYPEWRITER, SHIMMER, FADE, BLINKING, NEON,
        CHROMATIC, METALLIC, GOLDEN_SHINE, FIRE, ICE, OUTLINE, RADAR, BINARY, MATRIX, ELECTRIC, MAGIC, DRAGON, GALAXY,
        HOLOGRAM, SAKURA, SNOWFALL, SHADOW, ITERATING, FLIPPING, AURORA, HEARTBEAT, STRIPES, LAVA, OPAL, DISCO, HEARTS, NOTES,
        BUBBLES, RAIN, CONFETTI, ORBIT, PENDULUM, BREATHING, ASSEMBLE, DECODE,
        MIDNIGHT, FIREWORK_GLOW, FIREWORKS, SPARKLER, COUNTDOWN, CHAMPAGNE, NEW_YEAR;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Only colours and light, the letters stay as they are: an "effect". All others are a "style"; one of each can be worn. */
        public boolean colorsOnly() {
            return switch (this) {
                case GRADIENT, SCROLLING, RAINBOW, GLOWING, SHIMMER, FADE, BLINKING, NEON, CHROMATIC, METALLIC, OUTLINE, SHADOW,
                        AURORA, HEARTBEAT, STRIPES, LAVA, OPAL, DISCO, MIDNIGHT, FIREWORK_GLOW -> true;
                default -> false;
            };
        }

        /** Whether new colours are what it is about. All others leave a name the colour the server gave it. */
        public boolean recolors() {
            return switch (this) {
                case GRADIENT, SCROLLING, RAINBOW, STRIPES, AURORA, LAVA, OPAL, DISCO, MIDNIGHT, GOLDEN_SHINE, FIRE, ICE, DRAGON -> true;
                default -> false;
            };
        }

        /** The effect with this id, or {@code null}. */
        public static Effect of(String id) {
            for (Effect e : values()) {
                if (e.id().equals(id)) {
                    return e;
                }
            }
            return null;
        }
    }

    /** Colours a name runs through: one of the named ones or one made from a colour the player picked. */
    public static final class Palette {
        private static final List<Palette> NAMED = new ArrayList<>();
        /** No colours for the letters: they keep those of the server. The stops are for sparks around the name. */
        public static final Palette SERVER = keeping("SERVER", 0x4F8DFF, 0xB06BFF);
        public static final Palette LUMORA = named("LUMORA", 0x4F8DFF, 0xB06BFF);
        public static final Palette MINT = named("MINT", 0x18C5D9, 0x22D65B);
        public static final Palette CRIMSON = named("CRIMSON", 0xFF6A62, 0xCE1C30);
        public static final Palette FOREST = named("FOREST", 0x2CBB4A, 0x2FD3D6);
        public static final Palette SUNRISE = named("SUNRISE", 0xFF9D1E, 0xF5E663);
        public static final Palette AQUA = named("AQUA", 0x1FBFC9, 0x8FF3F0);
        public static final Palette SUNSET = named("SUNSET", 0xFF8A3D, 0xFF4F9A);
        public static final Palette GALAXY = named("GALAXY", 0x8A4DFF, 0x3FA9FF, 0xE05CFF);
        public static final Palette CANDY = named("CANDY", 0xFF7FC8, 0x8FD8FF);
        public static final Palette OCEAN = named("OCEAN", 0x2B6BFF, 0x35E0FF);
        public static final Palette TOXIC = named("TOXIC", 0xC8FF3D, 0x2FBF4A);
        public static final Palette SILVER = named("SILVER", 0xFFFFFF, 0x9AA6B8);
        public static final Palette GOLD = named("GOLD", 0xFFF0A8, 0xE3A21A);
        // of the effects with colours of their own
        public static final Palette FLAME = named("FLAME", 0xFFE066, 0xFF8A1E, 0xF0351A);
        public static final Palette FROST = named("FROST", 0xFFFFFF, 0x9FE4FF, 0x5AB6F5);
        public static final Palette BLOSSOM = keeping("BLOSSOM", 0xFFD9EA, 0xFF8FC0);
        public static final Palette AURORA = named("AURORA", 0x4DFFB0, 0x35C8FF, 0xA65CFF);
        public static final Palette LAVA = named("LAVA", 0xFFF07A, 0xFF7A1E, 0x9F1E10);
        public static final Palette MIDNIGHT = named("MIDNIGHT", 0x8FA2FF, 0x3F55D6, 0x7A45E0);
        public static final Palette CHAMPAGNE = keeping("CHAMPAGNE", 0xFFF7D6, 0xF4CB6A);
        public static final Palette LOVE = keeping("LOVE", 0xFFB3CB, 0xFF4F86);

        /** Made from picked colours, looked up for every drawn name. */
        private static final java.util.Map<Integer, Palette> PICKED = new java.util.concurrent.ConcurrentHashMap<>();

        private final String name;
        private final boolean keeps;
        private final int[] stops;

        private Palette(String name, boolean keeps, int... stops) {
            this.name = name;
            this.keeps = keeps;
            this.stops = stops;
        }

        private static Palette named(String name, int... stops) {
            Palette p = new Palette(name, false, stops);
            NAMED.add(p);
            return p;
        }

        private static Palette keeping(String name, int... stops) {
            Palette p = new Palette(name, true, stops);
            NAMED.add(p);
            return p;
        }

        public static Palette of(String id) {
            for (Palette p : NAMED) {
                if (p.name.toLowerCase(Locale.ROOT).equals(id)) {
                    return p;
                }
            }
            return LUMORA;
        }

        /** Around one colour: from a lighter shade through the colour itself to a neighbour on the colour wheel. */
        public static Palette of(int rgb) {
            int key = rgb & 0xFFFFFF;
            Palette p = PICKED.get(key);
            if (p == null) {
                if (PICKED.size() >= 256) {
                    PICKED.clear(); // dragging through the picker makes many
                }
                float[] hsb = java.awt.Color.RGBtoHSB(key >> 16 & 255, key >> 8 & 255, key & 255, null);
                int beside = java.awt.Color.HSBtoRGB(hsb[0] + 0.07f, hsb[1], Math.max(0.25f, hsb[2] * 0.85f)) & 0xFFFFFF;
                p = new Palette(String.format("#%06X", key), false, mix(key, 0xFFFFFF, 0.4), key, beside);
                PICKED.put(key, p);
            }
            return p;
        }

        public String name() {
            return name;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Palette p && p.name.equals(name);
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }

        @Override
        public String toString() {
            return name;
        }

        /** Whether the letters keep the colours they have; only sparks take these. */
        public boolean keepsLetters() {
            return keeps;
        }

        /** From the first ({@code 0}) to the last colour ({@code 1}). */
        public int at(double u) {
            double s = Math.max(0, Math.min(1, u)) * (stops.length - 1);
            int i = Math.min(stops.length - 2, (int) s);
            return mix(stops[i], stops[i + 1], s - i);
        }

        /** There and back again, without a seam: {@code u} and {@code u + 1} are the same colour. */
        public int loop(double u) {
            double f = u - Math.floor(u);
            return at(f < 0.5 ? f * 2 : 2 - f * 2);
        }

        public int first() {
            return stops[0];
        }

        public int last() {
            return stops[stops.length - 1];
        }
    }

    /**
     * What a player chose.
     *
     * @param speed     1 is normal
     * @param intensity 0 to 1, how strong movement and particles are
     * @param under     the colours and light worn together with it ({@link Effect#colorsOnly}), {@code null} for its own
     */
    public record Style(Effect effect, Palette palette, float speed, float intensity, Style under) {
        public Style(Effect effect, Palette palette, float speed, float intensity) {
            this(effect, palette, speed, intensity, null);
        }

        /** One effect and one style together; either may be {@code null}. */
        static Style of(Style colors, Style moves) {
            return moves == null || colors == null ? moves == null ? colors : moves
                    : new Style(moves.effect, moves.palette, moves.speed, moves.intensity, colors);
        }

        /** How cosmetic {@code d} would look with these options, {@code null} if it does not animate the name. */
        public static Style of(CosmeticDefinition d, CosmeticsState.Options o) {
            if (d.nameStyle() == null || d.nameStyle().effect() == null) {
                return null;
            }
            CosmeticDefinition.Variant v = d.variant(o.variant());
            return of(d.nameStyle().effect(), v == null ? null : v.id(), o);
        }

        /**
         * The options of the cosmetic: its colour variant or a picked colour, its first two numbers (-8 to 8) are speed
         * and strength.
         */
        static Style of(Effect effect, String variant, CosmeticsState.Options o) {
            Palette p = o.color() != 0 ? Palette.of(o.color()) : switch (effect) {
                case GOLDEN_SHINE -> Palette.GOLD;
                case FIRE, DRAGON -> Palette.FLAME;
                case ICE -> Palette.FROST;
                case SAKURA -> Palette.BLOSSOM;
                case AURORA -> Palette.AURORA;
                case LAVA -> Palette.LAVA;
                case HEARTS -> Palette.LOVE;
                case MIDNIGHT -> Palette.MIDNIGHT;
                case CHAMPAGNE -> Palette.CHAMPAGNE;
                default -> variant == null && !effect.recolors() ? Palette.SERVER : Palette.of(variant);
            };
            return new Style(effect, p, (float) Math.pow(2, o.x() / 4), Math.max(0.1f, (o.y() + 8) / 16f));
        }
    }

    /** Gets every character to draw. */
    public interface Sink {
        /**
         * @param glyph one character
         * @param index its place in the line, {@code -1} if it is not part of the name (sparks)
         * @param x     from the start of the line, in text pixels
         * @param y     from the normal height, down is positive
         * @param argb  colour with its opacity
         * @param layer {@link #BELOW}, {@link #MAIN} or {@link #ABOVE}
         */
        void glyph(String glyph, int index, float x, float y, int argb, int layer);
    }

    /** A line of text taken apart: every character with its own colour and place; {@code from} to {@code to} is animated. */
    public static final class Line {
        final String[] glyphs;
        final int[] colors;
        final float[] x;
        final float width;
        final int from;
        final int to;

        private Line(String[] glyphs, int[] colors, float[] x, float width, int from, int to) {
            this.glyphs = glyphs;
            this.colors = colors;
            this.x = x;
            this.width = width;
            this.from = from;
            this.to = to;
        }

        public float width() {
            return width;
        }

        public int length() {
            return glyphs.length;
        }

        /** Whether this character belongs to the animated part. */
        public boolean animated(int i) {
            return i >= from && i < to;
        }

        public String glyph(int i) {
            return glyphs[i];
        }
    }

    /** Collects the characters of a line; the adapter knows their widths and colours. */
    public static final class LineBuilder {
        private final List<String> glyphs = new ArrayList<>();
        private final List<Integer> colors = new ArrayList<>();
        private final List<Float> widths = new ArrayList<>();

        public LineBuilder add(String glyph, int rgb, float width) {
            glyphs.add(glyph);
            colors.add(rgb & 0xFFFFFF);
            widths.add(width);
            return this;
        }

        /**
         * Only {@code name} is animated: rank and clan tags a server puts around it keep their look. If the line does
         * not contain it (nicknames), all of it is.
         */
        public Line build(String name) {
            int n = glyphs.size();
            float[] x = new float[n];
            int[] c = new int[n];
            float at = 0;
            StringBuilder all = new StringBuilder();
            int[] starts = new int[n];
            for (int i = 0; i < n; i++) {
                x[i] = at;
                at += widths.get(i);
                c[i] = colors.get(i);
                starts[i] = all.length();
                all.append(glyphs.get(i));
            }
            int from = 0;
            int to = n;
            int found = name == null || name.isEmpty() ? -1 : all.lastIndexOf(name);
            if (found >= 0) {
                from = n;
                to = 0;
                for (int i = 0; i < n; i++) {
                    if (starts[i] >= found && starts[i] < found + name.length()) {
                        from = Math.min(from, i);
                        to = i + 1;
                    }
                }
            }
            return new Line(glyphs.toArray(new String[0]), c, x, at, from, to);
        }

        /** Only the characters {@code from} to before {@code to} are animated. */
        public Line build(int from, int to) {
            Line all = build(null);
            return new Line(all.glyphs, all.colors, all.x, all.width, from, to);
        }
    }

    private NameFx() {
    }

    /** What a slider of the menu says: speed ({@code axis} 0, 100 is normal) or strength (1, 100 is the most). */
    public static int percent(int axis, float value) {
        return (int) Math.round(axis == 0 ? Math.pow(2, value / 4) * 100 : Math.max(0.1f, (value + 8) / 16f) * 100);
    }

    /** Draws {@code name} in a menu, starting at {@code x}. */
    public static void draw(dev.lumora.api.render.HudGraphics g, String name, Style style, int x, int y) {
        LineBuilder b = new LineBuilder();
        name.codePoints().forEach(cp -> {
            String s = new String(Character.toChars(cp));
            b.add(s, 0xFFFFFF, g.textWidth(s));
        });
        draw(b.build(null), style, Cosmetics.nameTime(), (glyph, i, gx, gy, argb, layer) -> {
            if (argb >>> 24 >= 8) {
                g.push();
                g.translate(x + gx, y + gy);
                g.text(glyph, 0, 0, argb, false);
                g.pop();
            }
        });
    }

    /** The colour of every character for places that cannot move them; hidden characters keep a colour. */
    public static int[] colors(Line line, Style style, double time) {
        int[] out = line.colors.clone();
        for (int i = line.from; i < line.to; i++) {
            Palette p = (style.under == null ? style : style.under).palette;
            out[i] = p.keeps ? out[i] : p.at(part(line, i)); // of characters the effect leaves out right now
        }
        draw(line, style, time, (glyph, i, x, y, argb, layer) -> {
            if (layer == MAIN && i >= line.from && i < line.to) {
                double a = (argb >>> 24) / 255.0;
                out[i] = mix(DARK, argb & 0xFFFFFF, 0.35 + 0.65 * a);
            }
        });
        return out;
    }

    /** Draws the line as it looks at {@code time} (seconds). */
    public static void draw(Line line, Style style, double time, Sink sink) {
        for (int i = 0; i < line.glyphs.length; i++) {
            if (i < line.from || i >= line.to) {
                sink.glyph(line.glyphs[i], i, line.x[i], 0, 0xFF000000 | line.colors[i], MAIN);
            }
        }
        if (line.to <= line.from) {
            return;
        }
        if (style.under == null) {
            animate(line, style, time, OWN, sink);
        } else {
            // an effect that leaves the colours alone works on those of the style, not only on those of the server
            int[] base = line.colors.clone();
            animate(line, style, time, (i, own) -> base[i] = own, (glyph, i, x, y, argb, layer) -> { });
            Colors c = new Colors(new Line(line.glyphs, base, line.x, line.width, line.from, line.to), style.under, time);
            animate(line, style, time, c, c.on(sink));
        }
    }

    /** The colour of character {@code i}; {@code own} is the one the style would give it. */
    private interface Tone {
        int of(int i, int own);
    }

    private static final Tone OWN = (i, own) -> own;

    /** What an effect does to every character, to be put on the characters a style has moved or exchanged. */
    private static final class Colors implements Tone {
        private final int first;
        private final int[] argb;
        /** Glow, outline and shadow of every character: x and y from the character, colour. */
        private final List<List<float[]>> behind = new ArrayList<>();
        private final List<List<Integer>> behindArgb = new ArrayList<>();

        Colors(Line line, Style effect, double time) {
            first = line.from;
            argb = new int[line.to - line.from];
            for (int i = 0; i < argb.length; i++) {
                behind.add(new ArrayList<>(4));
                behindArgb.add(new ArrayList<>(4));
            }
            animate(line, effect, time, OWN, (glyph, i, x, y, color, layer) -> {
                if (layer == MAIN) {
                    argb[i - first] = color;
                } else {
                    behind.get(i - first).add(new float[] {x - line.x[i], y});
                    behindArgb.get(i - first).add(color);
                }
            });
        }

        @Override
        public int of(int i, int own) {
            return argb[i - first] & 0xFFFFFF;
        }

        Sink on(Sink sink) {
            return (glyph, i, x, y, color, layer) -> {
                if (i < 0) {
                    sink.glyph(glyph, i, x, y, color, layer);
                    return;
                }
                int j = i - first;
                double seen = (color >>> 24) / 255.0;
                if (layer == MAIN) {
                    for (int b = 0; b < behind.get(j).size(); b++) {
                        float[] at = behind.get(j).get(b);
                        int c = behindArgb.get(j).get(b);
                        sink.glyph(glyph, i, x + at[0], y + at[1], argb(c, seen * (c >>> 24) / 255), BELOW);
                    }
                }
                sink.glyph(glyph, i, x, y, argb(color, seen * (argb[j] >>> 24) / 255), layer);
            };
        }
    }

    private static void animate(Line line, Style style, double time, Tone given, Sink sink) {
        boolean keep = style.palette.keeps;
        Tone tone = keep ? (i, own) -> given.of(i, line.colors[i]) : given;
        int n = line.to - line.from;
        double t = time * style.speed;
        double k = style.intensity * 2; // 1 at the default strength
        Palette pal = style.palette;
        float x0 = line.x[line.from];
        float w = Math.max(1, (line.to < line.x.length ? line.x[line.to] : line.width) - x0);
        switch (style.effect) {
            case GRADIENT -> each(line, (i, j, p) -> put(sink, line, i, 0, 0, pal.at(p), 1));
            case SCROLLING -> each(line, (i, j, p) -> put(sink, line, i, 0, 0, pal.loop(p * 0.6 - t * 0.35), 1));
            case RAINBOW -> each(line, (i, j, p) -> put(sink, line, i, 0, 0, hue(p * 0.7 - t * 0.3), 1));
            case WAVE -> each(line, (i, j, p) -> put(sink, line, i, 0, Math.sin(t * 5 - j * 0.65) * 1.8 * k, tone.of(i, pal.at(p)), 1));
            case BOUNCE -> each(line, (i, j, p) -> {
                double s = Math.max(0, Math.sin(t * 4.5 - j * 0.45));
                put(sink, line, i, 0, -s * 3 * k, tone.of(i, pal.at(p)), 1);
            });
            case SHAKING -> {
                long step = (long) Math.floor(t * 18);
                each(line, (i, j, p) -> put(sink, line, i, (noise(step, j) - 0.5) * 1.2 * k, (noise(step, j + 99) - 0.5) * 1.8 * k, tone.of(i, pal.at(p)), 1));
            }
            case GLOWING -> {
                double s = 0.5 + 0.5 * Math.sin(t * 2.4);
                each(line, (i, j, p) -> {
                    int c = tone.of(i, pal.at(p));
                    halo(sink, line, i, 0, 0, c, (0.12 + 0.3 * s) * Math.min(1.6, k));
                    put(sink, line, i, 0, 0, keep ? c : mix(c, 0xFFFFFF, 0.55 * s), 1);
                });
            }
            case GLITCH -> glitch(line, sink, pal, tone, t, k);
            case TYPEWRITER -> typewriter(line, sink, pal, tone, t, n);
            case SHIMMER -> {
                double at = (t * 0.55) % 1.9 * 1.4 - 0.2;
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, shine(keep ? tone.of(i, 0) : mix(pal.at(p), DARK, 0.12), bump(p - at, 0.16) * Math.min(1, 0.5 + k / 2)), 1));
            }
            case FADE -> {
                double low = Math.max(0.2, 0.7 - 0.32 * k);
                double a = low + (1 - low) * (0.5 + 0.5 * Math.sin(t * 2.2));
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, tone.of(i, pal.at(p)), a));
            }
            case BLINKING -> {
                boolean on = frac(t * 1.1) < 0.55;
                each(line, (i, j, p) -> {
                    int c = tone.of(i, pal.at(p));
                    // only the opacity: the colour of the server stays exactly what it is
                    put(sink, line, i, 0, 0, keep ? c : on ? mix(c, 0xFFFFFF, 0.45) : mix(c, DARK, 0.35), on ? 1 : keep ? 0.3 : 0.6);
                });
            }
            case NEON -> neon(line, sink, pal, tone, t, k);
            case CHROMATIC -> {
                double o = (0.7 + 0.5 * Math.sin(t * 2.3)) * k;
                double up = 0.4 * Math.sin(t * 3.1) * k;
                each(line, (i, j, p) -> {
                    sink.glyph(line.glyphs[i], i, (float) (line.x[i] - o), (float) up, argb(0xFF2F4F, 0.6), BELOW);
                    sink.glyph(line.glyphs[i], i, (float) (line.x[i] + o), (float) -up, argb(0x2FD8FF, 0.6), BELOW);
                    put(sink, line, i, 0, 0, keep ? tone.of(i, 0) : mix(pal.at(p), 0xFFFFFF, 0.6), 1);
                });
            }
            case METALLIC -> each(line, (i, j, p) -> {
                double s = Math.sin(p * 9 - t * 2.2) * 0.5 + 0.5 * Math.sin(p * 4 + t * 1.1);
                int c = keep ? tone.of(i, 0) : mix(pal.at(p), 0xB4BCC8, 0.35);
                put(sink, line, i, 0, 0, s > 0 ? mix(c, 0xFFFFFF, s * 0.75) : mix(c, 0x3A4048, -s * 0.42), 1);
            });
            case GOLDEN_SHINE -> {
                double at = frac(t * 0.38) * 1.9 - 0.2;
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, mix(tone.of(i, pal.loop(p * 0.5 + 0.2)), 0xFFFFFF, bump(p - at, 0.12)), 1));
                if (at > 0 && at < 1) {
                    spark(sink, "\u2726", x0 + at * w - 3, -7, 0xFFFBE0, 0.9 * bump(at - 0.5, 0.5));
                }
            }
            case FIRE -> {
                each(line, (i, j, p) -> put(sink, line, i, 0, -0.5 * k * noiseSmooth(t * 9, j),
                        tone.of(i, pal.at(0.15 + 0.8 * noiseSmooth(t * 6, j * 7 + 3))), 1));
                embers(sink, pal, t, k, x0, w, 7);
            }
            case ICE -> {
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, mix(tone.of(i, pal.loop(p * 0.7 + 0.1)), 0xFFFFFF, 0.8 * bump(frac(p * 0.9 - t * 0.25) - 0.5, 0.12)), 1));
                twinkle(sink, "\u2744", 0xD8F4FF, 0xFFFFFF, t * 0.7, k, x0, w, 3);
            }
            case OUTLINE -> {
                double s = 0.5 + 0.5 * Math.sin(t * 2);
                each(line, (i, j, p) -> {
                    int c = keep ? mix(tone.of(i, 0), DARK, 0.72) : mix(pal.loop(p * 0.5 - t * 0.25), DARK, 0.42);
                    for (int d = 0; d < 4; d++) {
                        sink.glyph(line.glyphs[i], i, line.x[i] + (d == 0 ? -1 : d == 1 ? 1 : 0), d == 2 ? -1 : d == 3 ? 1 : 0,
                                argb(c, 0.8 + 0.2 * s), BELOW);
                    }
                    put(sink, line, i, 0, 0, line.colors[i], 1); // a picked colour is for the border
                });
            }
            case RADAR -> {
                double run = frac(t * 0.32);
                double at = run < 0.5 ? run * 2 : 2 - run * 2;
                each(line, (i, j, p) -> {
                    // since the beam came by on its way there or back: the glow stays when it turns round
                    double since = Math.min(frac(run - p / 2), frac(run - 1 + p / 2));
                    double lit = Math.exp(-since * 8);
                    int c = tone.of(i, pal.at(p));
                    put(sink, line, i, 0, 0, mix(mix(c, DARK, 0.42), mix(c, 0xFFFFFF, 0.75), lit), 1);
                });
                sink.glyph("|", -1, (float) (x0 + at * w - 0.5), 0, argb(mix(keep ? line.colors[line.from + (int) Math.round(at * (n - 1))] : pal.at(at), 0xFFFFFF, 0.6), 0.9), ABOVE);
            }
            case BINARY -> {
                double at = frac(t * 0.22) * 1.8 - 0.3;
                long step = (long) Math.floor(t * 12);
                int[] run = {-1, -1};
                each(line, (i, j, p) -> {
                    if (Math.abs(p - at) < 0.06 + 0.17 * k) {
                        run[0] = run[0] < 0 ? i : run[0];
                        run[1] = i + 1;
                    } else {
                        put(sink, line, i, 0, 0, tone.of(i, pal.at(p)), 1);
                    }
                });
                if (run[0] >= 0) {
                    // digits are wider than an i or t: as many as fit in the place of these letters
                    float start = line.x[run[0]];
                    float room = (run[1] < line.x.length ? line.x[run[1]] : line.width) - start;
                    int digits = Math.max(1, (int) ((room + 1.5f) / 6));
                    for (int d = 0; d < digits; d++) {
                        int i = run[0] + d * (run[1] - run[0]) / digits;
                        sink.glyph(noise(step, i) < 0.5 ? "0" : "1", i, start + room * (d + 0.5f) / digits - 2.5f, 0,
                                argb(mix(tone.of(i, pal.at(part(line, i))), 0xFFFFFF, 0.55), 1), MAIN);
                    }
                }
            }
            case MATRIX -> {
                long step = (long) Math.floor(t * 8);
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, mix(tone.of(i, pal.at(p)), 0xFFFFFF, noise(step / 2, j) > 0.8 ? 0.75 : keep ? 0 : 0.1), 1));
                int count = count(7, k);
                for (int s = 0; s < count; s++) {
                    double life = frac(t * 0.6 + noise(s, 1));
                    long turn = (long) Math.floor(t * 0.6 + noise(s, 1));
                    double sx = x0 - 5 + spread(turn, s, count) * (w + 4);
                    for (int tail = 0; tail < 3; tail++) {
                        double y = -13 + life * 24 - tail * 5;
                        double a = Math.sin(Math.PI * life) * (0.95 - tail * 0.28);
                        behind(sink, noise(step + tail, s) < 0.5 ? "0" : "1", sx, y, tail == 0 ? mix(pal.last(), 0xFFFFFF, 0.5) : pal.last(), a);
                    }
                }
            }
            case ELECTRIC -> {
                long step = (long) Math.floor(t * 14);
                boolean surge = noise(step / 3, 5) > 0.55;
                each(line, (i, j, p) -> {
                    boolean hit = surge && noise(step, j) > 0.7;
                    put(sink, line, i, hit ? (noise(step, j + 50) - 0.5) * 1.4 * k : 0, hit ? (noise(step, j + 70) - 0.5) * 1.8 * k : 0,
                            hit ? 0xFFFFFF : tone.of(i, pal.loop(p * 0.5 + t * 0.4)), 1);
                });
                if (surge) {
                    int count = count(4, k);
                    for (int s = 0; s < count; s++) {
                        boolean top = noise(step, s + 20) < 0.5;
                        spark(sink, noise(step, s + 40) < 0.6 ? "\u26a1" : noise(step, s + 41) < 0.5 ? "/" : "\\", x0 - 3 + spread(step, s, count) * (w + 2),
                                top ? -7 - noise(step, s + 9) * 2 : 6 + noise(step, s + 9) * 2, mix(pal.last(), 0xFFFFFF, 0.55), 0.95);
                    }
                }
            }
            case MAGIC -> {
                each(line, (i, j, p) -> put(sink, line, i, 0, Math.sin(t * 2 - j * 0.4) * 0.6 * k, tone.of(i, pal.loop(p * 0.5 - t * 0.2)), 1));
                twinkle(sink, "\u2726", mix(pal.first(), 0xFFFFFF, 0.4), mix(pal.last(), 0xFFFFFF, 0.6), t, k, x0, w, 7);
            }
            case DRAGON -> dragon(line, sink, pal, tone, t, k, x0, w);
            case GALAXY -> {
                int count = count(9, k);
                for (int s = 0; s < count; s++) {
                    double sx = frac((s + noise(s, 3)) / count + t * (0.03 + 0.03 * noise(s, 4)));
                    double a = Math.sin(Math.PI * sx) * (0.45 + 0.55 * Math.sin(t * 3 + s * 2.1));
                    sink.glyph(s % 3 == 0 ? "\u2726" : ".", -1, (float) (x0 - 6 + sx * (w + 10)), (float) (-6 + noise(s, 5) * 11),
                            argb(s % 2 == 0 ? 0xFFFFFF : mix(pal.last(), 0xFFFFFF, 0.5), Math.max(0, a)), BELOW);
                }
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, mix(tone.of(i, pal.loop(p * 0.6 - t * 0.15)), 0xFFFFFF, keep ? 0 : 0.12), 1));
            }
            case HOLOGRAM -> {
                long step = (long) Math.floor(t * 16);
                double a = 0.72 + 0.28 * noise(step, 1);
                double jump = noise(step / 2, 2) > 0.9 ? (noise(step, 3) - 0.5) * 4 * k : 0;
                double scan = frac(t * 0.8);
                each(line, (i, j, p) -> {
                    int ghost = mix(tone.of(i, pal.at(p)), 0xBFF6FF, 0.3);
                    int c = keep ? tone.of(i, 0) : ghost;
                    sink.glyph(line.glyphs[i], i, (float) (line.x[i] + jump + 0.8 * k), 0, argb(ghost, 0.25), BELOW);
                    put(sink, line, i, jump, 0, mix(c, 0xFFFFFF, 0.6 * bump(frac(p * 0.5 + scan) - 0.5, 0.12)), a);
                });
            }
            case SAKURA -> {
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, tone.of(i, pal.loop(p * 0.5 - t * 0.12)), 1));
                fall(sink, "\u2740", 0xFFB3D4, 0xFFFFFF, t * 0.45, k, x0, w, 6, 3);
            }
            case SNOWFALL -> {
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, mix(tone.of(i, pal.at(p)), 0xFFFFFF, keep ? 0 : 0.2), 1));
                fall(sink, "\u2744", 0xFFFFFF, 0xCDEBFF, t * 0.4, k, x0, w, 7, 1.5);
            }
            case SHADOW -> {
                double ox = Math.cos(t * 1.3) * 1.8 * k;
                double oy = 0.9 + Math.sin(t * 1.3) * 0.9 * k;
                each(line, (i, j, p) -> {
                    sink.glyph(line.glyphs[i], i, (float) (line.x[i] + ox), (float) oy, argb(mix(keep ? tone.of(i, 0) : pal.last(), 0, 0.65), 0.75), BELOW);
                    put(sink, line, i, 0, 0, tone.of(i, pal.at(p)), 1);
                });
            }
            case ITERATING -> {
                double at = frac(t * 0.35) * (n + 3) - 1;
                each(line, (i, j, p) -> {
                    double s = bump(j - at, 1.2);
                    put(sink, line, i, 0, -2.4 * k * s, mix(mix(tone.of(i, pal.at(p)), DARK, keep ? 0 : 0.2), 0xFFFFFF, 0.8 * s), 1);
                });
            }
            case FLIPPING -> each(line, (i, j, p) -> {
                double f = frac(t * 0.3 - j * 0.045) * 7; // one flip, then it rests
                // the other side with the other colours comes up while it stands on edge
                int c = ((long) Math.floor(t * 0.3 - j * 0.045) + (f < 0.5 ? 1 : 0) & 1) == 0 ? tone.of(i, pal.at(p)) : tone.of(line.to - 1 - j, pal.at(1 - p));
                if (f < 1) {
                    boolean thin = f > 0.3 && f < 0.7;
                    if (thin) {
                        center(sink, line, i, "|", mix(c, 0xFFFFFF, 0.5), 1);
                        return;
                    }
                    put(sink, line, i, 0, -Math.sin(Math.PI * f) * 1.5 * k, mix(c, DARK, 0.15), 1);
                    return;
                }
                put(sink, line, i, 0, 0, c, 1);
            });
            case AURORA -> each(line, (i, j, p) -> {
                // curtains of light drift against each other
                int c = pal.loop(p * 0.45 + 0.18 * Math.sin(t * 0.7 + p * 3) + t * 0.08);
                double lit = 0.5 + 0.5 * Math.sin(p * 5 - t * 1.3 + 2 * Math.sin(t * 0.5));
                halo(sink, line, i, 0, 0, c, (0.06 + 0.2 * lit) * Math.min(1.6, k));
                put(sink, line, i, 0, 0, mix(mix(c, DARK, 0.3 * (1 - lit)), 0xFFFFFF, 0.25 * lit), 1);
            });
            case HEARTBEAT -> {
                double beat = frac(t * 0.9);
                double s = Math.max(bump(beat - 0.12, 0.11), 0.7 * bump(beat - 0.36, 0.14));
                each(line, (i, j, p) -> {
                    int c = tone.of(i, pal.at(p));
                    halo(sink, line, i, 0, 0, c, 0.4 * s * Math.min(1.6, k));
                    put(sink, line, i, 0, 0, keep ? c : mix(mix(c, DARK, 0.28 * (1 - s)), 0xFFFFFF, 0.5 * s), 1);
                });
            }
            case STRIPES -> {
                long step = (long) Math.floor(t * 3);
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, Math.floorMod(j - step, 4L) < 2 ? pal.first() : pal.last(), 1));
            }
            case LAVA -> each(line, (i, j, p) -> {
                double heat = 0.5 + 0.25 * Math.sin(p * 6 + t * 0.8) + 0.25 * Math.sin(p * 11 - t * 1.3);
                int c = pal.at(1 - heat);
                halo(sink, line, i, 0, 0, c, (0.05 + 0.22 * heat) * Math.min(1.6, k));
                put(sink, line, i, 0, 0, c, 1);
            });
            case OPAL -> each(line, (i, j, p) -> put(sink, line, i, 0, 0,
                    mix(hue(p * 0.5 + 0.25 * Math.sin(t * 0.6) + t * 0.06), 0xFFFFFF, 0.45 + 0.25 * Math.sin(p * 8 - t * 1.6)), 1));
            case DISCO -> {
                long step = (long) Math.floor(t * 3.5);
                each(line, (i, j, p) -> {
                    int c = hue(noise(step, j));
                    halo(sink, line, i, 0, 0, c, 0.22 * noise(step, j + 60) * Math.min(1.6, k));
                    put(sink, line, i, 0, 0, c, 1);
                });
            }
            case HEARTS -> {
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, tone.of(i, pal.loop(p * 0.5 - t * 0.12)), 1));
                rise(sink, new String[] {"\u2665"}, 0xFF5C8A, 0xFFB3CB, t * 0.42, k, x0, w, 6, 2.5);
            }
            case NOTES -> {
                // the letters nod in time, every other one
                double nod = Math.pow(Math.abs(Math.sin(t * 3)), 3) * 1.2 * k;
                boolean odd = ((long) Math.floor(t * 3 / Math.PI) & 1) == 0;
                each(line, (i, j, p) -> put(sink, line, i, 0, (j & 1) == 0 == odd ? -nod : 0, tone.of(i, pal.at(p)), 1));
                rise(sink, new String[] {"\u266a", "\u266b"}, mix(pal.first(), 0xFFFFFF, 0.35), mix(pal.last(), 0xFFFFFF, 0.35), t * 0.38, k, x0, w, 5, 3);
            }
            case BUBBLES -> {
                each(line, (i, j, p) -> put(sink, line, i, 0, Math.sin(t * 1.6 - j * 0.5) * 0.7 * k, tone.of(i, pal.at(p)), 1));
                rise(sink, new String[] {"\u00b0", "o", "."}, mix(pal.first(), 0xFFFFFF, 0.5), mix(pal.last(), 0xFFFFFF, 0.6), t * 0.5, k, x0, w, 8, 1.5);
            }
            case RAIN -> {
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, tone.of(i, pal.at(p)), 1));
                fall(sink, "'", mix(pal.last(), 0xFFFFFF, 0.45), mix(pal.first(), 0xFFFFFF, 0.45), t * 1.5, k, x0, w, 10, 0);
            }
            case CONFETTI -> {
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, tone.of(i, pal.at(p)), 1));
                int count = count(12, k);
                for (int s = 0; s < count; s++) {
                    double u = t * (0.35 + 0.2 * noise(s, 2)) + noise(s, 1);
                    double life = frac(u);
                    long turn = (long) Math.floor(u);
                    behind(sink, s % 3 == 0 ? "\u2666" : s % 3 == 1 ? "\u2022" : ".", x0 - 5 + spread(turn, s, count) * (w + 5) + Math.sin(life * 9 + s) * 2,
                            -12 + life * 22, hue(noise(turn, s + 30)), Math.min(1, Math.sin(Math.PI * life) * 1.6));
                }
            }
            case ORBIT -> {
                each(line, (i, j, p) -> put(sink, line, i, 0, 0, tone.of(i, pal.at(p)), 1));
                int count = count(3, k);
                for (int s = 0; s < count; s++) {
                    // each with a short tail; in front of the name on one half of the way, behind it on the other
                    for (int tail = 0; tail < 4; tail++) {
                        double a = t * 1.7 + s * 2 * Math.PI / count - tail * 0.16;
                        double depth = Math.sin(a);
                        sink.glyph(tail == 0 ? "\u2726" : ".", -1, (float) (x0 + w / 2 + Math.cos(a) * (w / 2 + 6) - (tail == 0 ? 4 : 1)), (float) (depth * 4),
                                argb(mix(pal.loop(s / (double) count), 0xFFFFFF, 0.5), (0.7 + 0.3 * depth) * (1 - tail * 0.24)), depth > 0 ? ABOVE : BELOW);
                    }
                }
            }
            case PENDULUM -> each(line, (i, j, p) -> {
                double s = Math.sin(t * 2.4 - j * 0.07);
                put(sink, line, i, s * 2.6 * k, -s * s * 1.2 * k, tone.of(i, pal.at(p)), 1);
            });
            case BREATHING -> {
                double wide = Math.min(0.14 * k, 14 / w) * (0.5 - 0.5 * Math.cos(t * 2));
                each(line, (i, j, p) -> put(sink, line, i, (line.x[i] - x0 - w / 2 + 3) * wide, 0, tone.of(i, pal.at(p)), 1));
            }
            case ASSEMBLE -> {
                double phase = frac(t * 0.17);
                long turn = (long) Math.floor(t * 0.17);
                each(line, (i, j, p) -> {
                    // every letter flies on a way of its own, one a little after the other
                    double off = phase < 0.3 ? 1 - (phase - p * 0.1) / 0.18 : (phase - 0.82 - p * 0.05) / 0.13;
                    off = Math.max(0, Math.min(1, off));
                    off = off * off;
                    put(sink, line, i, (noise(turn, j) - 0.5) * 16 * k * off, (noise(turn, j + 40) - 0.5) * 14 * k * off, tone.of(i, pal.at(p)), 1 - 0.9 * off);
                });
            }
            case DECODE -> {
                double phase = frac(t * 0.16);
                long step = (long) Math.floor(t * 14);
                double done = phase < 0.45 ? phase / 0.45 * (n + 1) : n + 9;
                each(line, (i, j, p) -> {
                    int c = tone.of(i, pal.at(p));
                    if (j < Math.floor(done) && phase < 0.95) {
                        put(sink, line, i, 0, 0, mix(c, 0xFFFFFF, 0.8 * bump(done - 1 - j, 1.5)), 1);
                    } else {
                        int at = (int) (noise(step, j) * CODE.length());
                        center(sink, line, i, CODE.substring(at, at + 1), mix(c, DARK, 0.3), 1);
                    }
                });
            }
            case MIDNIGHT -> {
                // the night sky, gold glitter flashes in it
                long step = (long) Math.floor(t * 6);
                each(line, (i, j, p) -> {
                    int c = pal.loop(p * 0.5 - t * 0.06);
                    double g = Math.max(noise(step, j) > 1 - 0.14 * k ? 1 - frac(t * 6) * 0.5 : 0, noise(step - 1, j) > 1 - 0.14 * k ? 0.5 - frac(t * 6) * 0.5 : 0);
                    halo(sink, line, i, 0, 0, mix(c, 0xFFD25A, g), 0.1 + 0.3 * g);
                    put(sink, line, i, 0, 0, mix(c, 0xFFE08A, g), 1);
                });
            }
            case FIREWORK_GLOW -> each(line, (i, j, p) -> {
                int c = keep ? tone.of(i, 0) : mix(pal.at(p), DARK, 0.18);
                double most = 0;
                for (int s = 0; s < 3; s++) {
                    double u = t * 0.55 + s / 3.0;
                    long turn = (long) Math.floor(u);
                    double lit = Math.min(1, 1.7 * flash(p, noise(turn, s), frac(u) * 1.3));
                    c = mix(c, mix(hue(noise(turn, s + 30)), 0xFFFFFF, 0.25), lit);
                    most = Math.max(most, lit);
                }
                halo(sink, line, i, 0, 0, c, 0.42 * most * Math.min(1.6, k));
                put(sink, line, i, 0, 0, mix(c, 0xFFFFFF, 0.35 * most), 1);
            });
            case FIREWORKS -> fireworks(line, sink, pal, tone, t, k, x0, w);
            case SPARKLER -> sparkler(line, sink, pal, tone, t, k, x0, w);
            case COUNTDOWN -> countdown(line, sink, pal, tone, t, k, x0, w);
            case CHAMPAGNE -> champagne(line, sink, pal, tone, t, k, x0, w);
            case NEW_YEAR -> newYear(line, sink, pal, tone, t, k, x0, w);
        }
    }

    // --- longer effects

    /** Letters light up where something bursts: how much, for one that goes off at {@code at} (0 to 1 along the name). */
    private static double flash(double p, double at, double life) {
        return life < 0 || life > 1 ? 0 : bump(Math.abs(p - at) - life * 0.5, 0.28) * (1 - life) * (1 - life);
    }

    /** Rockets rise behind the name and burst above it; their light falls on the letters. */
    private static void fireworks(Line line, Sink sink, Palette pal, Tone tone, double t, double k, float x0, float w) {
        int count = count(3, k);
        double[] life = new double[count];
        double[] at = new double[count];
        int[] color = new int[count];
        for (int s = 0; s < count; s++) {
            double u = t * 0.42 + s / (double) count;
            long turn = (long) Math.floor(u);
            life[s] = frac(u);
            at[s] = spread(turn, s, count);
            color[s] = hue(noise(turn, s + 30));
            double x = x0 + at[s] * w;
            double top = -10 - 3 * noise(turn, s + 60);
            if (life[s] < 0.32) {
                double up = life[s] / 0.32;
                double y = 9 + (top - 9) * (1 - (1 - up) * (1 - up));
                behind(sink, "\u2022", x - 1, y, 0xFFF3C4, 1);
                behind(sink, ".", x - 1, y + 3, color[s], 0.7);
                continue;
            }
            double out = (life[s] - 0.32) / 0.68;
            double r = 8.5 * (1 - Math.pow(1 - out, 3));
            if (out < 0.2) {
                behind(sink, "\u2726", x - 4, top, 0xFFFFFF, 1 - out * 5);
            }
            for (int i = 0; i < 9; i++) {
                double a = Math.PI * 2 * i / 9 + turn;
                behind(sink, i % 3 == 0 ? "\u2726" : "\u2022", x - (i % 3 == 0 ? 4 : 1) + Math.cos(a) * r, top + Math.sin(a) * r * 0.75 + out * out * 5, i % 2 == 0 ? color[s] : mix(color[s], 0xFFFFFF, 0.5),
                        (1 - out) * 1.2);
            }
        }
        each(line, (i, j, p) -> {
            int c = tone.of(i, pal.at(p));
            for (int s = 0; s < count; s++) {
                double lit = Math.min(1, 1.6 * flash(p, at[s], (life[s] - 0.32) / 0.5));
                c = mix(c, mix(color[s], 0xFFFFFF, 0.45), lit);
            }
            put(sink, line, i, 0, 0, c, 1);
        });
    }

    /** A sparkler burns along the name like a fuse and leaves the letters glowing. */
    private static void sparkler(Line line, Sink sink, Palette pal, Tone tone, double t, double k, float x0, float w) {
        double phase = frac(t * 0.2);
        double burn = phase / 0.55 * 1.04 - 0.02;
        double out = Math.max(0, (phase - 0.9) / 0.1);
        each(line, (i, j, p) -> {
            double behind = burn - p;
            double heat = behind < 0 ? 0 : Math.exp(-behind * 5) * (1 - out);
            int c = tone.of(i, pal.at(p));
            double lit = behind < 0 ? 0 : 1 - out;
            halo(sink, line, i, 0, 0, mix(c, 0xFFB52E, heat), 0.3 * heat * Math.min(1.6, k));
            put(sink, line, i, 0, 0, mix(mix(c, DARK, 0.55 * (1 - lit)), 0xFFF6D8, 0.85 * heat), 1);
        });
        if (burn < 1.02) {
            long step = (long) Math.floor(t * 18);
            double x = x0 + burn * w;
            double y = Math.sin(burn * 14);
            for (int s = 0; s < count(12, k); s++) {
                double a = noise(step, s) * Math.PI * 2;
                double r = 2 + 7 * noise(step, s + 40);
                spark(sink, s % 3 == 0 ? "\u2022" : ".", x - 1 + Math.cos(a) * r, y + Math.sin(a) * r, s % 2 == 0 ? 0xFFE9A8 : mix(pal.last(), 0xFFFFFF, 0.4), 1.1 - r / 10);
            }
            spark(sink, "\u2726", x - 4, y, 0xFFFFFF, 1);
        }
    }

    /** Three, two, one: then the name goes off. */
    private static void countdown(Line line, Sink sink, Palette pal, Tone tone, double t, double k, float x0, float w) {
        double at = t % 8.5;
        long turn = (long) Math.floor(t / 8.5);
        double since = at - 3;
        each(line, (i, j, p) -> {
            int c = tone.of(i, pal.at(p));
            if (since < 0) {
                double tick = bump(frac(at) - 0.05, 0.25);
                put(sink, line, i, 0, 0, mix(mix(c, DARK, 0.6), c, 0.5 * tick), 0.75);
                return;
            }
            double bang = Math.exp(-since * 3.2);
            put(sink, line, i, (p - 0.5) * 7 * k * bang, -Math.abs(Math.sin(since * 7)) * 4 * k * bang, mix(c, 0xFFFFFF, bang), Math.min(1, (8.5 - at) * 4 + 0.75));
        });
        double mid = x0 + w / 2;
        if (since < 0) {
            double go = frac(at);
            sink.glyph(String.valueOf(3 - (int) at), -1, (float) (mid - 3), (float) (-10 - 2.5 * Math.max(0, 1 - go * 6)),
                    argb(mix(0xFFFFFF, pal.loop(at / 3), go), Math.min(1, (1 - go) * 2.5)), ABOVE);
            return;
        }
        double life = since / 1.6;
        for (int s = 0; s < count(16, k) && life < 1; s++) {
            double a = Math.PI * 2 * s / count(16, k) + turn;
            double far = 1 - Math.pow(1 - life, 3);
            spark(sink, s % 3 == 0 ? "\u2726" : "\u2022", mid - 2 + Math.cos(a) * far * Math.min(w / 2 + 12, 50) * (0.7 + 0.3 * noise(turn, s)),
                    Math.sin(a) * far * 12 + life * life * 6, hue(noise(turn, s + 20)), (1 - life) * 1.3);
        }
    }

    /** The cork pops, the letters jump and the bubbles rise. */
    private static void champagne(Line line, Sink sink, Palette pal, Tone tone, double t, double k, float x0, float w) {
        double at = t % 6;
        double mid = x0 + w / 2;
        each(line, (i, j, p) -> {
            double s = at - Math.abs(p - 0.5) * 0.7; // from the middle outwards
            double jump = s < 0 || s > 0.6 ? 0 : Math.sin(s / 0.6 * Math.PI) * 4 * k;
            double fizz = 0.5 + 0.5 * Math.sin(p * 9 - t * 2.4);
            put(sink, line, i, 0, -jump + Math.sin(t * 1.8 - j * 0.5) * 0.4 * k, tone.of(i, mix(pal.loop(p * 0.5 - t * 0.1), 0xFFFFFF, 0.45 * fizz * fizz)), 1);
        });
        double life = at / 1.3;
        int count = count(13, k);
        for (int s = 0; s < count && life < 1; s++) {
            double side = (s + 0.5) / count * 2 - 1;
            double up = 9 + 9 * noise(s, 5);
            spark(sink, s % 2 == 0 ? "\u2022" : ".", mid - 1 + side * Math.min(34, w * 0.6) * life, -5 - up * 4 * life * (1 - life) + 8 * life * life, s % 3 == 0 ? 0xFFFFFF : pal.last(), (1 - life) * 1.5);
        }
        rise(sink, new String[] {"\u00b0", ".", "o"}, 0xFFF9E0, pal.last(), t * 0.55, k, x0, w, 9, 1);
    }

    /** Now and then the name makes way for the new year. */
    private static void newYear(Line line, Sink sink, Palette pal, Tone tone, double t, double k, float x0, float w) {
        double at = t % 8;
        each(line, (i, j, p) -> {
            double gone = Math.max(0, Math.min(1, at < 6.5 ? (at - 4.2 - p * 0.35) / 0.3 : 1 - (at - 7.2 - p * 0.35) / 0.3));
            if (gone < 1) {
                put(sink, line, i, 0, (at < 6.5 ? 7 : -7) * gone * gone, tone.of(i, pal.at(p)), 1 - gone);
            }
        });
        String year = w < 23 ? Fireworks.YEAR.substring(2) : Fireworks.YEAR; // not wider than the name
        double left = x0 + w / 2 - year.length() * 3;
        for (int d = 0; d < year.length(); d++) {
            double in = Math.max(0, Math.min(1, (at - 4.6 - d * 0.12) / 0.3));
            double out = Math.max(0, Math.min(1, (at - 7 - d * 0.08) / 0.25));
            if (in <= 0 || out >= 1) {
                continue;
            }
            double shine = bump(at - 5.6 - d * 0.12, 0.25);
            float y = (float) (-8 * (1 - in) * (1 - in) - 1.6 * Math.sin(in * Math.PI) * k + 7 * out * out);
            sink.glyph(year.substring(d, d + 1), -1, (float) (left + d * 6), y, argb(mix(mix(0xFFD25A, 0xFFF3BF, d / 3.0), 0xFFFFFF, shine), in * (1 - out)), MAIN);
        }
        double seen = Math.min(1, Math.min((at - 4.8) * 3, (7.2 - at) * 3));
        for (int s = 0; s < count(8, k) && seen > 0; s++) {
            double u = t * 1.1 + noise(s, 1);
            long turn = (long) Math.floor(u);
            double a = noise(turn, s) * Math.PI * 2;
            behind(sink, s % 2 == 0 ? "\u2726" : "\u2022", x0 + w / 2 - 3 + Math.cos(a) * (15 + 6 * noise(turn, s + 9)), Math.sin(a) * 10, hue(noise(turn, s + 20)), Math.sin(Math.PI * frac(u)) * seen);
        }
    }

    private static void glitch(Line line, Sink sink, Palette pal, Tone tone, double t, double k) {
        double phase = frac(t * 0.45);
        boolean burst = phase < 0.16 || phase > 0.62 && phase < 0.7;
        long step = (long) Math.floor(t * 20);
        each(line, (i, j, p) -> {
            int c = tone.of(i, pal.at(p));
            if (!burst) {
                put(sink, line, i, 0, 0, c, 1);
                return;
            }
            double slice = noise(step / 2, j / 3) > 0.5 ? (noise(step, j / 3) - 0.5) * 5 * k : 0;
            sink.glyph(line.glyphs[i], i, (float) (line.x[i] + slice - 1.2 * k), 0, argb(0xFF2458, 0.55), BELOW);
            sink.glyph(line.glyphs[i], i, (float) (line.x[i] + slice + 1.2 * k), 0, argb(0x24F0FF, 0.55), BELOW);
            if (noise(step, j + 11) < 0.22 * Math.min(2, k)) {
                center(sink, line, i, GLITCH[(int) (noise(step, j + 31) * GLITCH.length)], 0xFFFFFF, 1);
            } else {
                put(sink, line, i, slice, 0, mix(c, 0xFFFFFF, 0.25), 1);
            }
        });
    }

    private static void typewriter(Line line, Sink sink, Palette pal, Tone tone, double t, int n) {
        double typing = n / 7.0;
        double hold = 3.2;
        double erase = n / 20.0;
        double cycle = t % (typing + hold + erase + 0.5);
        int shown;
        if (cycle < typing) {
            shown = (int) (cycle * 7) + 1;
        } else if (cycle < typing + hold) {
            shown = n;
        } else {
            shown = Math.max(0, n - (int) ((cycle - typing - hold) * 20) - 1);
        }
        int last = Math.min(n, shown);
        each(line, (i, j, p) -> {
            if (j < last) {
                put(sink, line, i, 0, 0, tone.of(i, pal.at(p)), 1);
            }
        });
        boolean writing = cycle < typing || cycle > typing + hold;
        if (writing || frac(t * 1.4) < 0.5) {
            int at = line.from + last;
            float x = at < line.x.length ? line.x[at] : line.width;
            int c = pal.keeps ? line.colors[Math.max(line.from, at - 1)] : mix(pal.last(), 0xFFFFFF, 0.4);
            sink.glyph("_", -1, x, 0, argb(c, 1), MAIN);
        }
    }

    private static void neon(Line line, Sink sink, Palette pal, Tone tone, double t, double k) {
        long step = (long) Math.floor(t * 15);
        boolean flicker = noise(step / 12, 8) > 0.6 && noise(step, 9) > 0.55;
        each(line, (i, j, p) -> {
            boolean broken = noise(step / 40, j + 13) > 0.88 && noise(step, j) > 0.4;
            double on = broken ? 0.15 : flicker ? 0.5 : 1;
            int c = tone.of(i, pal.at(p));
            halo(sink, line, i, 0, 0, c, 0.26 * on * on * Math.min(1.6, k));
            put(sink, line, i, 0, 0, mix(mix(c, DARK, 0.5), pal.keeps ? c : mix(c, 0xFFFFFF, 0.6), on), 1);
        });
    }

    /** A small flame flies along the name and leaves it glowing. */
    private static void dragon(Line line, Sink sink, Palette pal, Tone tone, double t, double k, float x0, float w) {
        double run = frac(t * 0.24) * 1.6 - 0.15;
        double cool = Math.max(0, Math.min(1, (1.45 - run) / 0.35)); // cold again before the next flight
        each(line, (i, j, p) -> {
            double behind = run - p;
            double heat = behind < 0 ? 0 : Math.exp(-behind * 2.6) * cool;
            int c = mix(tone.of(i, 0xC9502F), pal.at(0.9 - 0.8 * heat + 0.15 * noiseSmooth(t * 8, j)), (tone == OWN ? 0.35 : 0) + 0.65 * heat);
            put(sink, line, i, 0, -heat * 0.8 * k * noiseSmooth(t * 10, j + 4), c, 1);
        });
        if (run < 1.12) {
            double hx = x0 + run * w;
            double hy = -7 + Math.sin(run * 9) * 2;
            double seen = Math.min(1, Math.min((run + 0.15) / 0.1, (1.12 - run) / 0.1));
            double trail = Math.min(12, 0.3 * w);
            int tail = count(10, k);
            for (int s = tail; s >= 0; s--) {
                double back = s / (double) tail;
                double ty = -7 + Math.sin((run - back * trail / w) * 9) * 2 + (noiseSmooth(t * 12, s) - 0.5) * 2 * back;
                spark(sink, back < 0.6 ? "\u2022" : ".", hx - back * trail - 1, ty, pal.at(back), (1 - back * 0.85) * seen);
            }
            spark(sink, "\u2726", hx - 2, hy, 0xFFF6C8, seen);
        }
    }

    // --- particles

    private static int count(int normal, double k) {
        return Math.max(1, (int) Math.round(normal * k));
    }

    private static void embers(Sink sink, Palette pal, double t, double k, float x0, float w, int amount) {
        int count = count(amount, k);
        for (int s = 0; s < count; s++) {
            double u = t * (0.7 + 0.4 * noise(s, 2)) + noise(s, 1);
            double life = frac(u);
            double sx = x0 - 2 + spread((long) Math.floor(u), s, count) * w + Math.sin(life * 6 + s) * 1.5;
            spark(sink, s % 3 == 0 ? "\u2022" : ".", sx, -4 - life * 9, pal.at(life), Math.min(1, life * 6) * (1 - life) * 1.1);
        }
    }

    private static void twinkle(Sink sink, String glyph, int a, int b, double t, double k, float x0, float w, int amount) {
        int count = count(amount, k);
        for (int s = 0; s < count; s++) {
            double u = t * 0.55 + noise(s, 1);
            double life = frac(u);
            long turn = (long) Math.floor(u);
            double sx = x0 - 6 + spread(turn, s, count) * (w + 6);
            double y = ((s + turn & 1) == 0 ? -7 : 7) + noise(turn, s + 90) * 2 - life * 3;
            behind(sink, glyph, sx, y, s % 2 == 0 ? a : b, Math.sin(Math.PI * life) * 0.95);
        }
    }

    private static void fall(Sink sink, String glyph, int a, int b, double t, double k, float x0, float w, int amount, double sway) {
        int count = count(amount, k);
        for (int s = 0; s < count; s++) {
            double u = t * (0.8 + 0.4 * noise(s, 2)) + noise(s, 1);
            double life = frac(u);
            double sx = x0 - 6 + spread((long) Math.floor(u), s, count) * (w + 6) + Math.sin(life * 5 + s) * sway;
            behind(sink, glyph, sx, -12 + life * 22, s % 2 == 0 ? a : b, Math.min(1, Math.sin(Math.PI * life) * 1.4) * 0.9);
        }
    }

    /** The other way round: up from below the name. */
    private static void rise(Sink sink, String[] glyphs, int a, int b, double t, double k, float x0, float w, int amount, double sway) {
        int count = count(amount, k);
        for (int s = 0; s < count; s++) {
            double u = t * (0.8 + 0.4 * noise(s, 2)) + noise(s, 1);
            double life = frac(u);
            double sx = x0 - 6 + spread((long) Math.floor(u), s, count) * (w + 6) + Math.sin(life * 5 + s) * sway;
            behind(sink, glyphs[s % glyphs.length], sx, 9 - life * 21, s % 2 == 0 ? a : b, Math.min(1, Math.sin(Math.PI * life) * 1.4) * 0.9);
        }
    }

    // --- drawing helpers

    private interface Each {
        /** @param i place in the line, {@code j} in the animated part, {@code p} from 0 to 1 along it */
        void at(int i, int j, double p);
    }

    private static void each(Line line, Each e) {
        for (int i = line.from; i < line.to; i++) {
            e.at(i, i - line.from, part(line, i));
        }
    }

    private static double part(Line line, int i) {
        return line.to - line.from < 2 ? 0 : (i - line.from) / (double) (line.to - line.from - 1);
    }

    private static void put(Sink sink, Line line, int i, double dx, double dy, int rgb, double alpha) {
        sink.glyph(line.glyphs[i], i, (float) (line.x[i] + dx), (float) dy, argb(rgb, alpha), MAIN);
    }

    /** Another character in the middle of the place of character {@code i} (digits are 6 px wide, "|" is 2). */
    private static void center(Sink sink, Line line, int i, String glyph, int rgb, double alpha) {
        float cell = (i + 1 < line.x.length ? line.x[i + 1] : line.width) - line.x[i];
        float own = glyph.equals("|") || glyph.equals("!") ? 2 : 6;
        sink.glyph(glyph, i, line.x[i] + (cell - own) / 2, 0, argb(rgb, alpha), MAIN);
    }

    private static void halo(Sink sink, Line line, int i, double dx, double dy, int rgb, double alpha) {
        for (int d = 0; d < 4; d++) {
            sink.glyph(line.glyphs[i], i, (float) (line.x[i] + dx + (d == 0 ? -1 : d == 1 ? 1 : 0)), (float) (dy + (d == 2 ? -1 : d == 3 ? 1 : 0)),
                    argb(rgb, alpha), BELOW);
        }
    }

    private static void spark(Sink sink, String glyph, double x, double y, int rgb, double alpha) {
        if (alpha > 0.05) {
            sink.glyph(glyph, -1, (float) x, (float) y, argb(rgb, alpha), ABOVE);
        }
    }

    /** A spark behind the name, faint where it is: the letters stay readable. */
    private static void behind(Sink sink, String glyph, double x, double y, int rgb, double alpha) {
        double a = alpha * (0.4 + 0.6 * Math.min(1, Math.abs(y) / 8));
        if (a > 0.05) {
            sink.glyph(glyph, -1, (float) x, (float) y, argb(rgb, a), BELOW);
        }
    }

    // --- numbers

    private static int argb(int rgb, double alpha) {
        return (int) Math.round(Math.max(0, Math.min(1, alpha)) * 255) << 24 | rgb & 0xFFFFFF;
    }

    static int mix(int a, int b, double t) {
        double u = Math.max(0, Math.min(1, t));
        int r = (int) Math.round((a >> 16 & 255) + ((b >> 16 & 255) - (a >> 16 & 255)) * u);
        int g = (int) Math.round((a >> 8 & 255) + ((b >> 8 & 255) - (a >> 8 & 255)) * u);
        int l = (int) Math.round((a & 255) + ((b & 255) - (a & 255)) * u);
        return r << 16 | g << 8 | l;
    }

    /** Light on a letter: towards white, on a letter that is nearly white already a soft shade instead. */
    private static int shine(int rgb, double amount) {
        boolean bright = Math.min(rgb >> 16 & 255, Math.min(rgb >> 8 & 255, rgb & 255)) >= 0xC0;
        return bright ? mix(rgb, 0x7C8AA0, 0.7 * amount) : mix(rgb, 0xFFFFFF, amount);
    }

    private static int hue(double h) {
        return java.awt.Color.HSBtoRGB((float) frac(h), 0.72f, 1) & 0xFFFFFF;
    }

    private static double frac(double v) {
        return v - Math.floor(v);
    }

    /** 1 at 0, falling softly to 0 at {@code width} on both sides. */
    private static double bump(double d, double width) {
        double u = Math.abs(d) / width;
        return u >= 1 ? 0 : 0.5 + 0.5 * Math.cos(Math.PI * u);
    }

    /** The same "random" number (0 to 1) for the same place and step. */
    private static double noise(long step, long salt) {
        long h = step * 0x9E3779B97F4A7C15L ^ (salt + 0x632BE59BD9B4E019L) * 0xC2B2AE3D27D4EB4FL;
        h ^= h >>> 32;
        h *= 0xD6E8FEB86659FD93L;
        h ^= h >>> 29;
        return (h >>> 11) * 0x1.0p-53;
    }

    /** A place from 0 to 1 for particle {@code s} of {@code count}: random, but not two in the same spot. */
    private static double spread(long turn, int s, int count) {
        return (s + noise(turn, s)) / count;
    }

    private static double noiseSmooth(double t, long salt) {
        long i = (long) Math.floor(t);
        double f = t - i;
        f = f * f * (3 - 2 * f);
        return noise(i, salt) * (1 - f) + noise(i + 1, salt) * f;
    }
}
