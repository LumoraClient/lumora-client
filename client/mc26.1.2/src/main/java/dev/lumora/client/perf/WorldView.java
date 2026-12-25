package dev.lumora.client.perf;

import dev.lumora.client.mixin.perf.FrustumAccessor;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;

/**
 * Hands the view of the current frame to {@link ViewFrustum} while the block entities are chosen (Minecraft itself
 * already checks entities and particles one by one). It is Minecraft's own culling frustum: F5, freelook and zoom are in
 * it. View bobbing is not, so the frustum is a little wider; in the rare moments with a much stronger distortion
 * (damage tilt, death, nausea, portal) and in panorama screenshots it is not set and everything counts as visible.
 */
public final class WorldView {
    /** Widens the view by about a tenth: walking turns it by at most 0.5 degrees (half a FOV of 15 to 55 degrees). */
    private static final float WIDER = 0.9f;
    private static final float[] MATRIX = new float[16];

    private WorldView() {
    }

    /** Before the block entities of the world are chosen (render thread). */
    public static void begin(Camera camera) {
        if (!PerformanceEngine.blockEntities || camera.isPanoramicMode() || distorted(camera)) {
            return;
        }
        Frustum f = camera.getCullFrustum();
        float[] m = MATRIX;
        ((FrustumAccessor) f).lumora$matrix().get(m);
        for (int i = 0; i < 16; i += 4) {
            m[i] *= WIDER;
            m[i + 1] *= WIDER;
        }
        ViewFrustum.set(m, f.getCamX(), f.getCamY(), f.getCamZ());
    }

    /** After it: nothing drawn elsewhere (menus, item models) is ever checked against the view of the world. */
    public static void end() {
        ViewFrustum.clear();
    }

    /** Whether Minecraft tilts or stretches the picture, which its culling frustum does not know about. */
    private static boolean distorted(Camera camera) {
        if (camera.entity() instanceof LivingEntity e && (e.hurtTime > 0 || e.isDeadOrDying())) {
            return true;
        }
        LocalPlayer p = Minecraft.getInstance().player;
        return p != null && (p.portalEffectIntensity > 0 || p.oPortalEffectIntensity > 0 || p.hasEffect(MobEffects.NAUSEA));
    }
}
