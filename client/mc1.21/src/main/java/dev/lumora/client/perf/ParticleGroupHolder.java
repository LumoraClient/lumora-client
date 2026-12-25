package dev.lumora.client.perf;

import dev.lumora.core.perf.ParticleKind;

/** Added to Minecraft's particle types: the group of the module "Performance" they belong to. */
public interface ParticleGroupHolder {
    /** The group, or null if the type belongs to none. */
    ParticleKind lumora$kind();
}
