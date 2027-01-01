package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.model.SparkMesh;

import static dev.lumora.core.cosmetics.Fireworks.frac;
import static dev.lumora.core.cosmetics.Fireworks.noise;

/**
 * The effects of light that are no fireworks: wind, embers, lightning, sound and poison. Everything follows from the time
 * alone. Places as in {@link SparkMesh}.
 */
final class Auras {
    private static final double TAU = Math.PI * 2;

    private Auras() {
    }

    /** @param ends the bones {@code spark_0} ... of the model it belongs to */
    static void draw(Fireworks.Kind kind, SparkMesh out, double t, Fireworks.Moment m, int[] ends) {
        switch (kind) {
            case WIND -> wind(out, t, 6);
            case GUST -> {
                wind(out, t, 9);
                gusts(out, t);
            }
            case EMBERS -> embers(out, t, m, ends);
            case LIGHTNING -> lightning(out, t, m);
            case SOUND -> sound(out, t);
            case TOXIC -> toxic(out, t);
            case POP -> pop(out, t, m, ends);
            default -> throw new IllegalArgumentException(kind.name());
        }
    }

    // --- wind

    /** Bands that run around the player at different heights, wide in the middle and thin at both ends. */
    private static void wind(SparkMesh out, double t, int bands) {
        int parts = 13;
        for (int b = 0; b < bands; b++) {
            double u = t * (0.16 + 0.05 * noise(b, 1)) + b / (double) bands;
            long k = (long) Math.floor(u);
            double life = u - k;
            double seen = Math.min(1, Math.min(life, 1 - life) * 5);
            double low = 2 + 27 * ((b * 0.618) % 1);
            double r = 11.5 + 4.5 * noise(k, b + 10) + 2 * life;
            double from = -t * (2.6 + 0.9 * noise(b, 2)) + TAU * noise(k, b + 20);
            double length = 1.5 + 1.1 * noise(k, b + 30);
            double rise = 2.5 + 3.5 * noise(k, b + 40);
            float[] a = null;
            float was = 0;
            for (int i = 0; i <= parts; i++) {
                double s = i / (double) parts;
                double angle = from + s * length;
                float[] p = {(float) (Math.cos(angle) * r), (float) (low + rise * (life - s) + 0.8 * Math.sin(angle * 2 + b)), (float) (Math.sin(angle) * r)};
                p[1] = Math.max(0.5f, p[1]);
                float wide = (float) (2.1 * Math.sin(Math.PI * Math.pow(s, 0.6)) * seen);
                if (a != null) {
                    float fade = (float) (1 - seen * (0.85 - 0.55 * s));
                    out.blade(a[0], a[1], a[2], p[0], p[1], p[2], 0, 1, 0, was, wide, b * 5 + i / 4, fade, fade);
                }
                a = p;
                was = wide;
            }
        }
        // what the wind carries along
        for (int i = 0; i < 16; i++) {
            double u = t * 0.35 + i / 16.0;
            long k = (long) Math.floor(u);
            double life = u - k;
            double angle = -t * 2.8 + TAU * noise(k, i + 60);
            double r = 9 + 8 * noise(k, i + 80);
            float y = (float) (1 + 28 * noise(k, i + 100) + 4 * life);
            float size = (float) (1.1 * Math.sin(Math.PI * life));
            out.streak((float) (Math.cos(angle) * r), y, (float) (Math.sin(angle) * r),
                    (float) (Math.cos(angle + 0.22) * r), y - 0.4f, (float) (Math.sin(angle + 0.22) * r), size, i, 0.2f);
        }
    }

