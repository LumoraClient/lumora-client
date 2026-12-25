package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.Culling;
import dev.lumora.core.perf.Cullable;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.RenderLimits;
import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Position;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Block entities Minecraft would draw are skipped when they are outside the view (Minecraft only checks their whole
 * 16x16x16 section), farther away than the module "Performance" allows for their kind, or completely hidden behind
 * opaque blocks (occlusion culler). 1.16.5: attached to the distance check the dispatcher does itself. Block entities
 * that reach far out of their block (beacon beams and structure blocks: {@code shouldRenderOffScreen}; end gateways with
 * their beam) are never skipped because of view or occlusion. The boxes cover the block and generously around and above
 * it (standing banners reach two blocks up, moving pistons one block to the side). Block entities drawn as items or in
 * menus do not come through here.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityCullingMixin {
    @Shadow
    public abstract <E extends BlockEntity> BlockEntityRenderer<E> getRenderer(E blockEntity);

    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/phys/Vec3;closerThan(Lnet/minecraft/core/Position;D)Z"))
    private boolean lumora$occlusion(Vec3 center, Position camera, double viewDistance, BlockEntity blockEntity) {
        BlockPos p = blockEntity.getBlockPos();
        int x = p.getX();
        int y = p.getY();
        int z = p.getZ();
        if (PerformanceEngine.blockEntities && !ViewFrustum.box(x - 1, y - 1, z - 1, x + 2, y + 3, z + 2)
                && !lumora$reachesFar(blockEntity)) {
            return false;
        }
        if (!center.closerThan(camera, viewDistance)) {
            return false;
        }
        if (RenderLimits.blockEntityDistances) {
            double dx = center.x - camera.x();
            double dy = center.y - camera.y();
            double dz = center.z - camera.z();
            if (RenderLimits.tooFar(Culling.kind(blockEntity), dx * dx + dy * dy + dz * dz)) {
                return false;
            }
        }
        OcclusionCuller culler = Culling.active();
        if (culler == null || lumora$reachesFar(blockEntity)) {
            return true;
        }
        return !culler.hidden((Cullable) blockEntity, x - 0.5, y - 0.5, z - 0.5, x + 1.5, y + 2.5, z + 1.5);
    }

    /** End gateways are not {@code shouldRenderOffScreen} in this version, but their beam is up to 256 blocks high. */
    @Unique
    private boolean lumora$reachesFar(BlockEntity blockEntity) {
        if (blockEntity instanceof TheEndGatewayBlockEntity) {
            return true;
        }
        BlockEntityRenderer<BlockEntity> renderer = getRenderer(blockEntity);
        return renderer == null || renderer.shouldRenderOffScreen(blockEntity);
    }
}
