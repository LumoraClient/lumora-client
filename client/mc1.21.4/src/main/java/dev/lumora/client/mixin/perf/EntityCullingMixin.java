package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.Culling;
import dev.lumora.client.perf.FrameCounter;
import dev.lumora.client.perf.NameOnly;
import dev.lumora.client.perf.PlayerCull;
import dev.lumora.core.perf.Cullable;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.PerformanceEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Entity culling: an entity that passed Minecraft's own check ({@code shouldRender}: distance and view frustum) is
 * still skipped when the occlusion culler found it completely hidden behind opaque blocks. Uses the same box as
 * Minecraft's frustum check (culling box inflated by 0.5). Entities whose renderer opts out of culling, whose name tag
 * would show (name tags are visible through walls) or that {@link Culling#neverCull} names are always drawn.
 * <p>
 * Other players (with the optimization for players): a larger box (wings, capes); if their name shows, they are marked
 * for this frame and only the name tag is drawn ({@link PlayerNameOnlyMixin}).
 */
@Mixin(EntityRenderer.class)
public abstract class EntityCullingMixin<T extends Entity> {
    /** Minecraft extracts no name tag from this squared distance on. */
    @Unique
    private static final double LUMORA$NAME_DISTANCE_SQ = 4096.0;

    @Shadow
    protected abstract AABB getBoundingBoxForCulling(T entity);

    @Shadow
    protected abstract boolean affectedByCulling(T entity);

    @Shadow
    protected abstract boolean shouldShowName(T entity, double distanceToCameraSq);

    @Inject(method = "shouldRender", at = @At("RETURN"), cancellable = true)
    private void lumora$occlusion(T entity, Frustum frustum, double camX, double camY, double camZ,
                                  CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ()) {
            return;
        }
        OcclusionCuller culler = Culling.active();
        if (culler == null || !affectedByCulling(entity)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (PerformanceEngine.players && entity instanceof AbstractClientPlayer player) {
            if (Culling.neverCullPlayer(player, mc)) {
                return;
            }
            AABB b = getBoundingBoxForCulling(entity);
            // with a pet, which runs around the player on its own, that has to be hidden as well
            if (culler.hiddenPlayer((Cullable) entity, entity.getUUID(), b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, 1)) {
                double distance = entity.distanceToSqr(camX, camY, camZ);
                if (distance < LUMORA$NAME_DISTANCE_SQ && shouldShowName(entity, distance)) {
                    ((PlayerCull) player).lumora$nameFrame(FrameCounter.current());
                } else {
                    cir.setReturnValue(false);
                }
            }
            return;
        }
        if (Culling.neverCull(entity, mc)) {
            return;
        }
        AABB b = getBoundingBoxForCulling(entity);
        if (culler.hidden((Cullable) entity, b.minX - 0.5, b.minY - 0.5, b.minZ - 0.5, b.maxX + 0.5, b.maxY + 0.5, b.maxZ + 0.5)
                && !shouldShowName(entity, entity.distanceToSqr(camX, camY, camZ))) {
            cir.setReturnValue(false);
        }
    }

    /** Only while the world is drawn: a figure of the same player in a menu of this frame is complete. */
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void lumora$nameOnly(T entity, EntityRenderState state, float partialTick, CallbackInfo ci) {
        boolean nameOnly = entity instanceof PlayerCull player && Culling.world() && player.lumora$nameFrame() == FrameCounter.current();
        ((NameOnly) state).lumora$nameOnly(nameOnly);
        if (nameOnly) {
            state.displayFireAnimation = false;
        }
    }
}
