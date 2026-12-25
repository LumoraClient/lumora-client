package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.Culling;
import dev.lumora.client.perf.FrameCounter;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.client.render.CameraView;
import net.minecraft.client.render.CullingCameraView;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Start of the entity pass of a frame: hands the last frame's entities to the culler, counts the frame and takes over the
 * view frustum Minecraft built for this frame (with bobbing, zoom and third person) for the checks of particles and block
 * entities. {@link ViewFrustumEndMixin} ends its use.
 */
@Mixin(WorldRenderer.class)
public abstract class LevelExtractFrameMixin {
    @Inject(method = "renderEntities", at = @At("HEAD"))
    private void lumora$frame(Entity camera, CameraView view, float tickDelta, CallbackInfo ci) {
        FrameCounter.next();
        Culling.frame(camera, tickDelta);
        if ((PerformanceEngine.particles || PerformanceEngine.blockEntities) && view instanceof CullingCameraView) {
            CullingCameraViewAccessor v = (CullingCameraViewAccessor) view;
            ViewFrustum.set(v.lumora$frustum().clipMatrix, v.lumora$x(), v.lumora$y(), v.lumora$z());
        } else {
            ViewFrustum.clear();
        }
    }
}
