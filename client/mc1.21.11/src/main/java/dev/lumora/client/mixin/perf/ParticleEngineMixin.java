package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.ParticleKinds;
import dev.lumora.core.perf.Particles;
import dev.lumora.core.perf.RenderLimits;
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
 * Particle limits: no new particles are taken when the limit is reached, and hidden groups are not created (particles
 * of blocks: {@link BlockParticlesMixin}). Also counts the ticks for the light remembered by {@link ParticleMixin}.
 */
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineMixin {
    @Shadow
    @Final
    private Map<ParticleRenderType, ParticleGroup<?>> particles;

    /** What is remembered per particle is only valid until the particles move again. */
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

    /**
     * The limit, before Minecraft counts the particle for its own limits. Invisible particles that make the sound of a
     * firework or spawn others and the ones with their own drawing (picked up items, elder guardian) are always taken.
     */
    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void lumora$limit(Particle particle, CallbackInfo ci) {
        if (!Particles.accept()) {
            ParticleRenderType type = particle.getGroup();
            if (type != ParticleRenderType.NO_RENDER && type != ParticleRenderType.ITEM_PICKUP && type != ParticleRenderType.ELDER_GUARDIANS) {
                ci.cancel();
            }
        }
    }

    /** Null is a normal result here (unknown type); the sparks of fireworks: {@link FireworkStarterMixin}. */
    @Inject(method = "createParticle", at = @At("HEAD"), cancellable = true)
    private void lumora$hidden(ParticleOptions options, double x, double y, double z, double xd, double yd, double zd,
                               CallbackInfoReturnable<Particle> cir) {
        if (RenderLimits.hidesAny() && ParticleKinds.hidden(options.getType())) {
            cir.setReturnValue(null);
        }
    }
}
