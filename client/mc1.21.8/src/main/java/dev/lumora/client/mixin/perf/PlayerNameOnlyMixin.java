package dev.lumora.client.mixin.perf;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.lumora.client.perf.NameOnly;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Player culling: of a player hidden behind blocks whose name shows ({@link EntityCullingMixin}) only the last step of
 * this method is done, the name tag drawn by {@link EntityRenderer}; Minecraft does it with the same pose (everything the
 * model needed is popped before). Model, armour, layers and cosmetics are skipped.
 */
@Mixin(LivingEntityRenderer.class)
public abstract class PlayerNameOnlyMixin<T extends LivingEntity, S extends LivingEntityRenderState> extends EntityRenderer<T, S> {
    protected PlayerNameOnlyMixin(EntityRendererProvider.Context context) {
        super(context);
    }

    @Inject(method = "render(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"), cancellable = true)
    private void lumora$nameOnly(S state, PoseStack pose, MultiBufferSource buffers, int light, CallbackInfo ci) {
        if (((NameOnly) state).lumora$nameOnly()) {
            super.render(state, pose, buffers, light);
            ci.cancel();
        }
    }
}
