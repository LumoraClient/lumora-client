package dev.lumora.client.mixin;

import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.world.Difficulty;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The choices in Minecraft's create world screen (filled in from Lumora's menu). */
@Mixin(CreateWorldScreen.class)
public interface CreateWorldScreenAccessor {
    @Accessor("initName")
    void lumora$name(String name);

    @Accessor("difficulty")
    void lumora$difficulty(Difficulty difficulty);

    @Accessor("modeButton")
    CycleButton<?> lumora$modeButton();

    @Accessor("commandsButton")
    CycleButton<Boolean> lumora$commandsButton();

    @Accessor("commands")
    boolean lumora$commands();

    @Accessor("commands")
    void lumora$commands(boolean commands);

    /** The player chose the cheats setting: it no longer follows the game mode. */
    @Accessor("commandsChanged")
    void lumora$commandsChanged(boolean changed);

    @Invoker("onCreate")
    void lumora$create();
}
