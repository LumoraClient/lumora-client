package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.RenderLimits;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Limit "entity shadows": no shadow farther from the camera than chosen. Measured like Minecraft's own fading, which ends
 * at 256 (16 blocks); at that value nothing changes.
 */
@Mixin(EntityRenderer.class)
public abstract class ShadowDistanceMixin {
    @Redirect(method = "postRender", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/entity/EntityRenderDispatcher;shouldRenderShadows()Z"))
    private boolean lumora$shadowDistance(EntityRenderDispatcher dispatcher, Entity entity, double x, double y, double z, float yaw,
                                          float tickDelta) {
        double max = RenderLimits.shadowDistanceSq;
        return dispatcher.shouldRenderShadows()
                && (max >= 256.0 || dispatcher.squaredDistanceToCamera(entity.x, entity.y, entity.z) <= max);
    }
}
