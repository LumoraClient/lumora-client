package dev.lumora.client.mixin;

import dev.lumora.core.extras.ChatModule;
import net.minecraft.network.packet.c2s.play.ChatMessageC2SPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * Lumora chat module: the packet cuts its text at 100 characters, as many as a server reads. In singleplayer the packet
 * object itself reaches the server, so longer commands work there.
 */
@Mixin(ChatMessageC2SPacket.class)
public abstract class ChatPacketMixin {
    @ModifyConstant(method = "<init>(Ljava/lang/String;)V", constant = @Constant(intValue = 100))
    private int lumora$long(int max, String message) {
        return ChatModule.sendLimit(message, max);
    }
}
