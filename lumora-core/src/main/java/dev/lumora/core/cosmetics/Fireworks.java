package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.model.CosmeticMesh;
import dev.lumora.core.cosmetics.model.MeshBuilder;
import dev.lumora.core.cosmetics.model.SparkMesh;

import java.util.Locale;

/**
 * Cosmetics made of fireworks and other light ({@link Auras}): works out where every spark of one worn cosmetic is at a moment and draws it into a
 * {@link SparkMesh}. A definition names what it is with {@code "sparks": "wings"}; with a model of its own the sparks come
 * on top of that ({@link Kind#BACKPACK}). The colours are the columns of the texture, one texture per style, so all of
 * them share the same few pictures.
 * <p>
 * Everything follows from the time, only the trail remembers where it was left in the world. Places as in {@link SparkMesh}.
 */
final class Fireworks {
    /** The year the sparks write. */
    static final String YEAR = "2027";

    /** What the sparks are; the box is about where they are (pixels, for its middle when the player makes it larger). */
    enum Kind {
        /** Two wings of sparks. */
        WINGS(AttachPoint.BODY, 6, 30),
        /** A ring of sparks with the year above it. */
        HALO(AttachPoint.HEAD, 33, 40),
        /** Rockets rise and burst all around the player. */
        AURA(AttachPoint.ROOT, 0, 36),
        /** Fountains and spinning wheels on the ground while the player stands. */
        GROUND(AttachPoint.ROOT, 0, 10),
        /** Sparks and small rockets where the player went. */
        TRAIL(AttachPoint.ROOT, 0, 8),
        /** Two rockets race around the player. */
        ROCKETS(AttachPoint.ROOT, 4, 28),
        /** Rockets start from the bones {@code spark_0} ... of a model on the back. */
        BACKPACK(AttachPoint.BODY, 10, 30),
        /** The bones {@code spark_0} ... at the ends of a pet's feathers. */
        FAN(AttachPoint.ROOT, 0, 16),
        /** A jet out of the bones {@code spark_0} ..., bubbles under water. */
        JET(AttachPoint.ROOT, 0, 16),
        /** Bands of wind around the player. */
        WIND(AttachPoint.ROOT, 0, 34),
        /** Wind, and small balls of air that burst. */
        GUST(AttachPoint.ROOT, 0, 34),
        /** Flames at the bones {@code spark_0} ... and embers around the player. */
        EMBERS(AttachPoint.ROOT, 0, 34),
        /** Lightning jumps around the player, more of it when running. */
        LIGHTNING(AttachPoint.ROOT, 0, 34),
        /** Rings of sound, bars and notes to a beat. */
        SOUND(AttachPoint.ROOT, 0, 34),
        /** A glowing puddle with bubbles that burst. */
        TOXIC(AttachPoint.ROOT, 0, 10),
        /** The fuse {@code spark_0} of a pet that goes off now and then. */
        POP(AttachPoint.ROOT, 0, 16);

        final AttachPoint attach;
        final float low;
        final float high;

        Kind(AttachPoint attach, float low, float high) {
            this.attach = attach;
            this.low = low;
            this.high = high;
        }

        static Kind of(String name) {
            for (Kind k : values()) {
                if (k.name().toLowerCase(Locale.ROOT).equals(name)) {
                    return k;
                }
            }
            return null;
        }
    }

    /** The variant whose colours run through the whole rainbow. */
    static final String RGB = "rgb";
    private static final String TEXTURE = "lumora:textures/cosmetics/firework";
    /** The style whose texture has no name of its own. */
    private static final String FIRST = "gold";

    /** The sparks in the colours of this variant. */
    static String texture(String variant) {
        return variant == null || variant.equals(FIRST) ? TEXTURE + ".png" : TEXTURE + "_" + variant + ".png";
    }

    /** What the sparks need to know about the moment they are drawn at. */
    static final class Moment {
        /** The clock of the cosmetic (seconds). */
        double time;
        PlayerInput in;
        EmotePose pose;
        /** In a menu: the player stands in front of nothing. */
        boolean still;
        /** Where the viewer is, from the direction the body looks in (radians, clockwise from above). */
        double viewer;
        /** The model the sparks belong to, in its pose of this frame. */
        MeshBuilder model;
        String variant;
        /** Under water. */
        boolean wet;
    }

    /** How a rocket bursts. */
    enum Shape { BALL, RING, WILLOW, STAR, HEART, PALM }

    private static final Shape[] ANY = {Shape.BALL, Shape.RING, Shape.WILLOW, Shape.BALL, Shape.STAR, Shape.PALM};
    private static final double TAU = Math.PI * 2;

    private final Kind kind;
    private final SparkMesh out;
    private int[] ends;
    private double last = Double.NaN;
    /** 0 while the player moves, 1 after standing for a moment. */
    private double rest;
    /** How far the wings are turned back and how far down (radians). */
    private double fold = 0.45;
    private double droop;
    private Trail trail;
    // the frame being drawn
    private double t;
    private Shape[] shapes = ANY;
    private float face;

    Fireworks(Kind kind) {
        this.kind = kind;
        this.out = new SparkMesh(kind.attach);
    }

    CosmeticMesh build(Moment m) {
        t = m.time;
        double dt = Double.isNaN(last) ? 0 : Math.max(0, Math.min(0.2, t - last));
        last = t;
        out.begin(RGB.equals(m.variant) ? (int) Math.floor(t * 6) : 0);
        shapes = shapes(m.variant);
        face = (float) m.viewer;
        switch (kind) {
            case WINGS -> wings(m, dt);
            case HALO -> halo(m);
            case AURA -> aura(m);
            case GROUND -> ground(m, dt);
            case TRAIL -> trail(m);
            case ROCKETS -> rockets();
            case BACKPACK -> backpack(m);
            case FAN -> fan(m);
            case JET -> jet(m);
            default -> Auras.draw(kind, out, t, m, ends(m.model));
        }
        return out.mesh();
    }

    /** Some styles have a favourite: golden rain, silver stars, pink hearts. */
    private static Shape[] shapes(String variant) {
        return switch (variant == null ? "" : variant) {
            case "gold", "sunset" -> new Shape[] {Shape.WILLOW, Shape.PALM, Shape.WILLOW, Shape.BALL};
            case "silver", "cyan" -> new Shape[] {Shape.STAR, Shape.BALL, Shape.RING};
            case "pink", "candy" -> new Shape[] {Shape.HEART, Shape.BALL, Shape.HEART, Shape.RING};
            case "red" -> new Shape[] {Shape.BALL, Shape.HEART, Shape.PALM};
            case "galaxy", "purple" -> new Shape[] {Shape.RING, Shape.STAR, Shape.BALL};
            default -> ANY;
        };
    }

