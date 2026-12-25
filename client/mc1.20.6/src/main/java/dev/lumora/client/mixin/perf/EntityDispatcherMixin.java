package dev.lumora.client.mixin.perf;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.lumora.client.perf.Culling;
import dev.lumora.client.perf.NameTagOnly;
import dev.lumora.core.perf.RenderLimits;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Drawing one entity. A player the culler found hidden whose name shows ({@link Culling#nameOnly}) gets only its name
 * tag, at the same place as always: the renderer's {@code render} is not called at all, so model, armour, layers,
 * cosmetics and everything Lumora adds there are left out as a whole, and neither fire nor shadow is drawn. Also the
 * shorter shadow distance of the module "Performance".
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityDispatcherMixin {
    @SuppressWarnings({"rawtypes", "unchecked"})
    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;render(Lnet/minecraft/world/entity/Entity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V"))
    private void lumora$nameOnly(EntityRenderer renderer, Entity entity, float yaw, float partialTick, PoseStack pose,
                                 MultiBufferSource buffers, int light) {
        if (entity == Culling.nameOnly) {
            ((NameTagOnly) renderer).lumora$nameTag(entity, pose, buffers, light, partialTick);
        } else {
            renderer.render(entity, yaw, partialTick, pose, buffers, light);
        }
    }

    @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;displayFireAnimation()Z"))
    private boolean lumora$noFire(Entity entity) {
        return entity != Culling.nameOnly && entity.displayFireAnimation();
    }

    /** Only the shadow asks for this distance; Minecraft fades it out completely at 256 (16 blocks). */
    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;distanceToSqr(DDD)D"))
    private double lumora$shadowDistance(EntityRenderDispatcher dispatcher, double x, double y, double z, Entity entity) {
        double distance = dispatcher.distanceToSqr(x, y, z);
        return distance > RenderLimits.shadowDistanceSq || entity == Culling.nameOnly ? Double.MAX_VALUE : distance;
    }
}