    /** Balls of air that gather, circle once around the player and burst. */
    private static void gusts(SparkMesh out, double t) {
        for (int i = 0; i < 2; i++) {
            double u = t * 0.42 + i * 0.5;
            long k = (long) Math.floor(u);
            double life = u - k;
            double angle = -t * 1.5 + TAU * noise(k, i + 5);
            float x = (float) (Math.cos(angle) * 16);
            float y = (float) (9 + 16 * noise(k, i + 15));
            float z = (float) (Math.sin(angle) * 16);
            if (life < 0.72) {
                double size = 2.6 * Math.min(1, life * 4);
                for (int s = 0; s < 14; s++) {
                    // threads wound up to a ball
                    double a = TAU * s / 7 + t * 9;
                    double tilt = s < 7 ? 0.6 : -0.9;
                    double b = a + 0.95;
                    out.streak((float) (x + Math.cos(a) * size), (float) (y + Math.sin(a) * size * tilt), (float) (z + Math.sin(a) * size * 0.8),
                            (float) (x + Math.cos(b) * size), (float) (y + Math.sin(b) * size * tilt), (float) (z + Math.sin(b) * size * 0.8), 1, s + i * 8, 0);
                }
                out.glow(x, y, z, (float) (size * 3.2), i * 8);
                continue;
            }
            double go = (life - 0.72) / 0.28;
            double r = 2.5 + 8 * (1 - (1 - go) * (1 - go));
            for (int s = 0; s < 18; s++) {
                double a = TAU * s / 18;
                float c = (float) Math.cos(a);
                float q = (float) Math.sin(a);
                out.streak((float) (x + c * r), (float) (y + q * r * 0.35), (float) (z + q * r), (float) (x + c * r * 0.72), (float) (y + q * r * 0.25),
                        (float) (z + q * r * 0.72), (float) (1.3 * (1 - go)), s + i * 8, (float) go * 0.8f);
            }
        }
    }

    // --- embers

    private static void embers(SparkMesh out, double t, Fireworks.Moment m, int[] ends) {
        float[] p = new float[3];
        for (int i = 0; i < ends.length; i++) {
            m.model.point(ends[i], 0, p);
            out.glow(p[0], p[1], p[2], (float) (6 + Math.sin(t * 7 + i * 2)), i * 3);
            for (int s = 0; s < 5; s++) {
                double u = t * 1.7 + s / 5.0 + i * 0.13;
                long k = (long) Math.floor(u);
                double life = u - k;
                float sway = (float) (Math.sin(t * 5 + s * 2 + i) * 0.9 * life);
                out.dot(p[0] + sway + (float) ((noise(k, s + i * 9) - 0.5) * 1.6), p[1] + (float) (0.6 + 5.5 * life), p[2] + (float) ((noise(k, s + i * 9 + 70) - 0.5) * 1.6),
                        (float) (2.3 * (1 - 0.75 * life)), i * 3 + s, (float) (life * 0.9));
            }
        }
        // sparks that rise from a ring of heat on the ground
        for (int i = 0; i < 34; i++) {
            double u = t * 0.42 + i / 34.0;
            long k = (long) Math.floor(u);
            double life = u - k;
            double a = TAU * noise(k, i) + 0.9 * life;
            double r = 8 + 7 * noise(k, i + 40);
            float y = (float) (0.5 + 31 * life);
            float x = (float) (Math.cos(a) * r + Math.sin(t * 3 + i) * 0.8);
            float z = (float) (Math.sin(a) * r);
            float size = (float) ((0.6 + 0.9 * noise(k, i + 80)) * (1 - 0.5 * life));
            out.streak(x, y, z, x, Math.max(0.2f, y - 1.9f), z, size, i, (float) life * 0.85f);
        }
        for (int i = 0; i < 20; i++) {
            double a = TAU * i / 20;
            double high = 1.5 + 2.6 * noise((long) Math.floor(t * 9), i) + Math.sin(t * 4 + i * 1.7);
            float x = (float) (Math.cos(a) * 13);
            float z = (float) (Math.sin(a) * 13);
            out.streak(x, 0.3f, z, x * 0.96f, (float) (0.6 + Math.max(0.3, high)), z * 0.96f, 1.9f, i, 0.15f);
        }
    }

    // --- lightning

