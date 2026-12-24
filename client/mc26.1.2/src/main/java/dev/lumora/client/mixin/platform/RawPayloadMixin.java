package dev.lumora.client.mixin.platform;

import dev.lumora.client.platform.Channels;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lumora's payloads are plain bytes and are written as such. The codec looked up by channel id may belong to another
 * mod (Fabric API registers one for {@code minecraft:register}); it would fail on {@link Channels.Raw} with a
 * ClassCastException, which disconnects the player ("Failed to encode packet ... custom_payload").
 */
@Mixin(targets = "net.minecraft.network.protocol.common.custom.CustomPacketPayload$1")
public abstract class RawPayloadMixin {
    @Inject(method = "encode(Lnet/minecraft/network/FriendlyByteBuf;Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;)V",
            at = @At("HEAD"), cancellable = true)
    private void lumora$encodeRaw(FriendlyByteBuf buf, CustomPacketPayload payload, CallbackInfo ci) {
        if (payload instanceof Channels.Raw raw) {
            Channels.write(buf, raw);
            ci.cancel();
        }
    }
}
