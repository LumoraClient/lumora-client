package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.NameOnly;
import dev.lumora.core.perf.RenderLimits;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Entity shadows only up to the chosen distance, and none for players of whom only the name tag is drawn: with a radius
 * of 0 Minecraft collects no shadow pieces. Its own fade ends at 16 blocks (256 squared), the largest limit.
 */
@Mixin(EntityRenderer.class)
public abstract class EntityShadowMixin {
    @Shadow
    protected abstract float getShadowRadius(EntityRenderState state);

    @Redirect(method = "extractShadow", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;getShadowRadius(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)F"))
    private float lumora$shadowDistance(EntityRenderer<?, ?> self, EntityRenderState state) {
        if (state.distanceToCameraSq > RenderLimits.shadowDistanceSq
                || state instanceof AvatarRenderState && ((NameOnly) state).lumora$nameOnly()) {
            return 0;
        }
        return getShadowRadius(state);
    }
}
