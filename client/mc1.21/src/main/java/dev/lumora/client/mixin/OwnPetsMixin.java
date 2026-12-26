package dev.lumora.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.lumora.client.render.CosmeticsRender;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The own pets in first person, where Minecraft leaves out their player: drawn after the entities of the level. Not required: other mods may change this place. */
@Mixin(LevelRenderer.class)
public abstract class OwnPetsMixin {
    @Inject(method = "renderLevel", at = @At(value = "CONSTANT", args = "stringValue=blockentities"), require = 0)
    private void lumora$ownPets(DeltaTracker delta, boolean outline, Camera camera, GameRenderer gameRenderer,
                                 LightTexture light, Matrix4f view, Matrix4f projection, CallbackInfo ci) {
        // the camera's rotation is in the model-view matrix, as for the entities
        CosmeticsRender.pets(new PoseStack(), Minecraft.getInstance().renderBuffers().bufferSource(), camera, delta.getGameTimeDeltaPartialTick(true));
    }
}
