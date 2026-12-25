package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.Culling;
import dev.lumora.client.perf.FrameCounter;
import dev.lumora.client.perf.WorldView;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Start of the world part of a frame: hands the last frame's entities to the culler and counts the frame. The view is
 * known to {@link WorldView} exactly while the block entities are chosen. Another world: the weather forgets the old one.
 */
@Mixin(LevelExtractor.class)
public abstract class LevelExtractFrameMixin {
    @Inject(method = "extract", at = @At("HEAD"))
    private void lumora$frame(DeltaTracker deltaTracker, Camera camera, float worldPartialTicks, CallbackInfo ci) {
        FrameCounter.next();
        Vec3 p = camera.position();
        Culling.frame(p.x, p.y, p.z);
    }

    @Inject(method = "extract", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractVisibleBlockEntities(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/state/level/LevelRenderState;)V"))
    private void lumora$viewBegin(DeltaTracker deltaTracker, Camera camera, float worldPartialTicks, CallbackInfo ci) {
        Culling.nameOnly(null); // the entities are done
        WorldView.begin(camera);
    }

    @Inject(method = "extract", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractVisibleBlockEntities(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/state/level/LevelRenderState;)V"))
    private void lumora$viewEnd(DeltaTracker deltaTracker, Camera camera, float worldPartialTicks, CallbackInfo ci) {
        WorldView.end();
    }
}
