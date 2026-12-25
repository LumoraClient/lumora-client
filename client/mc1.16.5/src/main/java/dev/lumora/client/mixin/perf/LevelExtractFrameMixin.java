package dev.lumora.client.mixin.perf;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Matrix4f;
import dev.lumora.client.perf.Culling;
import dev.lumora.client.perf.FrameCounter;
import dev.lumora.client.perf.WorldView;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Start and end of the world part of a frame (the camera is already set up): hands the last frame's entities to the
 * culler, counts the frame and makes the view of the frame known to the particle and block entity hooks.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelExtractFrameMixin {
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void lumora$frame(PoseStack pose, float partialTick, long nanos, boolean outline, Camera camera, GameRenderer gameRenderer,
                              LightTexture light, Matrix4f projection, CallbackInfo ci) {
        FrameCounter.next();
        Vec3 p = camera.getPosition();
        Culling.frame(p.x, p.y, p.z);
        WorldView.begin(projection, pose.last().pose(), p);
    }

    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void lumora$frameEnd(CallbackInfo ci) {
        WorldView.end();
    }
}
