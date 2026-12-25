package dev.lumora.client.mixin.perf;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import dev.lumora.client.perf.Culling;
import dev.lumora.client.perf.FrameCounter;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Start of the world part of a frame (the camera is already set up): hands the last frame's entities to the culler,
 * counts the frame and sets the view for block entities (particles outside the view are skipped by this Minecraft
 * version itself). The matrices are the ones the world is drawn with (view bobbing, hurt and nausea effects, zoom and the
 * camera's own direction included), so the view is exactly the picture. At the end of the world part the view is cleared:
 * menus and the hand never use it.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelExtractFrameMixin {
    @Unique
    private static final Matrix4f LUMORA$VIEW = new Matrix4f();
    @Unique
    private static final float[] LUMORA$M = new float[16];

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void lumora$frame(GraphicsResourceAllocator allocator, DeltaTracker delta, boolean outline, Camera camera,
                              Matrix4f view, Matrix4f projection, Matrix4f cullProjection, GpuBufferSlice fog, Vector4f fogColor,
                              boolean sky, CallbackInfo ci) {
        FrameCounter.next();
        Vec3 p = camera.position();
        Culling.frame(p.x, p.y, p.z);
        Culling.world(true);
        if (PerformanceEngine.blockEntities) {
            projection.mul(view, LUMORA$VIEW).get(LUMORA$M);
            ViewFrustum.set(LUMORA$M, p.x, p.y, p.z);
        } else {
            ViewFrustum.clear();
        }
    }

    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void lumora$frameEnd(CallbackInfo ci) {
        Culling.world(false);
        ViewFrustum.clear();
    }
}
