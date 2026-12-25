package dev.lumora.client.mixin.perf;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.lumora.client.perf.NameOnly;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws only the name tag of a player who is completely hidden behind opaque blocks: the same call Minecraft ends with
 * after the model and its layers (there the pose is back where it was at the start), so the tag, addon icons and lines
 * are exactly where they always are.
 */
@Mixin(LivingEntityRenderer.class)
public abstract class NameOnlySubmitMixin<T extends LivingEntity, S extends LivingEntityRenderState, M extends EntityModel<? super S>>
        extends EntityRenderer<T, S> {
    protected NameOnlySubmitMixin(EntityRendererProvider.Context context) {
        super(context);
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "submit(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
            at = @At("HEAD"), cancellable = true)
    private void lumora$nameOnly(LivingEntityRenderState state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera,
                                 CallbackInfo ci) {
        if (state instanceof AvatarRenderState && ((NameOnly) state).lumora$nameOnly()) {
            super.submit((S) state, pose, collector, camera);
            ci.cancel();
        }
    }
}