    // --- worn by the player

    /** The long feathers of a wing, and the two rows of shorter ones that cover where they start. */
    private static final int LONG = 11;
    private static final int COVER = 9;
    private static final int SMALL = 8;

    private void wings(Moment m, double dt) {
        PlayerInput in = m.in;
        boolean spread = !m.still && (in.gliding || !in.onGround);
        double wantFold = m.still ? 0.42 : in.sneaking ? 1.0 : spread ? 0.12 : in.groundSpeed > 0.2f ? 0.75 : 0.42;
        double wantDroop = !m.still && in.sneaking ? 0.35 : 0;
        double soft = 1 - Math.exp(-7 * dt);
        fold += (wantFold - fold) * soft;
        droop += (wantDroop - droop) * soft;
        double beat = spread && !in.gliding ? 7 : 1.9;
        double wave = Math.sin(t * beat);
        double back = fold + 0.13 * wave;
        double down = droop + 0.07 + (spread && !in.gliding ? 0.2 : 0.05) * (1 - Math.sin(t * beat - 0.9));
        for (int side = -1; side <= 1; side += 2) {
            for (int f = 0; f < LONG; f++) {
                feather(side, (f + 0.4) / LONG, 1, 2.9f, 0, f * 16 / LONG, 0.16f, back, down);
            }
            for (int f = 0; f < COVER; f++) {
                feather(side, (f + 0.2) / COVER, 0.56, 2.7f, 0.35, f * 16 / COVER + 3, 0.06f, back, down);
            }
            for (int f = 0; f < SMALL; f++) {
                feather(side, (f + 0.1) / SMALL, 0.27, 2.5f, 0.7, f * 16 / SMALL + 6, 0, back, down);
            }
            // light runs along the upper edge
            for (int s = 0; s < 12; s++) {
                double u = frac(t * 0.45 + s / 12.0);
                arm(side, u, back, down, p);
                arm(side, Math.max(0, u - 0.11), back, down, q);
                out.streak(p[0], p[1], p[2], q[0], q[1], q[2], (float) (2 - 0.8 * u), s, 0);
            }
            // the long feathers spray at their ends
            for (int f = 1; f < LONG; f++) {
                long step = (long) Math.floor(t * 8 + f * 0.37);
                tip(side, (f + 0.4) / LONG, 0.9 + 0.1 * noise(step, f + 20 * side), back, down, p);
                out.star(p[0], p[1], p[2], (float) (0.9 + 1.7 * noise(step, f + 40 + side)), f * 16 / LONG + 1);
                double life = frac(t * 0.7 + noise(f, side + 9));
                tip(side, (f + 0.4) / LONG, 0.97, back, down, p);
                out.dot(p[0] + side * (float) (1.5 * life), Math.max(0.4f, p[1] - (float) (life * life * 8)), p[2] + (float) life, 0.8f, f, (float) life);
            }
            // now and then one of them goes off
            double u = t * 0.8 + (side + 1) * 0.27;
            long k = (long) Math.floor(u);
            tip(side, 0.35 + 0.6 * noise(k, 70 + side), 0.96, back, down, p);
            burst(p[0], Math.max(6, Math.min(25, p[1])), p[2], 5.5f, u - k, k * 2 + side, 14, 0.8f, (int) (k % 16));
        }
    }

    // places on a wing while it is drawn
    private final float[] p = new float[3];
    private final float[] q = new float[3];

    /** The bone of a wing: up from the back to the wrist, then outwards. */
    private static double armX(double u) {
        return 0.7 + 7 * u + 8.3 * u * u;
    }

    private static double armY(double u) {
        return 19 + 25 * u * (1 - 0.62 * u) - 0.6 * u * u;
    }

    private static void arm(int side, double u, double back, double down, float[] into) {
        lift(side, armX(u), armY(u), 0, back, down, into);
    }

    /** A place on the long feather that starts at {@code s} of the bone; {@code u} from its root to its end. */
    private static void tip(int side, double s, double u, double back, double down, float[] into) {
        double len = length(s) * u;
        double a = angle(s, u / 2);
        lift(side, armX(s) + Math.cos(a) * len, armY(s) + Math.sin(a) * len, 0, back, down, into);
    }

    /** The inner feathers hang down, the outer ones point outwards; all bend a little towards their ends. */
    private static double angle(double s, double u) {
        return Math.toRadians(-99 + 88 * Math.pow(s, 1.5) - 10 * u);
    }

    private static double length(double s) {
        return 9 + 34 * s * (1 - s) * (0.75 + 0.5 * s) + 1.5 * s;
    }

    /** One feather out of four blades, with light running through it. {@code size}: of a long one. */
    private void feather(int side, double s, double size, float width, double behind, int color, float fade, double back, double down) {
        double len = length(s) * size;
        double a = angle(s, 0.5) - down;
        float ax = (float) (-Math.sin(a) * Math.cos(back) * side);
        float ay = (float) Math.cos(a);
        float az = (float) (-Math.sin(a) * Math.sin(back));
        float before = 0.45f;
        float dim = light(s, 0, size, fade);
        lift(side, armX(s), armY(s), behind, back, down, q);
        for (int i = 1; i <= 4; i++) {
            double u = i / 4.0;
            double bend = angle(s, u / 2);
            lift(side, armX(s) + Math.cos(bend) * len * u, armY(s) + Math.sin(bend) * len * u, behind, back, down, p);
            float wide = i == 1 ? 0.95f : i == 2 ? 1 : i == 3 ? 0.8f : 0.12f;
            float next = light(s, u, size, fade);
            out.blade(q[0], q[1], q[2], p[0], p[1], p[2], ax, ay, az, width * before, width * wide, color, dim, next);
            System.arraycopy(p, 0, q, 0, 3);
            before = wide;
            dim = next;
        }
    }

    /** How weak the light is at a place of a feather: weaker towards the end, except where a wave runs through. */
    private float light(double s, double u, double size, float fade) {
        double wave = Math.max(0, Math.cos((t * 0.55 - s * 0.5 - u * size * 0.45) * TAU));
        return (float) Math.max(0, fade + 0.42 * u * u + 0.14 * u - 0.38 * wave * wave * wave);
    }

