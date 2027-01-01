package dev.lumora.client.mixin;

import dev.lumora.client.api.NewWorld;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fills in the choices from Lumora's create world menu before Minecraft's screen builds its tabs from them. */
@Mixin(CreateWorldScreen.class)
public abstract class CreateWorldScreenMixin {
    @Shadow
    @Final
    private WorldCreationUiState uiState;

    @Inject(method = "init", at = @At("HEAD"))
    private void lumora$fill(CallbackInfo ci) {
        NewWorld.fill(uiState);
    }
}
