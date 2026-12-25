package dev.lumora.core.perf;

/** Number and clock of the particles, shared by the particle hooks of all versions. Client thread only. */
public final class Particles {
    /** Grows by one before every particle tick: what is remembered per particle is valid while it stays the same. */
    public static int clock = 1;
    private static int live;

    private Particles() {
    }

    /**
     * A new particle is about to be added: false if the limit is reached and it must be dropped. Counts it otherwise;
     * {@link #ticked} corrects the number once per tick.
     */
    public static boolean accept() {
        int limit = RenderLimits.particleLimit;
        if (limit > 0 && live >= limit) {
            return false;
        }
        live++;
        return true;
    }

    /** After a particle tick (or when all were removed): how many there really are. */
    public static void ticked(int total) {
        live = total;
    }

    /** Particles in the world, at most one tick old. */
    public static int live() {
        return live;
    }
}