    /** Turns a point of a flat wing down and back at the shoulder; {@code behind}: how far on top it lies, seen from behind. */
    private static void lift(int side, double x, double y, double behind, double back, double down, float[] into) {
        double c = Math.cos(down);
        double s = Math.sin(down);
        double wide = x * c + (y - 18.5) * s;
        into[0] = (float) (side * (0.6 + Math.max(0, wide) * Math.cos(back)));
        into[1] = (float) Math.max(1.5, Math.min(31.4, 18.5 + (y - 18.5) * c - x * s));
        into[2] = (float) (2.5 + behind + Math.max(0, wide) * Math.sin(back));
    }

    /** The digits as dots, 4 wide and 6 high, from the top. */
    private static final int[] TWO = {0b0110, 0b1001, 0b0001, 0b0010, 0b0100, 0b1111};
    private static final int[] ZERO = {0b0110, 0b1001, 0b1001, 0b1001, 0b1001, 0b0110};
    private static final int[] SEVEN = {0b1111, 0b0001, 0b0010, 0b0010, 0b0100, 0b0100};

    private static int[] digit(char c) {
        return c == '2' ? TWO : c == '0' ? ZERO : SEVEN;
    }

    private void halo(Moment m) {
        // the ring
        for (int i = 0; i < 26; i++) {
            double a = TAU * i / 26 + t * 0.9;
            double b = a - 0.2;
            float y = (float) (33.1 + 0.35 * Math.sin(a * 3 + t * 2));
            out.streak((float) Math.cos(a) * 5.6f, y, (float) Math.sin(a) * 5.6f, (float) Math.cos(b) * 5.6f, y, (float) Math.sin(b) * 5.6f, 0.95f, i * 16 / 26, 0);
            if (i % 4 == 0) {
                double life = frac(t * 1.1 + noise(i, 1));
                double r = 5.6 + life * 2.4;
                out.dot((float) (Math.cos(a) * r), (float) (y + life * 1.6 - life * life * 3), (float) (Math.sin(a) * r), 0.7f, i, (float) life);
            }
        }
        // the year: lights up dot by dot, stays for a while and bursts
        double phase = frac(t / 9) * 9;
        long turn = (long) Math.floor(t / 9);
        float c = (float) Math.cos(face - rad(m.still ? 0 : m.in.headYaw));
        float s = (float) Math.sin(face - rad(m.still ? 0 : m.in.headYaw));
        for (int d = 0; d < YEAR.length(); d++) {
            int[] rows = digit(YEAR.charAt(d));
            double lit = phase - 0.25 - d * 0.42;
            int n = 0;
            for (int row = 0; row < 6; row++) {
                for (int col = 0; col < 4; col++) {
                    if ((rows[row] >> 3 - col & 1) == 0) {
                        continue;
                    }
                    double on = lit - n++ * 0.035;
                    if (on <= 0) {
                        continue;
                    }
                    double x = (d - 1.5) * 5.1 + (col - 1.5) * 1.08;
                    double y = 40 - row * 1.08;
                    double z = 0;
                    double gone = Math.max(0, (phase - 8) / 0.9);
                    if (gone > 0) {
                        double far = 1 - (1 - Math.min(1, gone)) * (1 - Math.min(1, gone));
                        x += (x * 0.35 + (noise(turn, d * 40 + n) - 0.5) * 7) * far;
                        y += (noise(turn, d * 40 + n + 500) - 0.3) * 6 * far - gone * gone * 3;
                        z = (noise(turn, d * 40 + n + 900) - 0.5) * 7 * far;
                    }
                    float px = (float) (x * c + z * s);
                    float pz = (float) (-x * s + z * c);
                    float twinkle = (float) (0.85 + 0.3 * noise((long) Math.floor(t * 8), d * 40 + n));
                    if (on < 0.18) {
                        out.star(px, (float) y, pz, (float) (3.4 - on * 11), d * 4);
                    }
                    if (gone < 1) {
                        out.dot(px, (float) y, pz, 1.25f * twinkle * (float) (1 - gone * 0.6), d * 4 + row / 2, (float) gone * 0.7f);
                    }
                }
            }
        }
        // small bursts to both sides of it
        for (int side = -1; side <= 1; side += 2) {
            double life = frac(t * 0.45 + side * 0.25);
            long k = (long) Math.floor(t * 0.45 + side * 0.25);
            float x = side * (float) (13 + 2 * noise(k, 1));
            burst(x * c, (float) (36 + 4 * noise(k, 2)), -x * s, 3.6f, life * 1.6, k * 2 + side, 14, 0.6f, 0);
        }
    }

    private void aura(Moment m) {
        double world = m.still ? 0 : -rad(m.in.bodyYaw); // it does not turn with the player
        for (int i = 0; i < 6; i++) {
            double u = t * (0.42 + 0.05 * noise(i, 1)) + i / 6.0;
            long k = (long) Math.floor(u);
            double life = u - k;
            double a = TAU * (i / 6.0 + 0.12 * noise(k, i + 10)) + world;
            double r = 15 + 5 * noise(k, i + 20);
            double high = 12 + 22 * noise(k, i + 30);
            float x = (float) (-Math.sin(a) * r);
            float z = (float) (-Math.cos(a) * r);
            rise(x, 0.5f, z, x, (float) high, z, life / 0.3, 1.9f, i * 3, k * 6 + i);
            burst(x, (float) high, z, 8.5f, (life - 0.3) / 0.7, k * 6 + i, 26, 1.0f, i * 3);
        }
    }

