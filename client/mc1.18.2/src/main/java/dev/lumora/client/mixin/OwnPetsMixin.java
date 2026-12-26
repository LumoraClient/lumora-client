package dev.lumora.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Matrix4f;
import dev.lumora.client.render.CosmeticsRender;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The own pets in first person, where Minecraft leaves out their player: drawn after the entities of the level. Not required: other mods may change this place. */
@Mixin(LevelRenderer.class)
public abstract class OwnPetsMixin {
    @Inject(method = "renderLevel", at = @At(value = "CONSTANT", args = "stringValue=blockentities"), require = 0)
    private void lumora$ownPets(PoseStack pose, float partialTick, long nanos, boolean outline, Camera camera,
                                 GameRenderer gameRenderer, LightTexture light, Matrix4f projection, CallbackInfo ci) {
        CosmeticsRender.pets(pose, Minecraft.getInstance().renderBuffers().bufferSource(), camera, partialTick);
    }
}
