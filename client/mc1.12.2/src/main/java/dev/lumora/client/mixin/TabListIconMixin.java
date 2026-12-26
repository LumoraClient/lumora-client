package dev.lumora.client.mixin;

import dev.lumora.api.render.NameTags;
import dev.lumora.client.render.NameFxText;
import dev.lumora.client.render.NameTagIcons;
import dev.lumora.core.tablist.TabListService;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.hud.PlayerListHud;
import net.minecraft.client.network.PlayerListEntry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Addon icons after names in the tab list (Lumora API 1.1 NameTags, plain-text fallback on this version) and animated names (cosmetics). */
@Mixin(PlayerListHud.class)
public abstract class TabListIconMixin {
    @Inject(method = "getPlayerName", at = @At("RETURN"), cancellable = true)
    private void lumora$icon(PlayerListEntry entry, CallbackInfoReturnable<String> cir) {
        if (TabListService.plainNames()) {
            return;
        }
        String name = cir.getReturnValue();
        String decorated = NameTagIcons.decorate(name, entry.getProfile().getId(), NameTags.Place.TAB_LIST);
        if (!decorated.equals(name)) {
            cir.setReturnValue(decorated);
        }
    }

    /** Animated names (cosmetics); header, footer and other rows are drawn as usual. Not required: other mods change the same place. */
    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/font/TextRenderer;drawWithShadow(Ljava/lang/String;FFI)I"), require = 0)
    private int lumora$animated(TextRenderer font, String text, float x, float y, int color) {
        return NameFxText.tab(font, text, x, y, color) ? 0 : font.drawWithShadow(text, x, y, color);
    }
}
