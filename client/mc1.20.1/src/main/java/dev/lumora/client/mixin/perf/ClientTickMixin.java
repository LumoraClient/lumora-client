package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.Particles;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A client tick begins: the light of the particles, remembered for one tick, is looked up again.
 */
@Mixin(Minecraft.class)
public abstract class ClientTickMixin {
    @Inject(method = "tick", at = @At("HEAD"))
    private void lumora$perfTick(CallbackInfo ci) {
        Particles.clock++;
    }
}
