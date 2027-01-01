package dev.lumora.client.mixin;

import dev.lumora.core.worlds.FriendWorlds;
import net.minecraft.network.chat.Component;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.net.SocketAddress;

/** Only friends the Lumora server has announced get through a tunnel into the own world. */
@Mixin(PlayerList.class)
public abstract class GuestCheckMixin {
    @Inject(method = "canPlayerLogin", at = @At("HEAD"), cancellable = true)
    private void lumora$guest(SocketAddress address, NameAndId player, CallbackInfoReturnable<Component> cir) {
        String why = FriendWorlds.refuse(address, player.id());
        if (why != null) {
            cir.setReturnValue(Component.literal(why));
        }
    }
}
