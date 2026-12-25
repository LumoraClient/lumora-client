package dev.lumora.client.perf;

import dev.lumora.core.perf.ParticleKind;
import dev.lumora.core.perf.RenderLimits;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;

import java.util.IdentityHashMap;
import java.util.Map;

/** Which particle types the module "Performance" hides; the group of a type is looked up once (client thread). */
public final class ParticleKinds {
    /** Group per type, null value: belongs to none. */
    private static final Map<ParticleType<?>, ParticleKind> KINDS = new IdentityHashMap<>();

    private ParticleKinds() {
    }

    /** Whether no particle of this type may be created; ask only while {@link RenderLimits#hidesAny()}. */
    public static boolean hidden(ParticleType<?> type) {
        ParticleKind kind = KINDS.get(type);
        if (kind == null && !KINDS.containsKey(type)) {
            Identifier id = BuiltInRegistries.PARTICLE_TYPE.getKey(type);
            kind = id == null ? null : ParticleKind.of(id.getPath());
            KINDS.put(type, kind);
        }
        return RenderLimits.hides(kind);
    }
}
