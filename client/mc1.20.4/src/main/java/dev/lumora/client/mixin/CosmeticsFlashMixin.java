package dev.lumora.client.mixin;

import dev.lumora.client.render.CosmeticsRender;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lumora "Cosmetics & Emotes": an emote can let the player flash white like a creeper. */
@Mixin(LivingEntityRenderer.class)
public abstract class CosmeticsFlashMixin {
    @Inject(method = "getWhiteOverlayProgress(Lnet/minecraft/world/entity/LivingEntity;F)F", at = @At("HEAD"), cancellable = true)
    private void lumora$flash(LivingEntity entity, float partial, CallbackInfoReturnable<Float> cir) {
        float flash = CosmeticsRender.flash(entity);
        if (flash > 0) {
            cir.setReturnValue(flash);
        }
    }
}
