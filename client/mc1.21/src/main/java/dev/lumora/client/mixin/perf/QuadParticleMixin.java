package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.ParticleView;
import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.FireworkParticles;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SingleQuadParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Whether a particle that is drawn as a square is outside the view. The corners are at most {@code size * sqrt(2)} away
 * from the position the particle is drawn at (the one between the last two ticks), however it is turned; the size comes
 * from Minecraft itself, so explosions, sweeps and shrieks are covered as well. Particles with their own drawing and
 * firework flashes always count as visible.
 */
@Mixin(SingleQuadParticle.class)
public abstract class QuadParticleMixin extends Particle implements ParticleView {
    protected QuadParticleMixin(ClientLevel level, double x, double y, double z) {
        super(level, x, y, z);
    }

    @Shadow
    public abstract float getQuadSize(float partialTick);

    @Override
    public boolean lumora$outside(float partialTick) {
        double px = this.xo + (this.x - this.xo) * partialTick;
        double py = this.yo + (this.y - this.yo) * partialTick;
        double pz = this.zo + (this.z - this.zo) * partialTick;
        return !ViewFrustum.sphere(px, py, pz, Math.abs(getQuadSize(partialTick)) * 1.5 + 0.1)
                && getRenderType() != ParticleRenderType.CUSTOM && !((Object) this instanceof FireworkParticles.OverlayParticle);
    }
}
