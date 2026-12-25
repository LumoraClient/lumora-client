package dev.lumora.client.mixin.perf;

import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.lumora.client.perf.ParticleKinds;
import dev.lumora.client.perf.ParticleView;
import dev.lumora.core.perf.ParticleKind;
import dev.lumora.core.perf.Particles;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.RenderLimits;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.Queue;

/**
 * Particle optimization and particle limits: particles outside the view are not drawn (this version draws every
 * particle in the world), no new ones are taken when the limit is reached, and hidden groups are not created. Particles
 * with their own drawing (item pickup, elder guardian) are drawn by another method and never skipped.
 */
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineMixin {
    @Shadow
    @Final
    private Map<ParticleRenderType, Queue<Particle>> particles;

    @Redirect(method = "renderParticleType", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/particle/Particle;render(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/client/Camera;F)V"))
    private static void lumora$inView(Particle particle, VertexConsumer consumer, Camera camera, float partialTick) {
        if (!PerformanceEngine.particles || ((ParticleView) particle).lumora$inView(partialTick)) {
            particle.render(consumer, camera, partialTick);
        }
    }

    /** What is remembered per particle is only valid until the particles move again. */
    @Inject(method = "tick", at = @At("HEAD"))
    private void lumora$clock(CallbackInfo ci) {
        Particles.clock++;
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void lumora$count(CallbackInfo ci) {
        int total = 0;
        for (Queue<Particle> queue : particles.values()) {
            total += queue.size();
        }
        Particles.ticked(total);
    }

    @Inject(method = "clearParticles", at = @At("RETURN"))
    private void lumora$cleared(CallbackInfo ci) {
        Particles.ticked(0);
    }

    /**
     * The limit. Invisible particles that make the sound of a firework or spawn others and the ones with their own
     * drawing (picked up items, elder guardian) are always taken.
     */
    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void lumora$limit(Particle particle, CallbackInfo ci) {
        if (!Particles.accept()) {
            ParticleRenderType type = particle.getRenderType();
            if (type != ParticleRenderType.NO_RENDER && type != ParticleRenderType.CUSTOM) {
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

    /** Particles of breaking ({@code destroy}) and hitting ({@code crack}) a block are created without their type. */
    @Inject(method = {"destroy", "crack"}, at = @At("HEAD"), cancellable = true)
    private void lumora$hiddenBlocks(CallbackInfo ci) {
        if (RenderLimits.hides(ParticleKind.BLOCK)) {
            ci.cancel();
        }
    }
}
