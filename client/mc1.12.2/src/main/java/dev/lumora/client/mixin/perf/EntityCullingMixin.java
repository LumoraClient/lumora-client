package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.Culling;
import dev.lumora.core.perf.Cullable;
import dev.lumora.core.perf.OcclusionCuller;
import net.minecraft.client.render.CameraView;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Box;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Entity culling: an entity that passed Minecraft's own check ({@code shouldRender}: distance and view frustum) is
 * still skipped when the occlusion culler found it completely hidden behind opaque blocks. Uses the entity's box
 * inflated by 0.5, for players by 1 (wings, capes). Entities whose name tag would show (name tags are visible through
 * walls) or that {@link Culling#neverCull} names are always drawn; of a hidden player with a visible name only the name is
 * drawn ({@link PlayerNameOnlyMixin}).
 */
@Mixin(EntityRenderer.class)
public abstract class EntityCullingMixin<T extends Entity> {
    @Shadow
    protected abstract boolean hasLabel(T entity);

    @Inject(method = "shouldRender", at = @At("RETURN"), cancellable = true)
    private void lumora$occlusion(T entity, CameraView camera, double camX, double camY, double camZ, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ()) {
            return;
        }
        OcclusionCuller culler = Culling.active();
        if (culler == null || Culling.neverCull(entity)) {
            return;
        }
        boolean player = entity instanceof PlayerEntity;
        double g = player ? 1.0 : 0.5;
        Box b = entity.getVisibilityBoundingBox();
        // a player with a pet: the pet, which runs around the player on its own, has to be hidden as well
        if (player ? !culler.hiddenPlayer((Cullable) entity, entity.getUuid(), b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, g)
                : !culler.hidden((Cullable) entity, b.minX - g, b.minY - g, b.minZ - g, b.maxX + g, b.maxY + g, b.maxZ + g)) {
            return;
        }
        if (!hasLabel(entity)) {
            cir.setReturnValue(false);
        } else if (player) {
            Culling.nameOnly(entity);
        }
    }
}
