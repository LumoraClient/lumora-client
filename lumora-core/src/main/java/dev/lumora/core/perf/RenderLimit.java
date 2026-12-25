package dev.lumora.core.perf;

/** Limits of the module "Performance" that change what is seen (off by default). A version adapter declares which it implements. */
public enum RenderLimit {
    /** At most this many particles ({@link Particles#accept}). */
    PARTICLE_LIMIT,
    /** Hidden groups of particles ({@link RenderLimits#hides}). */
    PARTICLE_KINDS,
    /** Smaller radius for rain and snow ({@link RenderLimits#weatherRadius}). */
    WEATHER_RADIUS,
    /** Shorter view distance for signs, heads, banners and chests ({@link RenderLimits#tooFar}). */
    BLOCK_ENTITY_DISTANCE,
    /** Entity shadows only near the camera ({@link RenderLimits#shadowDistanceSq}). */
    SHADOW_DISTANCE
}
