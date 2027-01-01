package dev.lumora.client.mixin;

import dev.lumora.core.worlds.FriendWorlds;
import net.minecraft.server.network.ServerConnectionListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.net.InetAddress;

/** A world that is opened for friends over Lumora can only be reached from this computer, where the tunnels end. */
@Mixin(ServerConnectionListener.class)
public abstract class LocalWorldMixin {
    @ModifyVariable(method = "startTcpServerListener", at = @At("HEAD"), argsOnly = true)
    private InetAddress lumora$local(InetAddress address) {
        return FriendWorlds.bind(address);
    }
}
