package dev.lumora.client.mixin;

import dev.lumora.client.render.CosmeticsRender;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The own pets in first person ({@link OwnPetsMixin}): made ready together with the entities of the level. Not required: other mods may change this place. */
@Mixin(LevelExtractor.class)
public abstract class OwnPetsExtractMixin {
    @Inject(method = "extractVisibleEntities", at = @At("TAIL"), require = 0)
    private void lumora$extractOwnPets(Camera camera, Frustum frustum, DeltaTracker delta, LevelRenderState state, CallbackInfo ci) {
        CosmeticsRender.extractPets(camera, delta.getGameTimeDeltaPartialTick(true));
    }
}
