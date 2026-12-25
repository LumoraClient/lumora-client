package dev.lumora.client.mixin;

import dev.lumora.core.extras.NameTagsModule;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The figure in the inventory never carries the own name tag ({@link NameTagOwnMixin}), as in Minecraft. */
@Mixin(InventoryScreen.class)
public abstract class NameTagMenuMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;", at = @At("HEAD"))
    private static void lumora$menuStart(CallbackInfoReturnable<?> ci) {
        NameTagsModule.menu(true);
    }

    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;", at = @At("RETURN"))
    private static void lumora$menuEnd(CallbackInfoReturnable<?> ci) {
        NameTagsModule.menu(false);
    }
}
