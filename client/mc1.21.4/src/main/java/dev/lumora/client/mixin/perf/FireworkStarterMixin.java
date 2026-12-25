package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.ParticleKind;
import dev.lumora.core.perf.RenderLimits;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hidden firework particles: the exploding rocket expects every spark it asks for to exist, so it does not ask at all
 * (its sound and flash stay).
 */
@Mixin(targets = "net.minecraft.client.particle.FireworkParticles$Starter")
public abstract class FireworkStarterMixin {
    @Inject(method = "createParticle", at = @At("HEAD"), cancellable = true)
    private void lumora$hidden(CallbackInfo ci) {
        if (RenderLimits.hides(ParticleKind.FIREWORK)) {
            ci.cancel();
        }
    }
}
