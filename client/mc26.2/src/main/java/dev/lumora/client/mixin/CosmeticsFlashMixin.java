package dev.lumora.client.mixin;

import dev.lumora.client.render.CosmeticsHolder;
import dev.lumora.client.render.CosmeticsRender;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lumora "Cosmetics & Emotes": an emote can let the player flash white like a creeper. */
@Mixin(LivingEntityRenderer.class)
public abstract class CosmeticsFlashMixin {
    @Inject(method = "getWhiteOverlayProgress(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;)F", at = @At("HEAD"), cancellable = true)
    private void lumora$flash(LivingEntityRenderState state, CallbackInfoReturnable<Float> cir) {
        float flash = state instanceof CosmeticsHolder holder ? CosmeticsRender.flash(holder.lumora$cosmetics()) : 0;
        if (flash > 0) {
            cir.setReturnValue(flash);
        }
    }
}
