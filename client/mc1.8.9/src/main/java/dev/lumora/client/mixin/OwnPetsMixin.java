package dev.lumora.client.mixin;

import dev.lumora.client.render.CosmeticsRender;
import net.minecraft.client.render.CameraView;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The own pets in first person, where Minecraft leaves out their player: drawn after the entities of the world. Not required: other mods may change this place. */
@Mixin(WorldRenderer.class)
public abstract class OwnPetsMixin {
    @Inject(method = "renderEntities", at = @At(value = "CONSTANT", args = "stringValue=blockentities"), require = 0)
    private void lumora$ownPets(Entity camera, CameraView view, float tickDelta, CallbackInfo ci) {
        CosmeticsRender.pets(camera, tickDelta);
    }
}
