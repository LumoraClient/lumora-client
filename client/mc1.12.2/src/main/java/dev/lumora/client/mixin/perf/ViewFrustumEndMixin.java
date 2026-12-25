package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Entities, block entities and particles of the frame are drawn: the view frustum no longer applies (hand, HUD and menus
 * draw with other matrices). The weather comes right after the particles and is always reached.
 */
@Mixin(GameRenderer.class)
public abstract class ViewFrustumEndMixin {
    @Inject(method = "renderWorld(IFJ)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/GameRenderer;renderWeather(F)V"))
    private void lumora$frustumEnd(int pass, float tickDelta, long limit, CallbackInfo ci) {
        ViewFrustum.clear();
    }
}
