package dev.lumora.core.cosmetics.model;

import dev.lumora.core.cosmetics.AttachPoint;

/**
 * A mesh that is made anew every frame out of sparks, streaks of light and small boxes instead of a model. Places are in
 * model pixels: x as in Minecraft's model space (the player's right hand is at -x), y up from the feet, z to the back.
 * <p>
 * Its texture is a table of 16 columns (the colours of a style) and 16 rows (what is drawn), see the constants.
 */
public final class SparkMesh {
    /** A star with see-through corners. */
    private static final int STAR = 0;
    /** Light with a bright core, from full (1) to almost gone (5): the tail of a streak runs through all of them. */
    private static final int BRIGHT = 1;
    private static final int GONE = 5;
    /** A soft round glow. */
    private static final int GLOW = 7;
    /** Solid colour: lit from above, from the side, from below. */
    private static final int SOLID = 8;
    /** Colours that are the same in every style, see {@link #WHITE}. */
    private static final int FIXED = 11;
    public static final int COLUMNS = 16;
    /** Colours for {@link #box} that no style changes. */
    public static final int WHITE = -1;
    public static final int GREY = -2;
    public static final int DARK = -3;
    private static final float CELL = 1f / COLUMNS;
    /** Half a pixel of the texture: nothing of the neighbouring cell shows. */
    private static final float IN = CELL / 16;

    private final AttachPoint point;
    private final CosmeticMesh mesh;
    private int shift;

    public SparkMesh(AttachPoint point) {
        this.point = point;
        int[] quads = new int[AttachPoint.values().length];
        quads[point.ordinal()] = 128;
        mesh = new CosmeticMesh(quads);
    }

    /** Starts a new frame; every colour is moved on by {@code shift} columns. */
    public void begin(int shift) {
        this.shift = shift;
        java.util.Arrays.fill(mesh.vertices, 0);
    }

    public CosmeticMesh mesh() {
        return mesh;
    }

    /** A star that looks the same from every side. */
    public void star(float x, float y, float z, float size, int color) {
        cross(x, y, z, size / 2, color, STAR);
    }

    /** A soft light around a place. */
    public void glow(float x, float y, float z, float size, int color) {
        cross(x, y, z, size / 2, color, GLOW);
    }

    /** A soft light on the ground. */
    public void pool(float x, float y, float z, float size, int color) {
        float h = size / 2;
        float u = u(color);
        float v = GLOW * CELL;
        quad(x - h, y, z - h, x + h, y, z - h, x + h, y, z + h, x - h, y, z + h, u + IN, v + IN, u + CELL - IN, v + CELL - IN);
    }

    /** A spark. {@code fade}: 0 is bright, 1 almost gone. */
    public void dot(float x, float y, float z, float size, int color, float fade) {
        cross(x, y, z, size / 2, color, BRIGHT + Math.round(Math.max(0, Math.min(1, fade)) * (GONE - BRIGHT)));
    }

    private void cross(float x, float y, float z, float h, int color, int row) {
        if (h <= 0.02f) {
            return;
        }
        float u0 = u(color) + IN;
        float u1 = u0 + CELL - 2 * IN;
        float v0 = row * CELL + IN;
        float v1 = v0 + CELL - 2 * IN;
        quad(x - h, y + h, z, x + h, y + h, z, x + h, y - h, z, x - h, y - h, z, u0, v0, u1, v1);
        quad(x, y + h, z - h, x, y + h, z + h, x, y - h, z + h, x, y - h, z - h, u0, v0, u1, v1);
        quad(x - h, y, z - h, x + h, y, z - h, x + h, y, z + h, x - h, y, z + h, u0, v0, u1, v1);
    }

