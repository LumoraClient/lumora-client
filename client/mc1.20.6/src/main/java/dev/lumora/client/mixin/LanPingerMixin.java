package dev.lumora.client.mixin;

import dev.lumora.core.worlds.FriendWorlds;
import net.minecraft.client.server.LanServerPinger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A world that is open only for friends over Lumora is not announced in the home network, where nobody could join it. */
@Mixin(LanServerPinger.class)
public abstract class LanPingerMixin {
    @Inject(method = "run", at = @At("HEAD"), cancellable = true)
    private void lumora$quiet(CallbackInfo ci) {
        if (FriendWorlds.local()) {
            ci.cancel();
        }
    }
}
