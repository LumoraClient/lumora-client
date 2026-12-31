package dev.lumora.client.mixin;

import dev.lumora.client.render.CosmeticsRender;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lumora "Cosmetics & Emotes": an emote can let the player flash white like a creeper. */
@Mixin(LivingEntityRenderer.class)
public abstract class CosmeticsFlashMixin {
    @Inject(method = "method_5776(Lnet/minecraft/entity/LivingEntity;FF)I", at = @At("HEAD"), cancellable = true)
    private void lumora$flash(LivingEntity entity, float brightness, float partial, CallbackInfoReturnable<Integer> cir) {
        float flash = CosmeticsRender.flash(entity);
        if (flash > 0) {
            cir.setReturnValue((int) (flash * 0.7f * 255) << 24 | 0xFFFFFF);
        }
    }
}