    private void ground(Moment m, double dt) {
        boolean stands = m.still || m.in.onGround && m.in.groundSpeed < 0.02f && !m.in.swimming && !m.in.gliding;
        rest = m.still ? 1 : Math.max(0, Math.min(1, rest + (stands ? dt * 1.6 : -dt * 3)));
        double on = rest * rest * (3 - 2 * rest);
        double world = m.still ? 0 : -rad(m.in.bodyYaw);
        // soft light under the player that breathes; while walking only a little of it is left
        float breath = (float) (1 + 0.07 * Math.sin(t * 2.4));
        float wide = (float) (7.5 + 6.5 * on);
        int petals = 18;
        for (int i = 0; i < petals; i++) {
            double a = TAU * i / petals + t * 0.25 + world;
            float c = (float) Math.cos(a);
            float s = (float) Math.sin(a);
            float half = wide * 0.55f * breath;
            float full = (float) (2 * Math.tan(Math.PI / petals));
            out.blade(c, 0.15f, s, c * half, 0.15f, s * half, -s, 0, c, full, half * full, i * 16 / petals, 0.8f, (float) (0.62 - 0.32 * on));
            out.blade(c * half, 0.15f, s * half, c * wide, 0.15f, s * wide, -s, 0, c, half * full, wide * full, i * 16 / petals, (float) (0.62 - 0.32 * on), 1);
        }
        // two rings of light that turn against each other, the outer one opens when the player stands
        ring(wide, 26, t * 0.8 + world, (float) (0.9 + 0.5 * on), 0, (float) (0.45 - 0.45 * on));
        if (on <= 0.01) {
            return;
        }
        ring((float) (8.5 * on), 18, -t * 1.3 + world, 0.9f, 8, 0.25f);
        // fireworks that burst flat on the ground, one after the other
        for (int i = 0; i < 2; i++) {
            double u = t * 0.62 + i * 0.5;
            long k = (long) Math.floor(u);
            rosette(u - k, k * 2 + i, on, world);
        }
        // fountains on the outer ring, bowing outwards
        for (int f = 0; f < 6; f++) {
            double a = TAU * f / 6 + world;
            float x = (float) (Math.cos(a) * 14);
            float z = (float) (Math.sin(a) * 14);
            double strong = on * (f % 2 == 0 ? 1.15 : 0.8) * (0.8 + 0.2 * Math.sin(t * 3 + f * 1.7));
            for (int s = 0; s < 12; s++) {
                double u = t * 1.05 + (s + noise(f, s)) / 12;
                long k = (long) Math.floor(u);
                fountain(x, z, a, k * 60 + f * 9 + s, u - k, strong, f * 2 + s % 3);
            }
        }
        // it crackles on the ground
        for (int i = 0; i < 9; i++) {
            long step = (long) Math.floor(t * 7 + i / 9.0);
            double a = TAU * noise(step, i + 80) + world;
            double r = 3 + 12 * noise(step, i + 90);
            out.star((float) (Math.cos(a) * r), 0.8f, (float) (Math.sin(a) * r), (float) ((0.8 + 1.6 * noise(step, i + 100)) * on), i * 2);
        }
    }

    /** Light that runs around in a circle on the ground. */
    private void ring(float r, int parts, double turn, float width, int color, float fade) {
        double step = TAU / parts;
        for (int i = 0; i < parts; i++) {
            double a = i * step + turn;
            double b = a + step * 1.04;
            // three bright places run ahead, the rest trails behind them
            double tail = frac(-3.0 * i / parts);
            out.line((float) (Math.cos(a) * r), 0.3f, (float) (Math.sin(a) * r), (float) (Math.cos(b) * r), 0.3f, (float) (Math.sin(b) * r),
                    width * (float) (1 - 0.5 * tail), color + i * 16 / parts, (float) Math.min(1, fade + 0.75 * tail));
        }
    }

    /** A burst that spreads over the ground: long and short rays with stars at their ends. */
    private void rosette(double life, long seed, double on, double world) {
        int rays = 16;
        double turn = TAU * noise(seed, 1) + world;
        double go = 1 - Math.pow(1 - life, 3);
        double went = 1 - Math.pow(1 - Math.max(0, life - 0.16), 3);
        int color = (int) (16 * noise(seed, 2));
        if (life < 0.2) {
            out.pool(0, 0.3f, 0, (float) (22 * on * (1 - life / 0.2)), color);
        }
        for (int i = 0; i < rays; i++) {
            double a = turn + TAU * i / rays;
            double r = (i % 2 == 0 ? 15 : 9.5) * on;
            float c = (float) Math.cos(a);
            float s = (float) Math.sin(a);
            float far = (float) (1.5 + r * go);
            float near = (float) (1.5 + r * went);
            int tone = color + (i % 2) * 5;
            out.streak(c * far, 0.4f, s * far, c * near, 0.35f, s * near, (float) (1.7 - life), tone, (float) (life * 0.8));
            if (life < 0.85) {
                out.star(c * far, 0.6f, s * far, (float) (2.6 * (1 - life)), tone + 1);
            }
        }
    }

    /** One spark of a fountain; {@code way}: the direction it bows to. */
    private void fountain(float x, float z, double way, long seed, double life, double strong, int color) {
        double a = way + (noise(seed, 1) - 0.5) * 1.7;
        double wide = (2.5 + 4 * noise(seed, 2)) * strong;
        double up = (12 + 8 * noise(seed, 3)) * strong;
        double before = Math.max(0, life - 0.2);
        out.streak((float) (x + Math.cos(a) * wide * life), high(up, life), (float) (z + Math.sin(a) * wide * life),
                (float) (x + Math.cos(a) * wide * before), high(up, before), (float) (z + Math.sin(a) * wide * before),
                (float) (0.9 - 0.3 * life), color, (float) (life * 0.5));
    }

    private static float high(double up, double life) {
        return (float) Math.max(0.3, 0.3 + up * life * (1 - life) * 2.4);
    }

    private void rockets() {
        for (int i = 0; i < 2; i++) {
            int color = i * 8;
            float[] p = lane(i, t);
            float[] ahead = lane(i, t + 0.02);
            float[] d = direction(p, ahead);
            rocket(p[0], p[1], p[2], d[0], d[1], d[2], 4.6f, color);
            float[] from = {p[0] - d[0] * 2, p[1] - d[1] * 2, p[2] - d[2] * 2};
            for (int s = 1; s <= 14; s++) {
                float[] to = lane(i, t - 0.06 - s * 0.045);
                out.streak(from[0], from[1], from[2], to[0], to[1], to[2], 1.7f - s * 0.1f, color + s / 3, (s - 1) / 14f * 0.8f);
                from = to;
            }
            for (int s = 0; s < 9; s++) {
                double u = t * 1.5 + s / 9.0;
                long k = (long) Math.floor(u);
                double life = u - k;
                float[] left = lane(i, t - life / 1.5 - 0.06);
                out.dot(left[0] + (float) ((noise(k, s + i * 20) - 0.5) * 5 * life), (float) Math.max(0.3, left[1] - 6 * life * life),
                        left[2] + (float) ((noise(k, s + i * 20 + 9) - 0.5) * 5 * life), 0.9f, color + s, (float) life);
            }
        }
    }

