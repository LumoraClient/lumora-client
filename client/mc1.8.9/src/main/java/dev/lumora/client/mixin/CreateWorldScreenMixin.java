package dev.lumora.client.mixin;

import dev.lumora.client.api.NewWorldDifficulty;
import net.minecraft.client.gui.screen.world.CreateWorldScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.world.Difficulty;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Remembers the difficulty chosen in Lumora's menu until this screen creates its world. */
@Mixin(CreateWorldScreen.class)
public abstract class CreateWorldScreenMixin implements NewWorldDifficulty.Holder {
    @Unique
    private Difficulty lumora$difficulty;

    @Override
    public void lumora$difficulty(Difficulty difficulty) {
        lumora$difficulty = difficulty;
    }

    @Inject(method = "buttonClicked", at = @At("HEAD"))
    private void lumora$create(ButtonWidget button, CallbackInfo ci) {
        if (button.active && button.id == 0) {
            NewWorldDifficulty.set(lumora$difficulty);
        }
    }
}
