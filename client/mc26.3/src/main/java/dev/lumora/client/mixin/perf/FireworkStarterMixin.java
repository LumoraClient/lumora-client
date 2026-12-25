package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.ParticleKind;
import dev.lumora.core.perf.RenderLimits;
import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.client.particle.FireworkParticles;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hidden firework particles: Minecraft colours the spark it just created without a null check, so none is asked for. */
@Mixin(FireworkParticles.Starter.class)
public abstract class FireworkStarterMixin {
    @Inject(method = "createParticle", at = @At("HEAD"), cancellable = true)
    private void lumora$hidden(double x, double y, double z, double xa, double ya, double za, IntList rgbColors, IntList fadeColors,
                               boolean trail, boolean twinkle, CallbackInfo ci) {
        if (RenderLimits.hides(ParticleKind.FIREWORK)) {
            ci.cancel();
        }
    }
}
