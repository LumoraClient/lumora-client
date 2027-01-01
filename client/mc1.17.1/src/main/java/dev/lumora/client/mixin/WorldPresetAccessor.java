package dev.lumora.client.mixin;

import net.minecraft.client.gui.screens.worldselection.WorldPreset;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** World types that are private in Minecraft 1.17.1. */
@Mixin(WorldPreset.class)
public interface WorldPresetAccessor {
    @Accessor("FLAT")
    static WorldPreset lumora$flat() {
        throw new AssertionError();
    }

    @Accessor("LARGE_BIOMES")
    static WorldPreset lumora$largeBiomes() {
        throw new AssertionError();
    }
}
