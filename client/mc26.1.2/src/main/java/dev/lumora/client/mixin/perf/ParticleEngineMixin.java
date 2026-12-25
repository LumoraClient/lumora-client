package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.ParticleKinds;
import dev.lumora.core.perf.Particles;
import dev.lumora.core.perf.RenderLimits;
import net.minecraft.client.particle.NoRenderParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

/**
 * Number and limits of the particles: a particle above the limit is dropped before Minecraft counts it, hidden groups
 * are not created at all (null, which Minecraft also returns for types without a provider; the one caller that needs
 * the particle is handled by {@link FireworkStarterMixin}). Invisible particles are never dropped: they only create
 * others (which count on their own) and play the sounds of fireworks. Without limits it only counts.
 */
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineMixin {
    @Shadow
    @Final
    private Map<ParticleRenderType, ParticleGroup<?>> particles;

    @Inject(method = "createParticle", at = @At("HEAD"), cancellable = true)
    private void lumora$hidden(ParticleOptions options, double x, double y, double z, double xa, double ya, double za,
                               CallbackInfoReturnable<Particle> cir) {
        if (RenderLimits.hidesAny() && ParticleKinds.hidden(options.getType())) {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void lumora$limit(Particle particle, CallbackInfo ci) {
        if (!Particles.accept() && !(particle instanceof NoRenderParticle)) {
            ci.cancel();
        }
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void lumora$clock(CallbackInfo ci) {
        Particles.clock++;
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void lumora$count(CallbackInfo ci) {
        int total = 0;
        for (ParticleGroup<?> group : particles.values()) {
            total += group.size();
        }
        Particles.ticked(total);
    }

    @Inject(method = "clearParticles", at = @At("RETURN"))
    private void lumora$cleared(CallbackInfo ci) {
        Particles.ticked(0);
    }
}
