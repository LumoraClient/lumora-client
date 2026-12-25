package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.ParticleKind;
import dev.lumora.core.perf.RenderLimits;
import net.minecraft.client.particle.FireworkParticles;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hidden firework particles: the starter of an explosion sets colour and trail of each spark it creates without a check
 * for null, so it must not ask for sparks at all. Sound and flash stay.
 */
@Mixin(FireworkParticles.Starter.class)
public abstract class FireworkStarterMixin {
    @Inject(method = "createParticle", at = @At("HEAD"), cancellable = true)
    private void lumora$noSparks(CallbackInfo ci) {
        if (RenderLimits.hides(ParticleKind.FIREWORK)) {
            ci.cancel();
        }
    }
}
