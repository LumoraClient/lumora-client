package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.Culling;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.texture.TextureManager;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Player culling: of a player hidden behind opaque blocks ({@link EntityCullingMixin}) only the name tag is drawn, at the
 * same place and with the same light as after the model. Model, armour, cosmetics, shadow and fire are left out before any
 * of the player's render hooks start, so none of them is left half done. Only the world's entity pass comes through here;
 * figures in menus use {@code method_12446} directly.
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class PlayerNameOnlyMixin {
    @Shadow
    public TextureManager textureManager;

    @Shadow
    public abstract <T extends Entity> EntityRenderer<T> getRenderer(Entity entity);

    @Redirect(method = "method_12448", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/entity/EntityRenderDispatcher;method_12446(Lnet/minecraft/entity/Entity;DDDFFZ)V"))
    private void lumora$nameOnly(EntityRenderDispatcher self, Entity entity, double x, double y, double z, float yaw, float tickDelta,
                                 boolean noHitbox) {
        if (Culling.takeNameOnly(entity) && textureManager != null) {
            EntityRenderer<Entity> renderer = getRenderer(entity);
            if (renderer != null) {
                // PlayerEntityRenderer.render draws sneaking players this much lower, their names included
                ((EntityRendererInvoker) renderer).lumora$renderName(entity, x, entity.isSneaking() ? y - 0.125 : y, z);
                return;
            }
        }
        self.method_12446(entity, x, y, z, yaw, tickDelta, noHitbox);
    }
}