    /** Light that moves: brightest at the first place, fading towards the second. {@code fade}: how weak it is already. */
    public void streak(float x0, float y0, float z0, float x1, float y1, float z1, float width, int color, float fade) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float dz = z1 - z0;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 0.05f || width <= 0.02f) {
            return;
        }
        // two directions across
        float ax = -dz;
        float az = dx;
        float a = (float) Math.sqrt(ax * ax + az * az);
        if (a < 0.01f * len) {
            ax = 1;
            az = 0;
            a = 1;
        }
        float h = width / 2;
        ax *= h / a;
        az *= h / a;
        float bx = dy * az / len;
        float by = (dz * ax - dx * az) / len;
        float bz = -dy * ax / len;
        float u0 = u(color) + IN;
        float u1 = u0 + CELL - 2 * IN;
        float v0 = (BRIGHT + 0.5f + Math.max(0, Math.min(1, fade)) * (GONE - BRIGHT - 0.5f)) * CELL;
        float v1 = (GONE + 0.9f) * CELL;
        quad(x0 - ax, y0, z0 - az, x0 + ax, y0, z0 + az, x1 + ax, y1, z1 + az, x1 - ax, y1, z1 - az, u0, v0, u1, v1);
        quad(x0 - bx, y0 - by, z0 - bz, x0 + bx, y0 + by, z0 + bz, x1 + bx, y1 + by, z1 + bz, x1 - bx, y1 - by, z1 - bz, u0, v0, u1, v1);
    }

    /** A flat piece of a feather: {@code ax, ay, az} points across (of length 1); width and fade from the first place to the second. */
    public void blade(float x0, float y0, float z0, float x1, float y1, float z1, float ax, float ay, float az,
                      float width0, float width1, int color, float fade0, float fade1) {
        float h = width0 / 2;
        float k = width1 / 2;
        float u0 = u(color) + IN;
        quad(x0 - ax * h, y0 - ay * h, z0 - az * h, x0 + ax * h, y0 + ay * h, z0 + az * h,
                x1 + ax * k, y1 + ay * k, z1 + az * k, x1 - ax * k, y1 - ay * k, z1 - az * k, u0, row(fade0), u0 + CELL - 2 * IN, row(fade1));
    }

    private static float row(float fade) {
        return (BRIGHT + 0.2f + Math.max(0, Math.min(1, fade)) * (GONE - BRIGHT + 0.6f)) * CELL;
    }

    /** Light that is equally bright all along. */
    public void line(float x0, float y0, float z0, float x1, float y1, float z1, float width, int color, float fade) {
        int from = vertices();
        streak(x0, y0, z0, x1, y1, z1, width, color, 0);
        float v = (BRIGHT + 0.5f + Math.round(Math.max(0, Math.min(1, fade)) * (GONE - BRIGHT))) * CELL;
        float[] d = mesh.data[point.ordinal()];
        for (int i = from; i < vertices(); i++) {
            d[i * CosmeticMesh.STRIDE + 4] = v;
        }
    }

    /**
     * A box around a place, {@code l} long in the direction {@code dx, dy, dz} (of length 1) and {@code w} wide across.
     *
     * @param color a column, or one of {@link #WHITE}, {@link #GREY} and {@link #DARK}
     */
    public void box(float x, float y, float z, float dx, float dy, float dz, float l, float w, float w2, int color) {
        float ax = -dz;
        float az = dx;
        float a = (float) Math.sqrt(ax * ax + az * az);
        if (a < 0.01f) {
            ax = 1;
            az = 0;
            a = 1;
        }
        ax *= w / 2 / a;
        az *= w / 2 / a;
        float k = w2 / w;
        float bx = dy * az * k;
        float by = (dz * ax - dx * az) * k;
        float bz = -dy * ax * k;
        float cx = dx * l / 2;
        float cy = dy * l / 2;
        float cz = dz * l / 2;
        for (int s = -1; s <= 1; s += 2) {
            face(x + s * ax, y, z + s * az, bx, by, bz, cx, cy, cz, color, 1);
            face(x + s * bx, y + s * by, z + s * bz, ax, 0, az, cx, cy, cz, color, s * by > 0 ? 0 : 2);
            face(x + s * cx, y + s * cy, z + s * cz, ax, 0, az, bx, by, bz, color, s * cy > 0 ? 0 : 2);
        }
    }

    private void face(float x, float y, float z, float ax, float ay, float az, float bx, float by, float bz, int color, int shade) {
        float u = (color < 0 ? -1 - color : Math.floorMod(color + shift, COLUMNS)) * CELL + CELL / 2;
        float v = ((color < 0 ? FIXED : SOLID) + shade + 0.5f) * CELL;
        quad(x - ax - bx, y - ay - by, z - az - bz, x + ax - bx, y + ay - by, z + az - bz, x + ax + bx, y + ay + by, z + az + bz,
                x - ax + bx, y - ay + by, z - az + bz, u, v, u, v);
    }

    private float u(int color) {
        return Math.floorMod(color + shift, COLUMNS) * CELL;
    }

    private int vertices() {
        return mesh.vertices[point.ordinal()];
    }

    private void quad(float ax, float ay, float az, float bx, float by, float bz, float cx, float cy, float cz, float dx, float dy, float dz,
                      float u0, float v0, float u1, float v1) {
        int p = point.ordinal();
        int at = mesh.vertices[p] * CosmeticMesh.STRIDE;
        if (at + 4 * CosmeticMesh.STRIDE > mesh.data[p].length) {
            mesh.data[p] = java.util.Arrays.copyOf(mesh.data[p], mesh.data[p].length * 2);
        }
        float[] d = mesh.data[p];
        put(d, at, ax, ay, az, u0, v0);
        put(d, at + CosmeticMesh.STRIDE, bx, by, bz, u1, v0);
        put(d, at + 2 * CosmeticMesh.STRIDE, cx, cy, cz, u1, v1);
        put(d, at + 3 * CosmeticMesh.STRIDE, dx, dy, dz, u0, v1);
        mesh.vertices[p] += 4;
    }

    private void put(float[] d, int o, float x, float y, float z, float u, float v) {
        d[o] = (x - point.pivotX) / 16f;
        d[o + 1] = (point.pivotY - y) / 16f;
        d[o + 2] = (z - point.pivotZ) / 16f;
        d[o + 3] = u;
        d[o + 4] = v;
        d[o + 5] = 0;
        d[o + 6] = -1; // it glows, whatever its direction
        d[o + 7] = 0;
    }
}
