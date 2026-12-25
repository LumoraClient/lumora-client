package dev.lumora.client.perf;

import dev.lumora.core.perf.ParticleKind;
import dev.lumora.core.perf.RenderLimits;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;

import java.util.IdentityHashMap;
import java.util.Map;

/** Group of each particle type for the hidden particles of the module "Performance", looked up once per type. */
public final class ParticleKinds {
    /** Stands for "belongs to no group". */
    private static final Object NONE = new Object();
    private static final Map<ParticleType<?>, Object> KINDS = new IdentityHashMap<>();

    private ParticleKinds() {
    }

    /** Whether particles of this type are hidden (client thread). */
    public static boolean hidden(ParticleType<?> type) {
        Object kind = KINDS.get(type);
        if (kind == null) {
            ResourceLocation id = BuiltInRegistries.PARTICLE_TYPE.getKey(type);
            // only Minecraft's own particles: a mod may use the same name for something else
            ParticleKind found = id == null || !"minecraft".equals(id.getNamespace()) ? null : ParticleKind.of(id.getPath());
            kind = found == null ? NONE : found;
            KINDS.put(type, kind);
        }
        return kind != NONE && RenderLimits.hides((ParticleKind) kind);
    }
}
