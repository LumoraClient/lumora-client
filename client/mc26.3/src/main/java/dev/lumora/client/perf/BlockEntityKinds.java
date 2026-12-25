package dev.lumora.client.perf;

import dev.lumora.core.perf.BlockEntityKind;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SkullBlockEntity;

/** The group of a block entity whose view distance can be shortened. */
public final class BlockEntityKinds {
    private BlockEntityKinds() {
    }

    /** The group, or null if the block entity belongs to none (hanging signs are signs, trapped chests are chests). */
    public static BlockEntityKind of(BlockEntity e) {
        if (e instanceof SignBlockEntity) {
            return BlockEntityKind.SIGN;
        }
        if (e instanceof ChestBlockEntity || e instanceof EnderChestBlockEntity || e instanceof ShulkerBoxBlockEntity) {
            return BlockEntityKind.CHEST;
        }
        if (e instanceof SkullBlockEntity) {
            return BlockEntityKind.HEAD;
        }
        return e instanceof BannerBlockEntity ? BlockEntityKind.BANNER : null;
    }
}