    private static float[] lane(int i, double t) {
        // both go the same way round, now one is ahead and now the other
        double a = t * 2.7 + i * Math.PI + 0.55 * Math.sin(t * 0.9 + i * 2.4);
        double r = 12.5 + 1.5 * Math.sin(t * 1.3 + i);
        return new float[] {(float) (Math.cos(a) * r), (float) (16 + 8.5 * Math.sin(a * 0.5 + t * 0.4 + i * 1.7)), (float) (Math.sin(a) * r)};
    }

    private void backpack(Moment m) {
        int[] tubes = ends(m.model);
        float[] p = new float[3];
        for (int i = 0; i < tubes.length; i++) {
            double u = t * 0.36 + (i * 2 % tubes.length + 0.3 * (i & 1)) / tubes.length;
            long k = (long) Math.floor(u);
            double life = u - k;
            m.model.point(tubes[i], 0, p);
            float x = p[0] + (float) ((noise(k, i) - 0.5) * 16);
            float z = p[2] + (float) (2 + noise(k, i + 9) * 7);
            float y = p[1] + 16 + (float) (noise(k, i + 18) * 9);
            if (life < 0.12) {
                // the fuse
                out.star(p[0], p[1] + 2.4f, p[2], (float) (1 + 1.4 * noise((long) Math.floor(t * 20), i)), i * 4);
                rocket(p[0], p[1] + 0.6f, p[2], 0, 1, 0, 3.4f, i * 4);
                continue;
            }
            rise(p[0], p[1], p[2], x, y, z, (life - 0.12) / 0.26, 3.4f, i * 4, k * 4 + i);
            burst(x, y, z, 8.5f, (life - 0.38) / 0.62, k * 4 + i, 28, 1.0f, i * 4);
            if (life < 0.3) {
                double puff = (life - 0.12) / 0.18;
                for (int s = 0; s < 5; s++) {
                    double a = TAU * s / 5 + i;
                    out.dot(p[0] + (float) (Math.cos(a) * 2.6 * puff), p[1] + (float) puff, p[2] + (float) (Math.sin(a) * 2.6 * puff), 1.1f, i * 4, (float) (0.3 + 0.7 * puff));
                }
            }
        }
    }

    // --- pets

    private void fan(Moment m) {
        int[] tips = ends(m.model);
        float[] p = new float[3];
        float high = 0;
        for (int tip : tips) {
            m.model.point(tip, 0, p);
            high = Math.max(high, p[1]);
        }
        // the more upright the feathers are, the more happens
        float up = Math.max(0, Math.min(1, (high - 7) / 6));
        for (int i = 0; i < tips.length; i++) {
            m.model.point(tips[i], 0, p);
            int color = i * 16 / tips.length;
            long step = (long) Math.floor(t * 8);
            out.star(p[0], p[1], p[2] - 0.35f, (float) (0.5 + 0.5 * noise(step, i) + 1.5 * up), color);
            if (up <= 0.05f) {
                double life = frac(t * 0.9 + i * 0.37);
                out.dot(p[0], Math.max(0.2f, p[1] - (float) life), p[2] + (float) life, 0.45f, color, (float) life);
                continue;
            }
            for (int s = 0; s < 3; s++) {
                double u = t * 0.9 + (s + noise(i, 4)) / 3;
                double life = frac(u);
                double a = TAU * noise((long) Math.floor(u), i * 5 + s);
                float x = p[0] + (float) (Math.cos(a) * 2 * life);
                float y = p[1] + (float) (Math.sin(a) * 2 * life + life - 2.4 * life * life);
                out.dot(x, y, p[2] - 0.4f, 0.55f * up, color + s, (float) life);
            }
            double u = t * 0.38 + i * 0.618;
            burst(p[0], p[1] + 1.5f, p[2] - 0.4f, 3.4f * up, frac(u) * 1.9, (long) Math.floor(u) * 9 + i, 12, 0.45f, color);
        }
    }

    private void jet(Moment m) {
        float[] p = new float[3];
        float[] q = new float[3];
        for (int bone : ends(m.model)) {
            m.model.point(bone, 0, p);
            m.model.point(bone, -1, q);
            float dx = q[0] - p[0];
            float dy = q[1] - p[1];
            float dz = q[2] - p[2];
            if (m.wet) {
                for (int s = 0; s < 12; s++) {
                    double u = t * 0.8 + s / 12.0;
                    long k = (long) Math.floor(u);
                    double life = u - k;
                    float w = (float) (1.6 * life + 0.3 * Math.sin(t * 5 + s));
                    out.dot(p[0] + dx * (float) (life * 3) + (float) (noise(k, s) - 0.5) * 2 * w, p[1] + dy * (float) (life * 3) + (float) (life * life * 9),
                            p[2] + dz * (float) (life * 3) + (float) (noise(k, s + 30) - 0.5) * 2 * w, (float) (0.4 + 0.6 * noise(k, s + 60)), 13 + s % 3, (float) (0.25 + 0.7 * life));
                }
                continue;
            }
            float flicker = (float) (3.6 + 1.5 * noise((long) Math.floor(t * 22), 1));
            out.streak(p[0], p[1], p[2], p[0] + dx * flicker, p[1] + dy * flicker, p[2] + dz * flicker, 1.9f, 0, 0);
            out.star(p[0] + dx * 0.4f, p[1] + dy * 0.4f, p[2] + dz * 0.4f, 1.7f, 2);
            for (int s = 0; s < 14; s++) {
                double u = t * 1.9 + s / 14.0;
                long k = (long) Math.floor(u);
                double life = u - k;
                float far = (float) (1 + 8 * life);
                float wx = (float) ((noise(k, s) - 0.5) * 5 * life);
                float wy = (float) ((noise(k, s + 30) - 0.5) * 4 * life - 1.5 * life * life);
                float wz = (float) ((noise(k, s + 60) - 0.5) * 5 * life);
                out.streak(p[0] + dx * far + wx, p[1] + dy * far + wy, p[2] + dz * far + wz,
                        p[0] + dx * (far - 1.2f) + wx * 0.8f, p[1] + dy * (far - 1.2f) + wy * 0.8f, p[2] + dz * (far - 1.2f) + wz * 0.8f, 0.6f, s, (float) life * 0.8f);
            }
        }
    }

    /** The bones the sparks come from. */
    private int[] ends(MeshBuilder model) {
        if (ends == null) {
            ends = model == null ? new int[0] : model.bones("spark_");
        }
        return ends;
    }

    // --- left behind in the world

