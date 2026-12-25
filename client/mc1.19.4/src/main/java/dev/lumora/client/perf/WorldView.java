package dev.lumora.client.perf;

import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Hands the view of the current world frame to {@link ViewFrustum}: exactly the matrices the world is drawn with
 * (projection with view bobbing, hurt tilt, nausea and zoom; rotation of the camera with F5 and freelook). Minecraft's
 * own culling frustum leaves out the bobbing, so near the edge of the screen it is not exact enough for single particles.
 * Render thread only.
 */
public final class WorldView {
    private static final Matrix4f MATRIX = new Matrix4f();
    private static final float[] PRODUCT = new float[16];

    private WorldView() {
    }

    /** Start of the world part of a frame. */
    public static void begin(Matrix4f projection, Matrix4f view, Vec3 camera) {
        if (!PerformanceEngine.particles && !PerformanceEngine.blockEntities) {
            ViewFrustum.clear();
            return;
        }
        MATRIX.set(projection).mul(view).get(PRODUCT); // column-major
        ViewFrustum.set(PRODUCT, camera.x, camera.y, camera.z);
    }

    /** End of the world part: menus and inventory figures use neither the view nor a mark of this frame. */
    public static void end() {
        ViewFrustum.clear();
        Culling.nameOnly = null;
    }
}
