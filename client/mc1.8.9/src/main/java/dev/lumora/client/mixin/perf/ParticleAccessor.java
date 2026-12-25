package dev.lumora.client.mixin.perf;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Size of a particle for the visibility check. */
@Mixin(Particle.class)
public interface ParticleAccessor {
    @Accessor("scale")
    float lumora$scale();
}
