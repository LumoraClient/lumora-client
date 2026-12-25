package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.ParticleGroupHolder;
import dev.lumora.core.perf.ParticleKind;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Remembers the group of a particle type (module "Performance", hidden particles): looked up once per type. Client thread only. */
@Mixin(ParticleType.class)
public abstract class ParticleTypeMixin implements ParticleGroupHolder {
    @Unique
    private ParticleKind lumora$kind;
    @Unique
    private boolean lumora$kindKnown;

    @Override
    public ParticleKind lumora$kind() {
        if (!lumora$kindKnown) {
            ResourceLocation id = BuiltInRegistries.PARTICLE_TYPE.getKey((ParticleType<?>) (Object) this);
            lumora$kind = id == null ? null : ParticleKind.of(id.getPath());
            lumora$kindKnown = true;
        }
        return lumora$kind;
    }
}
