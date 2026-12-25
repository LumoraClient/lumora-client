package dev.lumora.client.perf;

import dev.lumora.core.perf.BlockEntityKind;
import dev.lumora.core.perf.RenderLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.phys.Vec3;

/** View distance of signs, heads, banners and chests (module "Performance"). */
public final class BlockEntityView {
    private BlockEntityView() {
    }

    /** Hanging signs are signs, trapped chests are chests; null for block entities without a setting. */
    private static BlockEntityKind kind(BlockEntity b) {
        if (b instanceof SignBlockEntity) {
            return BlockEntityKind.SIGN;
        }
        if (b instanceof ChestBlockEntity || b instanceof EnderChestBlockEntity || b instanceof ShulkerBoxBlockEntity) {
            return BlockEntityKind.CHEST;
        }
        if (b instanceof SkullBlockEntity) {
            return BlockEntityKind.HEAD;
        }
        return b instanceof BannerBlockEntity ? BlockEntityKind.BANNER : null;
    }

    /** Whether the block entity is farther from the camera than its setting allows. */
    public static boolean tooFar(BlockEntity b, BlockPos p, Vec3 camera) {
        double dx = p.getX() + 0.5 - camera.x;
        double dy = p.getY() + 0.5 - camera.y;
        double dz = p.getZ() + 0.5 - camera.z;
        return RenderLimits.tooFar(kind(b), dx * dx + dy * dy + dz * dz);
    }
}
