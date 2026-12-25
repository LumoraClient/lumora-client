package dev.lumora.client.mixin.perf;

import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.lumora.client.perf.ParticleGroupHolder;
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
 * Particles: Minecraft builds the vertices of every particle, also of those behind the camera; the ones outside the view
 * are left out. Also the clock of the remembered light ({@link ParticleMixin}), the particle limit and the hidden groups
 * of the module "Performance". A dropped particle was never counted anywhere, and every caller of
 * {@code createParticle} accepts null (it already gets it for types without a provider), except the firework
 * ({@link FireworkStarterMixin}).
 */
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineMixin {
    @Shadow
    @Final
    private Map<ParticleRenderType, Queue<Particle>> particles;

    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/particle/Particle;render(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/client/Camera;F)V"))
    private void lumora$onlyInView(Particle particle, VertexConsumer buffer, Camera camera, float partialTick) {
        if (PerformanceEngine.particles && ((ParticleView) particle).lumora$outside(partialTick)) {
            return;
        }
        particle.render(buffer, camera, partialTick);
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void lumora$clock(CallbackInfo ci) {
        Particles.clock++;
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void lumora$count(CallbackInfo ci) {
        int total = 0;
        for (Queue<Particle> queue : particles.values()) {
            total += queue.size();
        }
        Particles.ticked(total);
    }

    /** New level or resource reload. */
    @Inject(method = "clearParticles", at = @At("TAIL"))
    private void lumora$cleared(CallbackInfo ci) {
        Particles.ticked(0);
    }

    /** Every new particle. Invisible ones stay: fireworks play their sounds there. */
    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void lumora$limit(Particle particle, CallbackInfo ci) {
        if (!Particles.accept() && particle.getRenderType() != ParticleRenderType.NO_RENDER) {
            ci.cancel();
        }
    }

    @Inject(method = "createParticle", at = @At("HEAD"), cancellable = true)
    private void lumora$hiddenKind(ParticleOptions options, double x, double y, double z, double dx, double dy, double dz,
                                   CallbackInfoReturnable<Particle> cir) {
        if (RenderLimits.hidesAny() && RenderLimits.hides(((ParticleGroupHolder) options.getType()).lumora$kind())) {
            cir.setReturnValue(null);
        }
    }

    /** Breaking ({@code destroy}) and hitting ({@code crack}) a block create their particles directly. */
    @Inject(method = {"destroy", "crack"}, at = @At("HEAD"), cancellable = true)
    private void lumora$hiddenBlock(CallbackInfo ci) {
        if (RenderLimits.hides(ParticleKind.BLOCK)) {
            ci.cancel();
        }
    }
}
