package dev.lumora.client.mixin;

import net.minecraft.client.gui.screens.worldselection.WorldGenSettingsComponent;
import net.minecraft.client.gui.screens.worldselection.WorldPreset;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Optional;
import java.util.OptionalLong;

/** Seed, world type and generator settings of Minecraft's create world screen (filled in from Lumora's menu). */
@Mixin(WorldGenSettingsComponent.class)
public interface WorldGenSettingsAccessor {
    @Accessor("settings")
    WorldGenSettings lumora$settings();

    @Accessor("settings")
    void lumora$settings(WorldGenSettings settings);

    @Accessor("preset")
    void lumora$preset(Optional<WorldPreset> preset);

    @Accessor("seed")
    void lumora$seed(OptionalLong seed);
}