    private static void lightning(SparkMesh out, double t, Fireworks.Moment m) {
        boolean runs = !m.still && m.in.groundSpeed > 0.2f;
        int bolts = runs ? 9 : 5;
        for (int i = 0; i < bolts; i++) {
            double u = t * (runs ? 3.4 : 2.1) + i * 0.377;
            long k = (long) Math.floor(u);
            double life = u - k;
            if (life > 0.62) {
                continue; // dark in between
            }
            double a = TAU * (i + noise(k, i + 1)) / bolts; // spread all around
            double b = a + (noise(k, i + 11) < 0.5 ? -1 : 1) * (0.5 + 0.9 * noise(k, i + 12));
            double r = 8 + 4 * noise(k, i + 21);
            float[] from = {(float) (Math.cos(a) * r), (float) (2 + 27 * noise(k, i + 31)), (float) (Math.sin(a) * r)};
            float[] to = {(float) (Math.cos(b) * (r + 3)), (float) (2 + 27 * noise(k, i + 41)), (float) (Math.sin(b) * (r + 3))};
            long shape = k * 31 + i * 7 + (long) Math.floor(life * 6);
            bolt(out, from, to, shape, (float) (1.25 * (1 - life)), i * 4, (float) life, true);
            out.star(from[0], from[1], from[2], (float) (3.4 * (0.7 - life)), i * 4);
            out.star(to[0], to[1], to[2], (float) (4.4 * (0.7 - life)), i * 4);
        }
        // small crackling sparks, and the ground when running
        for (int i = 0; i < 12; i++) {
            long k = (long) Math.floor(t * 7 + i * 0.31);
            double a = TAU * noise(k, i + 51);
            double r = 7 + 7 * noise(k, i + 61);
            out.star((float) (Math.cos(a) * r), (float) (1 + 30 * noise(k, i + 71)), (float) (Math.sin(a) * r), (float) (0.5 + 1.2 * noise(k, i + 81)), i);
        }
        if (runs) {
            for (int side = -1; side <= 1; side += 2) {
                long k = (long) Math.floor(t * 11);
                bolt(out, new float[] {side * 2.5f, 0.6f, 1}, new float[] {side * 4f, 1.6f, 22}, k * 3 + side, 1.1f, 5 + side, 0.1f, false);
            }
        }
    }

    /** A jagged line in eight pieces, with a short branch. */
    private static void bolt(SparkMesh out, float[] from, float[] to, long seed, float width, int color, float fade, boolean branch) {
        int parts = 8;
        float[] a = from;
        for (int i = 1; i <= parts; i++) {
            double s = i / (double) parts;
            double off = i == parts ? 0 : 4.2;
            float[] b = {(float) (from[0] + (to[0] - from[0]) * s + (noise(seed, i) - 0.5) * off),
                    Math.max(0.4f, (float) (from[1] + (to[1] - from[1]) * s + (noise(seed, i + 10) - 0.5) * off)),
                    (float) (from[2] + (to[2] - from[2]) * s + (noise(seed, i + 20) - 0.5) * off)};
            out.line(a[0], a[1], a[2], b[0], b[1], b[2], width, color, fade * 0.6f);
            if (branch && i == 4) {
                float[] end = {b[0] * 1.35f, Math.max(0.4f, b[1] + (float) ((noise(seed, 33) - 0.5) * 12)), b[2] * 1.35f};
                float[] mid = {(b[0] + end[0]) / 2 + (float) noise(seed, 34) * 2 - 1, (b[1] + end[1]) / 2 + 1, (b[2] + end[2]) / 2};
                out.line(b[0], b[1], b[2], mid[0], mid[1], mid[2], width * 0.7f, color + 1, fade * 0.6f);
                out.streak(mid[0], mid[1], mid[2], end[0], end[1], end[2], width * 0.6f, color + 1, fade * 0.6f);
            }
            a = b;
        }
    }

    // --- sound

    /** Beats per second. */
    private static final double BEAT = 1.9;

