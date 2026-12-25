package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.Culling;
import dev.lumora.client.perf.NameOnly;
import net.minecraft.client.entity.ClientAvatarEntity;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Avatar;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Players completely hidden behind opaque blocks ({@link Culling#takeNameOnly}): after the part of the render state that
 * all living entities share (position, light, name tag), only what places the name tag is read; armour, held items,
 * cape, skin parts, cosmetics and emotes are left out. The fire is not drawn either.
 */
@Mixin(AvatarRenderer.class)
public abstract class NameOnlyExtractMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
            at = @At(value = "INVOKE", shift = At.Shift.AFTER,
                    target = "Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V"),
            cancellable = true)
    private void lumora$nameOnly(Avatar entity, AvatarRenderState state, float partialTicks, CallbackInfo ci) {
        if (!Culling.takeNameOnly(entity)) {
            return;
        }
        ((NameOnly) state).lumora$nameOnly(true);
        ClientAvatarEntity avatar = (ClientAvatarEntity) entity;
        state.id = entity.getId();
        state.skin = avatar.getSkin(); // chooses the renderer
        state.isCrouching = entity.isCrouching(); // both move the name tag
        state.showExtraEars = avatar.showExtraEars();
        state.displayFireAnimation = false;
        ci.cancel();
    }
}
