package dev.lumora.client.perf;

import dev.lumora.core.perf.ParticleKind;
import dev.lumora.core.perf.RenderLimits;
import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.client.particle.BlockDustParticle;
import net.minecraft.client.particle.FireworksSparkParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleType;

import java.util.List;

/** Particle rules of the module "Performance" for this Minecraft version: groups, visibility, removing dead ones. */
public final class ParticleRules {
    /** Group per {@link ParticleType} id. */
    private static final ParticleKind[] KINDS = kinds();
    /**
     * Smallest radius of the visibility check: covers every quad up to scale 7 (explosion smoke, the largest), whatever
     * part of its growing animation the particle is in, and the barrier (one block wide).
     */
    private static final double MIN_RADIUS = 1.0;

    private ParticleRules() {
    }

    private static ParticleKind[] kinds() {
        int max = 0;
        for (ParticleType type : ParticleType.values()) {
            max = Math.max(max, type.getId());
        }
        ParticleKind[] kinds = new ParticleKind[max + 1];
        for (ParticleType type : ParticleType.values()) {
            kinds[type.getId()] = ParticleKind.of(type.getName());
        }
        return kinds;
    }

    /** Whether particles of this type are hidden; ask only while {@link RenderLimits#hidesAny()}. */
    public static boolean hides(int typeId) {
        return typeId >= 0 && typeId < KINDS.length && RenderLimits.hides(KINDS[typeId]);
    }

    /** The same for a particle Minecraft created itself, without its type: broken blocks and firework sparks. */
    public static boolean hides(Particle particle) {
        if (particle instanceof BlockDustParticle) {
            return RenderLimits.hides(ParticleKind.BLOCK);
        }
        return particle instanceof FireworksSparkParticle.Explosion && RenderLimits.hides(ParticleKind.FIREWORK);
    }

    /**
     * Whether a part of the particle can be on the screen. Its quad reaches {@code 0.1 * scale * sqrt(2)} from the
     * position; only the flash of a firework is larger and always counts as visible.
     */
    public static boolean visible(Particle p, float scale, float tickDelta) {
        double x = p.prevX + (p.x - p.prevX) * tickDelta;
        double y = p.prevY + (p.y - p.prevY) * tickDelta;
        double z = p.prevZ + (p.z - p.prevZ) * tickDelta;
        return ViewFrustum.sphere(x, y, z, Math.max(MIN_RADIUS, scale * 0.15)) || p instanceof FireworksSparkParticle.Flash;
    }

    /** Removes all dead particles in one pass, the others keep their order. */
    public static void removeDead(List<Particle> particles) {
        int size = particles.size();
        int kept = 0;
        for (int i = 0; i < size; i++) {
            Particle p = particles.get(i);
            if (!p.removed) {
                if (kept != i) {
                    particles.set(kept, p);
                }
                kept++;
            }
        }
        for (int i = size - 1; i >= kept; i--) {
            particles.remove(i);
        }
    }
}
