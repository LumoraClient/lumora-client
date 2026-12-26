package dev.lumora.core.cosmetics.model;

import dev.lumora.core.cosmetics.AttachPoint;

/**
 * The quads of one cosmetic for one frame, grouped by the model part they hang on. Coordinates are in Minecraft's
 * model space relative to that part's pivot, in blocks (pixels / 16, y down), ready to be drawn after the part's own
 * {@code translateAndRotate}. Per vertex: x, y, z, u, v, nx, ny, nz; four vertices per quad. Reused every frame.
 */
public final class CosmeticMesh {
    public static final int STRIDE = 8;

    final float[][] data;
    final int[] vertices;

    CosmeticMesh(int[] quadsPerAttach) {
        int n = AttachPoint.values().length;
        data = new float[n][];
        vertices = new int[n];
        for (int i = 0; i < n; i++) {
            data[i] = new float[quadsPerAttach[i] * 4 * STRIDE];
        }
    }

    /** Number of vertices on this part (a multiple of 4). */
    public int vertices(AttachPoint point) {
        return vertices[point.ordinal()];
    }

    /** Vertex data on this part ({@link #STRIDE} floats per vertex, only the first {@link #vertices} are valid). */
    public float[] data(AttachPoint point) {
        return data[point.ordinal()];
    }

    /** Moves every vertex (blocks, Minecraft model space); used for the player's offset of a cosmetic. */
    public void translate(float dx, float dy, float dz) {
        for (int p = 0; p < data.length; p++) {
            float[] d = data[p];
            for (int v = 0; v < vertices[p]; v++) {
                int o = v * STRIDE;
                d[o] += dx;
                d[o + 1] += dy;
                d[o + 2] += dz;
            }
        }
    }

    /** Height of the feet in the model (Minecraft moves the model by 1.501). */
    private static final float FEET = 1.501f;

    /**
     * Puts the model, made to stand in the middle of the player, somewhere else in the world.
     *
     * @param dx      from the player's feet, in blocks of the world divided by the scale of the player model
     * @param yaw     direction it looks (radians, Minecraft's yaw)
     * @param bodyYaw direction the player's body looks, which the renderer turns everything by
     * @param size    1 is normal; it grows and shrinks at its feet
     */
    public void place(float dx, float dy, float dz, float yaw, float bodyYaw, float size) {
        float c = (float) Math.cos(yaw - bodyYaw);
        float s = (float) Math.sin(yaw - bodyYaw);
        // the offset in the player's turned model space (x and y mirrored)
        double b = bodyYaw - Math.PI;
        float bc = (float) Math.cos(b);
        float bs = (float) Math.sin(b);
        float ox = -(dx * bc + dz * bs);
        float oz = -dx * bs + dz * bc;
        for (int p = 0; p < data.length; p++) {
            float[] d = data[p];
            for (int v = 0; v < vertices[p]; v++) {
                int o = v * STRIDE;
                float x = d[o] * size;
                float z = d[o + 2] * size;
                d[o] = ox + x * c + z * s;
                d[o + 1] = FEET + (d[o + 1] - FEET) * size - dy;
                d[o + 2] = oz - x * s + z * c;
                float nx = d[o + 5];
                float nz = d[o + 7];
                d[o + 5] = nx * c + nz * s;
                d[o + 7] = -nx * s + nz * c;
            }
        }
    }

    /** Takes back an emote's move of the whole player (translation, then turns around Z, Y and X at the feet). */
    public void undoRoot(float tx, float ty, float tz, float rx, float ry, float rz) {
        float cx = (float) Math.cos(rx);
        float sx = (float) Math.sin(rx);
        float cy = (float) Math.cos(ry);
        float sy = (float) Math.sin(ry);
        float cz = (float) Math.cos(rz);
        float sz = (float) Math.sin(rz);
        for (int p = 0; p < data.length; p++) {
            float[] d = data[p];
            for (int v = 0; v < vertices[p]; v++) {
                int o = v * STRIDE;
                turnBack(d, o, FEET, tx, ty, tz, cx, sx, cy, sy, cz, sz);
                turnBack(d, o + 5, 0, 0, 0, 0, cx, sx, cy, sy, cz, sz);
            }
        }
    }

    private static void turnBack(float[] d, int o, float feet, float tx, float ty, float tz, float cx, float sx, float cy, float sy,
                                 float cz, float sz) {
        // to the space of the turns (y up, x mirrored), back through Z, Y, X, and to the model again
        float x = -d[o] - tx;
        float y = -(d[o + 1] - feet) - ty;
        float z = d[o + 2] - tz;
        float x1 = x * cz + y * sz;
        float y1 = -x * sz + y * cz;
        float x2 = x1 * cy - z * sy;
        float z2 = x1 * sy + z * cy;
        float y3 = y1 * cx + z2 * sx;
        float z3 = -y1 * sx + z2 * cx;
        d[o] = -x2;
        d[o + 1] = feet - y3;
        d[o + 2] = z3;
    }

    public boolean isEmpty() {
        for (int v : vertices) {
            if (v > 0) {
                return false;
            }
        }
        return true;
    }

    /** All vertices on all parts (diagnostics). */
    public int totalVertices() {
        int t = 0;
        for (int v : vertices) {
            t += v;
        }
        return t;
    }
}