    private static void sound(SparkMesh out, double t) {
        double beat = t * BEAT;
        double hit = Math.pow(1 - frac(beat), 2.5);
        // bars all around that jump with the beat
        int bars = 28;
        for (int i = 0; i < bars; i++) {
            double a = TAU * i / bars;
            double level = 0.5 + 0.5 * Math.sin(t * (3.1 + 2.3 * noise(i, 1)) + i * 1.3);
            double high = 1 + 3.2 * level + 4.5 * hit * noise((long) Math.floor(beat), i);
            float x = (float) (Math.cos(a) * 14.5);
            float z = (float) (Math.sin(a) * 14.5);
            out.box(x, (float) (0.3 + high / 2), z, 0, 1, 0, (float) high, 1.5f, 1.5f, i * 16 / bars);
            out.box(x, (float) (1.2 + high), z, 0, 1, 0, 0.45f, 1.5f, 1.5f, SparkMesh.WHITE);
        }
        // rings that spread from the player, one with every beat
        for (int n = 0; n < 3; n++) {
            double life = (frac(beat) + n) / 3;
            double r = 7 + 15 * life;
            long k = (long) Math.floor(beat) - n;
            int parts = 30;
            for (int i = 0; i < parts; i++) {
                double a = TAU * i / parts;
                double b = TAU * (i + 1) / parts;
                float fade = (float) Math.min(1, 0.1 + life);
                out.blade((float) (Math.cos(a) * r), wave(a, t, life), (float) (Math.sin(a) * r), (float) (Math.cos(b) * r), wave(b, t, life), (float) (Math.sin(b) * r),
                        0, 1, 0, (float) (2 - 1.5 * life), (float) (2 - 1.5 * life), (int) (k * 5) + i * 16 / parts, fade, fade);
            }
        }
        // notes that float up
        for (int i = 0; i < 4; i++) {
            double u = t * 0.24 + i / 4.0;
            long k = (long) Math.floor(u);
            double life = u - k;
            double a = TAU * noise(k, i + 5) + 0.8 * life;
            float size = (float) (1.15 * Math.min(1, Math.min(life, 1 - life) * 6));
            if (size > 0.05f) {
                note(out, (float) (Math.cos(a) * 11.5), (float) (9 + 20 * life + 0.6 * hit), (float) (Math.sin(a) * 11.5), -a + Math.PI / 2 + 0.3 * Math.sin(t * 3 + i),
                        size, i * 4, (k + i) % 2 == 0);
            }
        }
    }

    private static float wave(double a, double t, double life) {
        return (float) (15 + 1.6 * (1 - life) * Math.sin(a * 6 + t * 5));
    }

    /** A note, or two of them under one beam; {@code turn}: where it faces. */
    private static void note(SparkMesh out, float x, float y, float z, double turn, float size, int color, boolean two) {
        float c = (float) Math.cos(turn) * size;
        float s = (float) Math.sin(turn) * size;
        for (int i = 0; i < (two ? 2 : 1); i++) {
            float at = two ? i * 3.4f - 1.7f : 0;
            out.box(x + c * at, y, z + s * at, (float) Math.cos(turn), 0, (float) Math.sin(turn), 1.9f * size, 0.8f * size, 1.4f * size, color);
            out.box(x + c * (at + 0.75f), y + 2.3f * size, z + s * (at + 0.75f), 0, 1, 0, 4.4f * size, 0.45f * size, 0.45f * size, color);
        }
        float from = two ? -0.95f : 0.75f;
        float wide = two ? 3.4f : 1.6f;
        out.box(x + c * (from + wide / 2), y + 4.2f * size, z + s * (from + wide / 2), (float) Math.cos(turn), 0, (float) Math.sin(turn), wide * size, 0.45f * size, 0.9f * size, color + 2);
    }

    // --- poison

    private static double edge(double a, double t) {
        return 13.5 + 1.5 * Math.sin(a * 3 + t * 0.9) + 1.1 * Math.sin(a * 5 - t * 1.3);
    }

