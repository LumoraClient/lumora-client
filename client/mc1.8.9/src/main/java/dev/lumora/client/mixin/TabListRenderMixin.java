package dev.lumora.client.mixin;

import dev.lumora.client.api.LumoraRuntime;
import dev.lumora.client.render.NameFxText;
import net.minecraft.client.gui.hud.PlayerListHud;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.ScoreboardObjective;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** An addon draws the tab list instead of Minecraft (Lumora API 1.14 {@code TabList.replace}). */
@Mixin(PlayerListHud.class)
public abstract class TabListRenderMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void lumora$replace(int width, Scoreboard scoreboard, ScoreboardObjective objective, CallbackInfo ci) {
        NameFxText.tabStart();
        if (LumoraRuntime.renderTabList()) {
            ci.cancel();
        }
    }
}
