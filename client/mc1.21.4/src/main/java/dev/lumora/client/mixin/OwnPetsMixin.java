package dev.lumora.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.lumora.client.render.CosmeticsRender;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** The own pets in first person, where Minecraft leaves out their player: drawn after the entities of the level. Not required: other mods may change this place. */
@Mixin(LevelRenderer.class)
public abstract class OwnPetsMixin {
    @Inject(method = "renderEntities", at = @At("TAIL"), require = 0)
    private void lumora$ownPets(PoseStack pose, MultiBufferSource.BufferSource buffers, Camera camera, DeltaTracker delta,
                                 List<Entity> entities, CallbackInfo ci) {
        CosmeticsRender.pets(pose, buffers, camera, delta.getGameTimeDeltaPartialTick(true));
    }
}