    /** What the trail left: places in the world, so it stays where it is while the player goes on. */
    private static final class Trail {
        static final int SPARKS = 190;
        static final int ROCKETS = 6;
        final double[] x = new double[SPARKS + ROCKETS];
        final double[] y = new double[SPARKS + ROCKETS];
        final double[] z = new double[SPARKS + ROCKETS];
        final double[] born = new double[SPARKS + ROCKETS];
        final long[] seed = new long[SPARKS + ROCKETS];
        int nextSpark;
        int nextRocket;
        long count;
        double px;
        double py;
        double pz;
        double seen = Double.NaN;
        double way;
        double launch;

        Trail() {
            java.util.Arrays.fill(born, Double.NEGATIVE_INFINITY);
        }

        void add(int at, double ax, double ay, double az, double when) {
            x[at] = ax;
            y[at] = ay;
            z[at] = az;
            born[at] = when;
            seed[at] = count++;
        }

        void follow(PlayerInput in, double now) {
            double far = Math.sqrt((in.x - px) * (in.x - px) + (in.y - py) * (in.y - py) + (in.z - pz) * (in.z - pz));
            if (Double.isNaN(seen) || now - seen > 1 || now < seen || far > 8) {
                if (far > 8 || Double.isNaN(seen)) {
                    java.util.Arrays.fill(born, Double.NEGATIVE_INFINITY); // somewhere else
                }
            } else if (far > 1e-4) {
                for (way += far; way > 0.085; way -= 0.085) {
                    double back = way / far;
                    long s = count;
                    add(nextSpark, in.x - (in.x - px) * back + (noise(s, 1) - 0.5) * 0.45, in.y - (in.y - py) * back + 0.05 + noise(s, 2) * 0.25,
                            in.z - (in.z - pz) * back + (noise(s, 3) - 0.5) * 0.45, now - (now - seen) * back);
                    nextSpark = (nextSpark + 1) % SPARKS;
                }
                launch += far;
                if (launch > 2.4) {
                    launch = 0;
                    add(SPARKS + nextRocket, in.x, in.y + 0.1, in.z, now);
                    nextRocket = (nextRocket + 1) % ROCKETS;
                }
            }
            px = in.x;
            py = in.y;
            pz = in.z;
            seen = now;
        }
    }

    private static final double SPARK_LIFE = 1.5;
    private static final double ROCKET_LIFE = 1.9;

    private void trail(Moment m) {
        if (m.still) {
            // in a menu: as if the player was running on the spot
            for (int i = 0; i < 40; i++) {
                double u = t / SPARK_LIFE + i / 40.0;
                long k = (long) Math.floor(u);
                double life = u - k;
                ember((float) ((noise(k, i) - 0.5) * 7), (float) (1 + noise(k, i + 50) * 4), (float) (4 + life * 28), life, k * 40 + i);
            }
            for (int i = 0; i < 2; i++) {
                double u = t / ROCKET_LIFE * 0.8 + i / 2.0;
                long k = (long) Math.floor(u);
                small((float) ((noise(k, i) - 0.5) * 6), 1, (float) (8 + 22 * (u - k)), u - k, k * 2 + i);
            }
            return;
        }
        if (trail == null) {
            trail = new Trail();
        }
        PlayerInput in = m.in;
        trail.follow(in, t);
        double b = rad(in.bodyYaw) - Math.PI;
        double c = Math.cos(b);
        double s = Math.sin(b);
        double unit = 0.9375 * in.scale;
        for (int i = 0; i < Trail.SPARKS + Trail.ROCKETS; i++) {
            double life = (t - trail.born[i]) / (i < Trail.SPARKS ? SPARK_LIFE : ROCKET_LIFE);
            if (life < 0 || life >= 1) {
                continue;
            }
            // as Follower puts a pet into the player's turned space
            double dx = (trail.x[i] - in.x) / unit * 16;
            double dz = (trail.z[i] - in.z) / unit * 16;
            float x = (float) -(dx * c + dz * s);
            float y = (float) (((trail.y[i] - in.y) / in.scale + in.drop) / 0.9375 * 16);
            float z = (float) (-dx * s + dz * c);
            if (i < Trail.SPARKS) {
                ember(x, y, z, life, trail.seed[i]);
            } else {
                small(x, y, z, life, trail.seed[i]);
            }
        }
        if (m.pose != null && m.pose.active() && m.pose.hasRoot()) {
            out.mesh().undoRoot(m.pose.rootX() / 0.9375f, m.pose.rootY() / 0.9375f, m.pose.rootZ() / 0.9375f, m.pose.rootRotX(), m.pose.rootRotY(), m.pose.rootRotZ(),
                    m.pose.scaleX(), m.pose.scaleY(), m.pose.scaleZ());
        }
    }

    private void ember(float x, float y, float z, double life, long seed) {
        float up = (float) (Math.sin(Math.min(1, life * 1.6) * Math.PI) * (1 + 3 * noise(seed, 5)));
        float side = (float) ((noise(seed, 6) - 0.5) * 5 * life);
        int color = (int) (noise(seed, 7) * 16);
        if (noise((long) Math.floor(t * 10), seed) > 0.75) {
            out.star(x + side, y + up, z, (float) (2.4 * (1 - life)), color);
        } else {
            out.dot(x + side, y + up, z, (float) ((0.5 + 0.9 * noise(seed, 8)) * (1.1 - 0.6 * life)), color, (float) (life * 0.9));
        }
    }

    /** A small rocket that starts from the ground. */
    private void small(float x, float y, float z, double life, long seed) {
        float tx = x + (float) ((noise(seed, 1) - 0.5) * 14);
        float ty = y + 20 + (float) (noise(seed, 2) * 12);
        float tz = z + (float) ((noise(seed, 3) - 0.5) * 8);
        int color = (int) (noise(seed, 4) * 16);
        rise(x, y, z, tx, ty, tz, life / 0.35, 2.4f, color, seed);
        burst(tx, ty, tz, 6.5f, (life - 0.35) / 0.65, seed, 20, 0.85f, color);
    }

    // --- rockets and bursts

