package dev.lumora.client.perf;

import com.mojang.math.Matrix4f;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.world.phys.Vec3;

import java.nio.FloatBuffer;

/**
 * Hands the view of the current world frame to {@link ViewFrustum}: exactly the matrices the world is drawn with
 * (projection with view bobbing, hurt tilt, nausea and zoom; rotation of the camera with F5 and freelook). Minecraft's
 * own culling frustum leaves out the bobbing, so near the edge of the screen it is not exact enough for single particles.
 * Render thread only.
 */
public final class WorldView {
    private static final float[] PROJECTION = new float[16];
    private static final float[] VIEW = new float[16];
    private static final float[] PRODUCT = new float[16];
    private static final FloatBuffer PROJECTION_BUFFER = FloatBuffer.wrap(PROJECTION);
    private static final FloatBuffer VIEW_BUFFER = FloatBuffer.wrap(VIEW);

    private WorldView() {
    }

    /** Start of the world part of a frame. */
    public static void begin(Matrix4f projection, Matrix4f view, Vec3 camera) {
        if (!PerformanceEngine.particles && !PerformanceEngine.blockEntities) {
            ViewFrustum.clear();
            return;
        }
        // column-major, absolute positions: the buffers never move
        projection.store(PROJECTION_BUFFER);
        view.store(VIEW_BUFFER);
        float[] p = PROJECTION;
        float[] v = VIEW;
        float[] m = PRODUCT;
        for (int col = 0; col < 16; col += 4) {
            float a = v[col];
            float b = v[col + 1];
            float c = v[col + 2];
            float d = v[col + 3];
            for (int row = 0; row < 4; row++) {
                m[col + row] = p[row] * a + p[4 + row] * b + p[8 + row] * c + p[12 + row] * d;
            }
        }
        ViewFrustum.set(m, camera.x, camera.y, camera.z);
    }

    /** End of the world part: menus and inventory figures use neither the view nor a mark of this frame. */
    public static void end() {
        ViewFrustum.clear();
        Culling.nameOnly = null;
    }
}
