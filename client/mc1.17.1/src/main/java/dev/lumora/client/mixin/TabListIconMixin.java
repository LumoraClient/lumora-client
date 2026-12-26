package dev.lumora.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.lumora.api.render.NameTags;
import dev.lumora.client.render.NameFxText;
import dev.lumora.client.render.NameTagIcons;
import dev.lumora.core.tablist.TabListService;
import net.minecraft.client.gui.Font;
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
        Component decorated = NameTagIcons.decorate(name, player.getProfile().getId(), NameTags.Place.TAB_LIST);
        if (decorated != name) {
            cir.setReturnValue(decorated);
        }
    }

    /** Animated names (cosmetics). Not required: other tab list mods change the same place. */
    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/Font;drawShadow(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/network/chat/Component;FFI)I"), require = 0)
    private int lumora$animated(Font font, PoseStack pose, Component name, float x, float y, int color) {
        return NameFxText.tab(pose, font, name, x, y, color) ? 0 : font.drawShadow(pose, name, x, y, color);
    }
}
