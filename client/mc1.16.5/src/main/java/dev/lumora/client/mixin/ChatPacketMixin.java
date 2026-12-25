package dev.lumora.client.mixin;

import dev.lumora.core.extras.ChatModule;
import net.minecraft.network.protocol.game.ServerboundChatPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** Lumora chat module: commands longer than Minecraft's 256 characters where the server takes them (singleplayer). */
@Mixin(ServerboundChatPacket.class)
public abstract class ChatPacketMixin {
    /** The length check and the cut in the constructor, the only place where the client shortens a sent text. */
    @ModifyConstant(method = "<init>(Ljava/lang/String;)V", constant = @Constant(intValue = 256))
    private int lumora$long(int max, String text) {
        return ChatModule.sendLimit(text, max);
    }
}
