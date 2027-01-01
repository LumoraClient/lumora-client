package dev.lumora.client.mixin;

import net.minecraft.client.gui.screen.world.CreateWorldScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The choices in Minecraft's create world screen (filled in from Lumora's menu). */
@Mixin(CreateWorldScreen.class)
public interface CreateWorldScreenAccessor {
    @Accessor("levelName")
    void lumora$name(String name);

    @Accessor("gamemodeName")
    void lumora$mode(String mode);

    @Accessor("hardcore")
    void lumora$hardcore(boolean hardcore);

    @Accessor("tweakedCheats")
    void lumora$cheats(boolean cheats);

    /** The player chose the cheats setting: it no longer follows the game mode. */
    @Accessor("cheatsEnabled")
    void lumora$cheatsChosen(boolean chosen);

    @Accessor("structures")
    void lumora$structures(boolean structures);

    @Accessor("bonusChest")
    void lumora$bonusChest(boolean bonusChest);

    @Accessor("seed")
    void lumora$seed(String seed);

    @Accessor("generatorType")
    void lumora$type(int index);

    @Invoker("buttonClicked")
    void lumora$click(ButtonWidget button);
}
