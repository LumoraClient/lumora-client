package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.Culling;
import dev.lumora.core.perf.Cullable;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.RenderLimits;
import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.EndGatewayBlockEntity;
import net.minecraft.block.entity.MobSpawnerBlockEntity;
import net.minecraft.block.entity.PistonBlockEntity;
import net.minecraft.block.entity.SkullBlockEntity;
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher;
import net.minecraft.client.render.block.entity.BlockEntityRenderer;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Block entity culling: a block entity that is outside the view (Minecraft only checks its 16x16x16 section), farther away
 * than the limit for its kind or found completely hidden behind opaque blocks by the occlusion culler is not drawn. Block
 * entities drawn regardless of where they are (the beacon beam: {@code isGlobalRenderer}) are never culled. The boxes
 * cover the block and generously around and above it (standing banners reach two blocks up, a double chest is drawn by its
 * western or northern half). Only the world comes through this method: items and menus use another one.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityCullingMixin {
    @Shadow
    public double cameraX;
    @Shadow
    public double cameraY;
    @Shadow
    public double cameraZ;

    @Shadow
    public abstract <T extends BlockEntity> BlockEntityRenderer<T> getRenderer(BlockEntity blockEntity);

    @Inject(method = "renderEntity(Lnet/minecraft/block/entity/BlockEntity;FI)V", at = @At("HEAD"), cancellable = true)
    private void lumora$occlusion(BlockEntity blockEntity, float tickDelta, int breakStage, CallbackInfo ci) {
        // the distance Minecraft compares with its own limit right after this
        if (RenderLimits.blockEntityDistances
                && RenderLimits.tooFar(Culling.kind(blockEntity), blockEntity.getSquaredDistance(cameraX, cameraY, cameraZ))) {
            ci.cancel();
            return;
        }
        boolean view = PerformanceEngine.blockEntities && ViewFrustum.isSet();
        OcclusionCuller culler = Culling.active();
        if (!view && culler == null) {
            return;
        }
        BlockPos p = blockEntity.getPos();
        int x = p.getX();
        int y = p.getY();
        int z = p.getZ();
        if (view && !ViewFrustum.box(x - 1, y - 1, z - 1, x + 2, y + 3, z + 2)) {
            // the entity in a spawner can be larger than the box (ender dragon)
            if (!(blockEntity instanceof MobSpawnerBlockEntity) && lumora$inItsBlock(blockEntity)) {
                ci.cancel();
            }
            return;
        }
        if (culler == null || !lumora$inItsBlock(blockEntity)) {
            return;
        }
        double near = blockEntity instanceof SkullBlockEntity ? 0.75 : 0.5; // the snout of a dragon head
        double far = blockEntity instanceof ChestBlockEntity ? 2.0 : 1.0 + near;
        if (culler.hidden((Cullable) blockEntity, x - near, y - 0.5, z - near, x + far, y + 2.5, z + far)) {
            ci.cancel();
        }
    }

    /**
     * Has a renderer that only draws around its block. Not so: the beam of an end gateway (Minecraft does not name it) and a
     * moving piston (up to a block beside its own one, for two ticks).
     */
    @Unique
    private boolean lumora$inItsBlock(BlockEntity blockEntity) {
        BlockEntityRenderer<BlockEntity> renderer = getRenderer(blockEntity);
        return renderer != null && !renderer.method_12410(blockEntity)
                && !(blockEntity instanceof PistonBlockEntity) && !(blockEntity instanceof EndGatewayBlockEntity);
    }
}
