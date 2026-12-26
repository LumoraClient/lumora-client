package dev.lumora.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.lumora.client.api.LumoraRuntime;
import dev.lumora.client.render.NameFxText;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.Scoreboard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** An addon draws the tab list instead of Minecraft (Lumora API 1.14 {@code TabList.replace}). */
@Mixin(PlayerTabOverlay.class)
public abstract class TabListRenderMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void lumora$replace(PoseStack pose, int width, Scoreboard scoreboard, Objective objective, CallbackInfo ci) {
        NameFxText.tabStart();
        if (LumoraRuntime.renderTabList(pose)) {
            ci.cancel();
        }
    }
}
