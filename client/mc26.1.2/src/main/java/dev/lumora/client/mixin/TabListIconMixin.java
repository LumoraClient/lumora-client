package dev.lumora.client.mixin;

import dev.lumora.api.render.NameTags;
import dev.lumora.client.render.NameFxText;
import dev.lumora.client.render.NameTagIcons;
import dev.lumora.core.tablist.TabListService;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Addon icons after names in the tab list (Lumora API 1.1 NameTags) and animated names (cosmetics). */
@Mixin(PlayerTabOverlay.class)
public abstract class TabListIconMixin {
    @Inject(method = "getNameForDisplay", at = @At("RETURN"), cancellable = true)
    private void lumora$icon(PlayerInfo player, CallbackInfoReturnable<Component> cir) {
        if (TabListService.plainNames()) {
            return;
        }
        Component name = cir.getReturnValue();
        Component decorated = NameTagIcons.decorate(name, player.getProfile().id(), NameTags.Place.TAB_LIST);
        if (decorated != name) {
            cir.setReturnValue(decorated);
        }
    }

    /** Animated names (cosmetics). Not required: other tab list mods change the same place. */
    @Redirect(method = "extractRenderState", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"), require = 0)
    private void lumora$animated(GuiGraphicsExtractor g, Font font, Component name, int x, int y, int color) {
        if (!NameFxText.tab(g, font, name, x, y, color)) {
            g.text(font, name, x, y, color);
        }
    }
}
