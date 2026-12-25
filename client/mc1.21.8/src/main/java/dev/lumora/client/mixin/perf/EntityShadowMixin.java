package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.NameOnly;
import dev.lumora.core.perf.RenderLimits;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Entity shadows: Minecraft fades them out up to a squared distance of 256 and draws none from there on. Farther than the
 * module's distance (at most 256) and below hidden players it is told 256.
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityShadowMixin {
    @Redirect(method = "render(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/renderer/entity/EntityRenderer;)V",
            at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/entity/state/EntityRenderState;distanceToCameraSq:D", opcode = Opcodes.GETFIELD))
    private double lumora$shadowDistance(EntityRenderState state) {
        double distance = state.distanceToCameraSq;
        return distance > RenderLimits.shadowDistanceSq || ((NameOnly) state).lumora$nameOnly() ? 256.0 : distance;
    }
}
