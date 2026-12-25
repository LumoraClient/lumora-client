package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.BlockEntityKinds;
import dev.lumora.client.perf.Culling;
import dev.lumora.core.perf.Cullable;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.RenderLimits;
import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Block entity culling: a block entity Minecraft would draw (its renderer's distance check passed) is skipped when the
 * occlusion culler found it completely hidden behind opaque blocks. Block entities drawn regardless of where they are
 * (beacon beams, structure blocks: {@code shouldRenderOffScreen}) are never culled. The box covers the
 * block and generously around and above it (standing banners reach two blocks up).
 * <p>
 * Before that, block entities whose even larger box is outside the view are skipped (Minecraft only checks the 16x16x16
 * section) and those farther away than the limit of their kind. End gateways are not marked as off-screen in this
 * version, but their beam is up to 256 blocks high: they are never culled either.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityCullingMixin {
    @SuppressWarnings({"rawtypes", "unchecked"})
    @Redirect(method = "tryExtractRenderState", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;shouldRender(Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/world/phys/Vec3;)Z"))
    private boolean lumora$occlusion(BlockEntityRenderer renderer, BlockEntity blockEntity, Vec3 camera) {
        BlockPos p = blockEntity.getBlockPos();
        if (PerformanceEngine.blockEntities && ViewFrustum.isSet() && !ViewFrustum.box(p.getX() - 1, p.getY() - 1, p.getZ() - 1,
                p.getX() + 2, p.getY() + 3, p.getZ() + 2) && !lumora$farReaching(renderer, blockEntity)) {
            return false;
        }
        if (RenderLimits.blockEntityDistances && RenderLimits.tooFar(BlockEntityKinds.of(blockEntity),
                camera.distanceToSqr(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5))) {
            return false;
        }
        if (!renderer.shouldRender(blockEntity, camera)) {
            return false;
        }
        OcclusionCuller culler = Culling.active();
        if (culler == null || lumora$farReaching(renderer, blockEntity)) {
            return true;
        }
        int x = p.getX();
        int y = p.getY();
        int z = p.getZ();
        return !culler.hidden((Cullable) blockEntity, x - 0.5, y - 0.5, z - 0.5, x + 1.5, y + 2.5, z + 1.5);
    }

    /** Whether it draws far out of its block (beams, boxes of structure blocks). */
    @Unique
    private static boolean lumora$farReaching(BlockEntityRenderer<?, ?> renderer, BlockEntity blockEntity) {
        return renderer.shouldRenderOffScreen() || blockEntity instanceof TheEndGatewayBlockEntity;
    }
}