    private static void toxic(SparkMesh out, double t) {
        int parts = 36;
        // the puddle in rings, brightest at its edge
        for (int ring = 0; ring < 5; ring++) {
            double in = ring / 5.0;
            double to = (ring + 1) / 5.0;
            for (int i = 0; i < parts; i++) {
                double a = TAU * i / parts;
                double b = TAU * (i + 1) / parts;
                double mid = (a + b) / 2;
                double r0 = edge(a, t) * (in + to) / 2;
                double r1 = edge(b, t) * (in + to) / 2;
                double glow = 0.5 + 0.5 * Math.sin(r0 * 0.9 - t * 2.2 + 2 * Math.sin(mid * 2 + t * 0.5));
                float fade = (float) (ring == 4 ? 0.15 : 0.95 - 0.3 * glow - 0.06 * ring);
                float wide = (float) (edge(mid, t) * (to - in) * (ring == 4 ? 0.55 : 1.08));
                out.blade((float) (Math.cos(a) * r0), 0.3f + ring * 0.02f, (float) (Math.sin(a) * r0), (float) (Math.cos(b) * r1), 0.3f + ring * 0.02f, (float) (Math.sin(b) * r1),
                        (float) Math.cos(mid), 0, (float) Math.sin(mid), wide, wide, ring * 3 + (int) (4 * glow), fade, fade);
            }
        }
        // bubbles that swell, rise and burst
        for (int i = 0; i < 15; i++) {
            double u = t * (0.35 + 0.25 * noise(i, 3)) + i * 0.618;
            long k = (long) Math.floor(u);
            double life = u - k;
            double a = TAU * noise(k, i + 10);
            double r = 2 + 10 * Math.sqrt(noise(k, i + 20));
            double top = 3 + 6 * noise(k, i + 30);
            float x = (float) (Math.cos(a) * r);
            float z = (float) (Math.sin(a) * r);
            float size = (float) (1 + 1.5 * noise(k, i + 40));
            if (life < 0.8) {
                double up = life / 0.8;
                float y = (float) (0.4 + top * up * up);
                float s = (float) (size * Math.min(1, 0.3 + up * 1.4));
                out.box(x, y + s / 2, z, 0, 1, 0, s, s, s, i);
                out.box(x - s * 0.28f, y + s * 0.8f, z - s * 0.45f, 0, 1, 0, s * 0.25f, s * 0.25f, s * 0.25f, SparkMesh.WHITE);
                continue;
            }
            double go = (life - 0.8) / 0.2;
            for (int s = 0; s < 6; s++) {
                double b = TAU * s / 6;
                out.dot(x + (float) (Math.cos(b) * size * (0.5 + 1.8 * go)), (float) (0.4 + top + size / 2 + 1.2 * go - 2.5 * go * go), z + (float) (Math.sin(b) * size * (0.5 + 1.8 * go)),
                        (float) (0.8 * (1 - 0.6 * go)), i + s, (float) go);
            }
        }
        // thin vapour
        for (int i = 0; i < 9; i++) {
            double u = t * 0.3 + i / 9.0;
            long k = (long) Math.floor(u);
            double life = u - k;
            double a = TAU * noise(k, i + 50);
            double r = 4 + 9 * noise(k, i + 60);
            out.glow((float) (Math.cos(a) * r + Math.sin(t + i) * life), (float) (1 + 8 * life), (float) (Math.sin(a) * r), (float) (5 * Math.sin(Math.PI * life)), i * 2);
        }
    }

    // --- a pet with a fuse

    /** How often it goes off (seconds). */
    private static final double FUSE = 7;

    private static void pop(SparkMesh out, double t, Fireworks.Moment m, int[] ends) {
        float[] p = new float[3];
        for (int i = 0; i < ends.length; i++) {
            m.model.point(ends[i], 0, p);
            double life = frac(t / FUSE) * FUSE;
            long k = (long) Math.floor(t / FUSE);
            double hot = life > 0.9 ? (life - 0.9) / (FUSE - 0.9) : 0;
            long step = (long) Math.floor(t * 16);
            out.star(p[0], p[1], p[2], (float) (0.7 + 1.8 * hot + noise(step, i)), i + 2);
            for (int s = 0; s < 4; s++) {
                double a = TAU * noise(step, s + 5);
                double r = 0.8 + 1.8 * hot * noise(step, s + 9);
                out.streak(p[0] + (float) (Math.cos(a) * r), p[1] + (float) (0.4 + r * 0.5), p[2] + (float) (Math.sin(a) * r), p[0], p[1], p[2], 0.45f, s * 3, 0.1f);
            }
            if (life < 0.9) {
                // confetti in every colour of its style
                double go = life / 0.9;
                double far = 1 - Math.pow(1 - go, 3);
                for (int s = 0; s < 40; s++) {
                    double y = 1 - 1.6 * (s + 0.5) / 40;
                    double a = s * 2.399963 + k;
                    double w = Math.sqrt(Math.max(0, 1 - y * y)) * (7 + 3 * noise(k, s));
                    out.dot(p[0] + (float) (Math.cos(a) * w * far), Math.max(0.3f, p[1] + (float) (y * 8 * far + 2 * far - 9 * go * go)), p[2] + (float) (Math.sin(a) * w * far),
                            (float) (1.3 * (1 - 0.6 * go)), s, (float) go * 0.8f);
                }
                if (go < 0.2) {
                    out.glow(p[0], p[1], p[2], (float) (14 * (1 - go / 0.2)), 3);
                }
            }
        }
    }
}
