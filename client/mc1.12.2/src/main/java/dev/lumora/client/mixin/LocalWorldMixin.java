package dev.lumora.client.mixin;

import dev.lumora.client.api.McWorldHost;
import dev.lumora.core.worlds.FriendWorlds;
import net.minecraft.server.ServerNetworkIo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.net.InetAddress;

/** A world that is opened for friends over Lumora can only be reached from this computer, where the tunnels end. */
@Mixin(ServerNetworkIo.class)
public abstract class LocalWorldMixin {
    @ModifyVariable(method = "bind", at = @At("HEAD"), argsOnly = true)
    private InetAddress lumora$local(InetAddress address) {
        return FriendWorlds.bind(address);
    }

    @Inject(method = "bind", at = @At("RETURN"))
    private void lumora$port(InetAddress address, int port, CallbackInfo ci) {
        McWorldHost.bound(port);
    }
}