    /** A rocket on its way up, {@code life} from 0 (starts) to 1 (there). */
    private void rise(float x0, float y0, float z0, float x1, float y1, float z1, double life, float size, int color, long seed) {
        if (life < 0 || life >= 1) {
            return;
        }
        float[] p = way(x0, y0, z0, x1, y1, z1, life, seed);
        float[] d = direction(p, way(x0, y0, z0, x1, y1, z1, life + 0.03, seed));
        rocket(p[0], p[1], p[2], d[0], d[1], d[2], size, color);
        float[] from = p;
        for (int s = 1; s <= 5; s++) {
            float[] to = way(x0, y0, z0, x1, y1, z1, Math.max(0, life - s * 0.07), seed);
            out.streak(from[0], from[1], from[2], to[0], to[1], to[2], size * (0.36f - s * 0.05f), color + 1, (s - 1) * 0.17f);
            from = to;
        }
    }

    private static float[] way(float x0, float y0, float z0, float x1, float y1, float z1, double life, long seed) {
        double u = 1 - (1 - life) * (1 - life);
        double sway = Math.sin(Math.min(1, life) * Math.PI) * (noise(seed, 77) - 0.5) * 2.4;
        return new float[] {(float) (x0 + (x1 - x0) * u + sway), (float) (y0 + (y1 - y0) * u), (float) (z0 + (z1 - z0) * u - sway)};
    }

    private static float[] direction(float[] a, float[] b) {
        float dx = b[0] - a[0];
        float dy = b[1] - a[1];
        float dz = b[2] - a[2];
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        return len < 1e-5f ? new float[] {0, 1, 0} : new float[] {dx / len, dy / len, dz / len};
    }

    /** A rocket with its nose in the direction {@code d}: body, white band, nose, fins and stick. */
    private void rocket(float x, float y, float z, float dx, float dy, float dz, float size, int color) {
        float w = size * 0.27f;
        out.box(x, y, z, dx, dy, dz, size * 0.56f, w, w, color);
        out.box(x + dx * size * 0.1f, y + dy * size * 0.1f, z + dz * size * 0.1f, dx, dy, dz, size * 0.12f, w * 1.12f, w * 1.12f, SparkMesh.WHITE);
        out.box(x + dx * size * 0.34f, y + dy * size * 0.34f, z + dz * size * 0.34f, dx, dy, dz, size * 0.14f, w * 0.72f, w * 0.72f, color + 5);
        out.box(x + dx * size * 0.45f, y + dy * size * 0.45f, z + dz * size * 0.45f, dx, dy, dz, size * 0.1f, w * 0.36f, w * 0.36f, SparkMesh.WHITE);
        out.box(x - dx * size * 0.22f, y - dy * size * 0.22f, z - dz * size * 0.22f, dx, dy, dz, size * 0.18f, w * 2.1f, w * 0.22f, color + 5);
        out.box(x - dx * size * 0.22f, y - dy * size * 0.22f, z - dz * size * 0.22f, dx, dy, dz, size * 0.18f, w * 0.22f, w * 2.1f, color + 5);
    }

    /** A burst, {@code life} from 0 (it goes off) to 1 (the last spark is out). */
    private void burst(float x, float y, float z, float r, double life, long seed, int count, float width, int color) {
        if (life < 0 || life >= 1 || r <= 0.1f) {
            return;
        }
        if (life < 0.14) {
            out.star(x, y, z, (float) (r * 1.3 * (1 - life / 0.14)), color);
            out.glow(x, y, z, (float) (r * 1.6 * (1 - life / 0.2)), color);
        }
        Shape shape = shapes[(int) (noise(seed, 50) * shapes.length)];
        double before = Math.max(0, life - 0.15);
        double fall = shape == Shape.WILLOW ? 0.95 : shape == Shape.PALM ? 0.7 : 0.28;
        double go = 1 - Math.pow(1 - life, 3);
        double went = 1 - Math.pow(1 - before, 3);
        double tilt = noise(seed, 51) * Math.PI;
        float c = (float) Math.cos(face);
        float s = (float) Math.sin(face);
        long step = (long) Math.floor(t * 14);
        for (int i = 0; i < count; i++) {
            double dx;
            double dy;
            double dz;
            int tone = color + (int) (noise(seed, 52) * 3);
            boolean flat = shape == Shape.STAR || shape == Shape.HEART;
            if (shape == Shape.RING && i % 3 != 0) {
                double a = TAU * i / count;
                dx = Math.cos(a);
                dy = Math.sin(a) * Math.sin(tilt) * 0.6;
                dz = Math.sin(a) * Math.cos(tilt * 0.5);
                tone += 6;
            } else if (shape == Shape.STAR) {
                double a = (double) i / count * 5;
                int edge = (int) a;
                double u = Math.abs((a - edge) * 2 - 1); // from a tip to the notch and to the next tip
                double tip = TAU * (edge + 0.5 + (a - edge < 0.5 ? -0.5 : 0.5)) / 5;
                double notch = TAU * (edge + 0.5) / 5;
                dx = Math.sin(tip) * u + Math.sin(notch) * 0.42 * (1 - u);
                dy = Math.cos(tip) * u + Math.cos(notch) * 0.42 * (1 - u);
                dz = 0;
            } else if (shape == Shape.HEART) {
                double a = TAU * i / count;
                dx = Math.pow(Math.sin(a), 3);
                dy = (13 * Math.cos(a) - 5 * Math.cos(2 * a) - 2 * Math.cos(3 * a) - Math.cos(4 * a)) / 16;
                dz = 0;
            } else if (shape == Shape.PALM) {
                double a = TAU * (i % 7) / 7 + tilt;
                double part = 0.55 + 0.45 * (i / 7) / Math.max(1, count / 7.0);
                dx = Math.cos(a) * 0.85 * part;
                dy = 0.75 * part;
                dz = Math.sin(a) * 0.85 * part;
            } else {
                // evenly over the ball, a third of it further in and in another colour
                dy = 1 - 2 * (i + 0.5) / count;
                double a = i * 2.399963 + tilt;
                double w = Math.sqrt(1 - dy * dy);
                double part = i % 3 == 0 ? 0.55 : 0.9 + 0.1 * noise(seed, i);
                dx = Math.cos(a) * w * part;
                dz = Math.sin(a) * w * part;
                dy *= part;
                if (shape == Shape.WILLOW) {
                    dy = dy * 0.6 + 0.35;
                }
                tone += i % 3 == 0 ? 7 : 0;
            }
            if (flat) {
                double turned = dx;
                dx = turned * c;
                dz = -turned * s;
            }
            float px = (float) (x + dx * r * go);
            float py = (float) (y + dy * r * go - fall * r * life * life);
            float pz = (float) (z + dz * r * go);
            if (life < 0.72) {
                out.streak(px, py, pz, (float) (x + dx * r * went), (float) (y + dy * r * went - fall * r * before * before), (float) (z + dz * r * went),
                        width * (float) (1.15 - 0.5 * life), tone, (float) (life * 0.65));
            }
            if (life > 0.45 && noise(step, seed * 64 + i) > 0.55) {
                out.star(px, py, pz, width * (float) (3.4 * (1 - life)), tone); // it crackles
            } else {
                out.dot(px, py, pz, width * (float) (1.1 * (1 - life * life)), tone, (float) (life * 0.8));
            }
        }
    }

