package dev.lumora.client.mixin;

import dev.lumora.client.api.McBuilding;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Building tools (Lumora API 1.16): a sign that was just replaced already has its text, so its editor stays closed. */
@Mixin(LocalPlayer.class)
public abstract class BuildingSignMixin {
    @Inject(method = "openTextEdit", at = @At("HEAD"), cancellable = true)
    private void lumora$replacedSign(SignBlockEntity sign, SignTextSlot slot, CallbackInfo ci) {
        if (McBuilding.answerSignEditor((LocalPlayer) (Object) this, sign, slot)) {
            ci.cancel();
        }
    }
}
