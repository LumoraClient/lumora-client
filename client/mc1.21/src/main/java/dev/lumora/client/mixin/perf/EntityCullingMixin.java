package dev.lumora.client.mixin.perf;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.lumora.client.perf.Culling;
import dev.lumora.client.perf.NameTagOnly;
import dev.lumora.core.perf.Cullable;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.PerformanceEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Entity culling: an entity that passed Minecraft's own check ({@code shouldRender}: distance and view frustum) is
 * still skipped when the occlusion culler found it completely hidden behind opaque blocks. Uses the same box as
 * Minecraft's frustum check (the entity's culling box inflated by 0.5). Entities Minecraft never frustum-culls
 * ({@code noCulling}), whose name tag would show (name tags are visible through walls) or that
 * {@link Culling#neverCull} names are always drawn.
 * <p>
 * Players are drawn as before unless "Players" is on: then other players are checked with a larger box (cosmetics such
 * as wings and capes), and a hidden one is skipped, or marked in {@link Culling#nameOnly} if its name shows. Minecraft
 * draws an entity right after this check, and the next check removes the mark.
 */
@Mixin(EntityRenderer.class)
public abstract class EntityCullingMixin<T extends Entity> implements NameTagOnly {
    @Shadow
    protected abstract boolean shouldShowName(T entity);

    @Shadow
    protected abstract void renderNameTag(T entity, Component name, PoseStack pose, MultiBufferSource buffers, int light, float partialTick);

    @Inject(method = "shouldRender", at = @At("RETURN"), cancellable = true)
    private void lumora$occlusion(T entity, Frustum frustum, double camX, double camY, double camZ, CallbackInfoReturnable<Boolean> cir) {
        Culling.nameOnly = null;
        if (!cir.getReturnValueZ()) {
            return;
        }
        OcclusionCuller culler = Culling.active();
        if (culler == null || entity.noCulling) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (PerformanceEngine.players && entity instanceof Player player) {
            if (Culling.neverCullPlayer(player, mc)) {
                return;
            }
            AABB b = entity.getBoundingBoxForCulling();
            double grow = Math.max(1, player.getScale());
            // with a pet, which runs around the player on its own, that has to be hidden as well
            if (culler.hiddenPlayer((Cullable) entity, entity.getUUID(), b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, grow)) {
                if (shouldShowName(entity)) {
                    Culling.nameOnly = entity;
                } else {
                    cir.setReturnValue(false);
                }
            }
            return;
        }
        if (Culling.neverCull(entity, mc)) {
            return;
        }
        AABB b = entity.getBoundingBoxForCulling();
        if (culler.hidden((Cullable) entity, b.minX - 0.5, b.minY - 0.5, b.minZ - 0.5, b.maxX + 0.5, b.maxY + 0.5, b.maxZ + 0.5)
                && !shouldShowName(entity)) {
            cir.setReturnValue(false);
        }
    }

    /** What {@code EntityRenderer.render} does when a name shows (that it does was checked when the entity was marked). */
    @SuppressWarnings("unchecked")
    @Override
    public void lumora$nameTag(Entity entity, PoseStack pose, MultiBufferSource buffers, int light, float partialTick) {
        renderNameTag((T) entity, entity.getDisplayName(), pose, buffers, light, partialTick);
    }
}
