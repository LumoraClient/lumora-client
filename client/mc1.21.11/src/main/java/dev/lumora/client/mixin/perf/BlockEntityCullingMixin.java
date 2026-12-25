package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.BlockEntityView;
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
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Block entity culling: a block entity Minecraft would draw is skipped when its box is outside the view (Minecraft only
 * checks its 16x16x16 section), when it is farther away than the module allows, or when the occlusion culler found it
 * completely hidden behind opaque blocks. Block entities drawn regardless of where they are (beacon beams, structure
 * blocks: {@code shouldRenderOffScreen}) and end gateways (their beam reaches far out of the box) are never culled. The
 * box covers the block and generously around and above it (standing banners reach two blocks up, pistons move by one).
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityCullingMixin {
    @SuppressWarnings({"rawtypes", "unchecked"})
    @Redirect(method = "tryExtractRenderState", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;shouldRender(Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/world/phys/Vec3;)Z"))
    private boolean lumora$occlusion(BlockEntityRenderer renderer, BlockEntity blockEntity, Vec3 camera) {
        boolean bounded = !renderer.shouldRenderOffScreen() && !(blockEntity instanceof TheEndGatewayBlockEntity);
        BlockPos p = blockEntity.getBlockPos();
        int x = p.getX();
        int y = p.getY();
        int z = p.getZ();
        if (bounded && PerformanceEngine.blockEntities && !ViewFrustum.box(x - 1, y - 1, z - 1, x + 2, y + 3, z + 2)) {
            return false;
        }
        if (!renderer.shouldRender(blockEntity, camera)) {
            return false;
        }
        if (RenderLimits.blockEntityDistances && BlockEntityView.tooFar(blockEntity, p, camera)) {
            return false;
        }
        OcclusionCuller culler = Culling.active();
        return culler == null || !bounded
                || !culler.hidden((Cullable) blockEntity, x - 0.5, y - 0.5, z - 0.5, x + 1.5, y + 2.5, z + 1.5);
    }
}
