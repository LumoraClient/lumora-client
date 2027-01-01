package dev.lumora.client.mixin;

import com.mojang.realmsclient.client.RealmsClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The client Realms keeps for the account of the start of the game; null: a new one for the account of now. */
@Mixin(RealmsClient.class)
public interface RealmsClientAccessor {
    @Accessor("realmsClientInstance")
    static void lumora$setInstance(RealmsClient value) {
        throw new AssertionError(); // replaced by Mixin
    }
}
