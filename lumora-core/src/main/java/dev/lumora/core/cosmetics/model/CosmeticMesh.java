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

    /**
     * Where this part's vertices are: smallest x, y, z and largest x, y, z (blocks, y down); {@code false} if it has none.
     */
    public boolean bounds(AttachPoint point, float[] into) {
        int p = point.ordinal();
        for (int a = 0; a < 3; a++) {
            into[a] = Float.MAX_VALUE;
            into[a + 3] = -Float.MAX_VALUE;
        }
        for (int v = 0; v < vertices[p]; v++) {
            for (int a = 0; a < 3; a++) {
                float c = data[p][v * STRIDE + a];
                into[a] = Math.min(into[a], c);
                into[a + 3] = Math.max(into[a + 3], c);
            }
        }
        return vertices[p] > 0;
    }

    /**
     * Makes one part larger or smaller and turns it, both around a fixed point.
     *
     * @param scale 1 is normal
     * @param lean  forward (radians): what is above the point moves to where the player looks
     * @param turn  around the upright axis
     * @param tilt  to the player's left
     */
    public void shape(AttachPoint point, float px, float py, float pz, float scale, float lean, float turn, float tilt) {
        int p = point.ordinal();
        if (vertices[p] == 0) {
            return;
        }
        boolean turned = lean != 0 || turn != 0 || tilt != 0;
        float cx = (float) Math.cos(lean);
        float sx = (float) Math.sin(lean);
        float cy = (float) Math.cos(turn);
        float sy = (float) Math.sin(turn);
        float cz = (float) Math.cos(tilt);
        float sz = (float) Math.sin(tilt);
        float[] d = data[p];
        for (int v = 0; v < vertices[p]; v++) {
            int o = v * STRIDE;
            d[o] = (d[o] - px) * scale;
            d[o + 1] = (d[o + 1] - py) * scale;
            d[o + 2] = (d[o + 2] - pz) * scale;
            if (turned) {
                turn(d, o, cx, sx, cy, sy, cz, sz);
                turn(d, o + 5, cx, sx, cy, sy, cz, sz);
            }
            d[o] += px;
            d[o + 1] += py;
            d[o + 2] += pz;
        }
    }

    /** Around the upright axis first (a cap put on backwards), then forward, then to the side. */
    private static void turn(float[] d, int o, float cx, float sx, float cy, float sy, float cz, float sz) {
        float x = d[o] * cy + d[o + 2] * sy;
        float z = -d[o] * sy + d[o + 2] * cy;
        float y = d[o + 1] * cx - z * sx;
        d[o + 2] = d[o + 1] * sx + z * cx;
        d[o] = x * cz - y * sz;
        d[o + 1] = x * sz + y * cz;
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

    /**
     * Copies the model, made to stand in the middle of the player, as it stands in the world by itself: from its own feet,
     * along the axes of the world (y up). The same picture as {@link #place} gives with the player's transform around it.
     *
     * @param out   filled with all {@link #totalVertices}, one part after the other; replaced if it is too short
     * @param yaw   direction it looks (radians, Minecraft's yaw)
     * @param scale blocks of the world per block of the model
     */
    public float[] standing(float[] out, float yaw, float scale) {
        int n = totalVertices() * STRIDE;
        float[] w = out.length < n ? new float[n] : out;
        float c = (float) Math.cos(yaw);
        float s = (float) Math.sin(yaw);
        int k = 0;
        for (int p = 0; p < data.length; p++) {
            float[] d = data[p];
            for (int o = 0; o < vertices[p] * STRIDE; o += STRIDE, k += STRIDE) {
                float x = d[o] * scale;
                float z = d[o + 2] * scale;
                w[k] = x * c + z * s;
                w[k + 1] = (FEET - d[o + 1]) * scale;
                w[k + 2] = x * s - z * c;
                w[k + 3] = d[o + 3];
                w[k + 4] = d[o + 4];
                w[k + 5] = d[o + 5] * c + d[o + 7] * s;
                w[k + 6] = -d[o + 6];
                w[k + 7] = d[o + 5] * s - d[o + 7] * c;
            }
        }
        return w;
    }

    /**
     * Every face counts as looking up: Minecraft shades by the normal even what glows, and faces to the side would get only
     * half their brightness.
     */
    public void glow() {
        for (int p = 0; p < data.length; p++) {
            for (int o = 5; o < vertices[p] * STRIDE; o += STRIDE) {
                data[p][o] = 0;
                data[p][o + 1] = -1;
                data[p][o + 2] = 0;
            }
        }
    }

    /** Takes back an emote's move of the whole player (translation, then turns around Z, Y and X at the feet, then size). */
    public void undoRoot(float tx, float ty, float tz, float rx, float ry, float rz, float sizeX, float sizeY, float sizeZ) {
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
                d[o] /= sizeX;
                d[o + 1] = FEET + (d[o + 1] - FEET) / sizeY;
                d[o + 2] /= sizeZ;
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
