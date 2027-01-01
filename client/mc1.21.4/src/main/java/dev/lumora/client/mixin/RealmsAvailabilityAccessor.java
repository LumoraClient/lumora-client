package dev.lumora.client.mixin;

import com.mojang.realmsclient.RealmsAvailability;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.concurrent.CompletableFuture;

/** Whether the account may use Realms, asked once; null: asked again. */
@Mixin(RealmsAvailability.class)
public interface RealmsAvailabilityAccessor {
    @Accessor("future")
    static void lumora$setFuture(CompletableFuture<RealmsAvailability.Result> value) {
        throw new AssertionError(); // replaced by Mixin
    }
}
