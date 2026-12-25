package dev.lumora.core.perf;

/**
 * Current values of the {@link RenderLimit}s, read by the render hooks (one field read). The initial values are
 * Minecraft's own: with them, or with the module switched off, nothing looks different.
 */
public final class RenderLimits {
    /** Minecraft's largest weather radius (blocks). */
    public static final int WEATHER_MAX = 10;
    /** Minecraft's view distance of block entities (blocks). */
    public static final int BLOCK_ENTITY_MAX = 64;
    /** Minecraft's view distance of entity shadows (blocks). */
    public static final int SHADOW_MAX = 16;

    /** Largest number of particles, 0 = Minecraft's own limits. */
    public static volatile int particleLimit;
    /** Radius of rain and snow is the smaller one of this and Minecraft's. */
    public static volatile int weatherRadius = WEATHER_MAX;
    /** Entity shadows farther from the camera than this (squared) are not drawn. */
    public static volatile double shadowDistanceSq = SHADOW_MAX * SHADOW_MAX;
    /** Bit per {@link ParticleKind#ordinal()} that is hidden. */
    private static volatile int hidden;
    /** Whether any distance below is shorter than Minecraft's (skips finding out the kind otherwise). */
    public static volatile boolean blockEntityDistances;
    private static final double[] DISTANCE_SQ = new double[BlockEntityKind.values().length];

    static {
        reset();
    }

    private RenderLimits() {
    }

    /** Everything as in Minecraft. */
    public static void reset() {
        particleLimit = 0;
        weatherRadius = WEATHER_MAX;
        shadowDistanceSq = SHADOW_MAX * SHADOW_MAX;
        hidden = 0;
        java.util.Arrays.fill(DISTANCE_SQ, Double.MAX_VALUE);
        blockEntityDistances = false;
    }

    /** Whether particles of this group are hidden ({@code null}: never). */
    public static boolean hides(ParticleKind kind) {
        return kind != null && (hidden & 1 << kind.ordinal()) != 0;
    }

    /** Whether any group is hidden (skips finding out the group otherwise). */
    public static boolean hidesAny() {
        return hidden != 0;
    }

    static void hide(ParticleKind kind, boolean hide) {
        hidden = hide ? hidden | 1 << kind.ordinal() : hidden & ~(1 << kind.ordinal());
    }

    /** Whether a block entity of this kind is too far away to be drawn; ask only while {@link #blockEntityDistances}. */
    public static boolean tooFar(BlockEntityKind kind, double distanceSq) {
        return kind != null && distanceSq > DISTANCE_SQ[kind.ordinal()];
    }

    static void distance(BlockEntityKind kind, int blocks) {
        DISTANCE_SQ[kind.ordinal()] = blocks >= BLOCK_ENTITY_MAX ? Double.MAX_VALUE : (double) blocks * blocks;
        boolean any = false;
        for (double d : DISTANCE_SQ) {
            any |= d != Double.MAX_VALUE;
        }
        blockEntityDistances = any;
    }
}
