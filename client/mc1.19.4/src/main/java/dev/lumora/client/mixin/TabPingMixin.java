package dev.lumora.client.mixin;

import dev.lumora.client.api.McHudGraphics;
import dev.lumora.core.extras.TabModule;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.lumora.client.compat.GuiGraphics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Lumora tab module: ping in milliseconds instead of the signal bars. */
@Mixin(PlayerTabOverlay.class)
public abstract class TabPingMixin {
    @Unique
    private static final McHudGraphics LUMORA_G = new McHudGraphics();

    @Inject(method = "renderPingIcon", at = @At("HEAD"), cancellable = true)
    private void lumora$ping(PoseStack pose, int width, int x, int y, PlayerInfo info, CallbackInfo ci) {
        TabModule t = TabModule.active();
        if (t == null || !t.pingNumbers()) {
            return;
        }
        ci.cancel();
        TabModule.drawPing(LUMORA_G.with(GuiGraphics.of(pose)), info.getLatency(), x + width - 1, y);
    }

    /** Room for the number in the width of the columns. Not required: other ping mods change the same place. */
    @ModifyConstant(method = "render", constant = @Constant(intValue = 13), require = 0)
    private int lumora$pingSpace(int vanilla) {
        var connection = Minecraft.getInstance().getConnection();
        int highest = 0;
        if (connection != null) {
            for (PlayerInfo entry : connection.getListedOnlinePlayers()) {
                highest = Math.max(highest, entry.getLatency());
            }
        }
        return TabModule.pingSpace(LUMORA_G, vanilla, highest);
    }
}