    // --- the year in the air

    /** The strokes of the digits in a field 1 wide and 1.5 high, from the top left; the pen is lifted between digits. */
    private static float[][] strokes(char c) {
        return switch (c) {
            case '2' -> new float[][] {{0.05f, 0.35f}, {0.2f, 0.1f}, {0.5f, 0}, {0.8f, 0.1f}, {0.95f, 0.38f}, {0.85f, 0.65f}, {0.5f, 1}, {0.2f, 1.25f}, {0, 1.5f}, {1, 1.5f}};
            case '0' -> new float[][] {{0.5f, 0}, {0.2f, 0.12f}, {0.03f, 0.45f}, {0, 0.75f}, {0.03f, 1.05f}, {0.2f, 1.38f}, {0.5f, 1.5f}, {0.8f, 1.38f}, {0.97f, 1.05f},
                    {1, 0.75f}, {0.97f, 0.45f}, {0.8f, 0.12f}, {0.5f, 0}};
            default -> new float[][] {{0, 0}, {1, 0}, {0.8f, 0.45f}, {0.55f, 0.95f}, {0.4f, 1.5f}};
        };
    }

    private static final float PAINT_HIGH = 45;
    private static final float PAINT_SIZE = 7.6f;
    private static final float PAINT_STEP = 9.6f;
    /** How far in front of the player it is written. */
    static final float PAINT_Z = -10;

    /**
     * Light painting: the year as far as it is written.
     *
     * @param done  0 (nothing) to 1 (all of it)
     * @param seen  1 while it stands in the air, 0 when it has gone out
     * @param mirror written so that it can be read from behind the player
     * @param pen   gets the place of the pen, and as the fourth value 1 while it writes and 0 while it is lifted
     */
    static void paint(SparkMesh out, double t, double done, double seen, boolean mirror, float[] pen) {
        double at = Math.max(0, Math.min(1, done)) * YEAR.length();
        int now = Math.min(YEAR.length() - 1, (int) at);
        pen[3] = 0;
        for (int d = 0; d <= now; d++) {
            float[][] p = strokes(YEAR.charAt(d));
            double drawn = d < now ? 1 : Math.min(1, (at - d) / 0.82); // the rest of the time the pen moves on
            double way = drawn * (p.length - 1);
            float left = (d - YEAR.length() / 2f) * PAINT_STEP + (PAINT_STEP - PAINT_SIZE) / 2;
            float ox = 0;
            float oy = 0;
            for (int i = 0; i < p.length - 1 && i < way; i++) {
                float u = (float) Math.min(1, way - i);
                float ax = left + p[i][0] * PAINT_SIZE;
                float ay = PAINT_HIGH - p[i][1] * PAINT_SIZE;
                ox = left + (p[i][0] + (p[i + 1][0] - p[i][0]) * u) * PAINT_SIZE;
                oy = PAINT_HIGH - (p[i][1] + (p[i + 1][1] - p[i][1]) * u) * PAINT_SIZE;
                if (seen > 0.02) {
                    double flicker = 0.12 * noise((long) Math.floor(t * 12), d * 20 + i);
                    float fall = (float) ((1 - seen) * (1 - seen) * 5 * noise(d * 20 + i, 3));
                    line(out, mirror, ax, ay - fall, ox, oy - fall, 1.9f, d * 4 + i / 3, (float) (1 - seen * (0.55 - flicker)));
                    line(out, mirror, ax, ay - fall, ox, oy - fall, 0.9f, d * 4 + i / 3, (float) (1 - seen));
                }
            }
            if (d == now) {
                float x = ox;
                float y = oy;
                if (drawn >= 1 && d < YEAR.length() - 1) {
                    float[] next = strokes(YEAR.charAt(d + 1))[0];
                    float u = (float) (((at - d) - 0.82) / 0.18);
                    x += (left + PAINT_STEP + next[0] * PAINT_SIZE - ox) * u;
                    y += (PAINT_HIGH - next[1] * PAINT_SIZE - oy) * u;
                }
                pen[0] = mirror ? -x : x;
                pen[1] = y == 0 ? PAINT_HIGH : y;
                pen[2] = PAINT_Z;
                pen[3] = drawn > 0 && drawn < 1 ? 1 : 0;
            }
        }
        // sparks fall out of what is written
        for (int s = 0; s < 16 && seen > 0.1; s++) {
            double u = t * 0.8 + s / 16.0;
            long k = (long) Math.floor(u);
            double life = u - k;
            double place = noise(k, s) * at;
            int d = Math.min(now, (int) place);
            float[][] p = strokes(YEAR.charAt(d));
            float[] q = p[(int) ((place - d) * p.length) % p.length];
            float x = (d - YEAR.length() / 2f) * PAINT_STEP + (PAINT_STEP - PAINT_SIZE) / 2 + q[0] * PAINT_SIZE;
            out.dot(mirror ? -x : x, (float) (PAINT_HIGH - q[1] * PAINT_SIZE - life * life * 7), PAINT_Z, 0.7f, d * 4 + s, (float) (0.2 + 0.8 * life));
        }
    }

    private static void line(SparkMesh out, boolean mirror, float ax, float ay, float bx, float by, float w, int color, float fade) {
        out.line(mirror ? -ax : ax, ay, PAINT_Z, mirror ? -bx : bx, by, PAINT_Z, w, color, fade);
    }

    // --- numbers

    private static double rad(double degrees) {
        return Math.toRadians(degrees);
    }

    static double frac(double v) {
        return v - Math.floor(v);
    }

    /** The same "random" number (0 to 1) for the same two numbers. */
    static double noise(long step, long salt) {
        long h = step * 0x9E3779B97F4A7C15L ^ (salt + 0x632BE59BD9B4E019L) * 0xC2B2AE3D27D4EB4FL;
        h ^= h >>> 32;
        h *= 0xD6E8FEB86659FD93L;
        h ^= h >>> 29;
        return (h >>> 11) * 0x1.0p-53;
    }
}
