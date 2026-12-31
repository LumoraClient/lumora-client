package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.anim.Animation;

import java.util.Locale;

/** How long an emote lasts, whatever its animation file says. */
public enum EmoteDuration {
    /** Starts again, or stays in its last pose, until it is stopped. */
    INFINITY,
    /** Plays exactly once. */
    ONE_TAKE;

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    static EmoteDuration of(Animation a) {
        return a.loop() == Animation.Loop.PLAY_ONCE ? ONE_TAKE : INFINITY;
    }

    /** {@code a} lasting that long: what stays in its last pose goes on doing so. */
    Animation apply(Animation a) {
        return this == ONE_TAKE ? a.with(Animation.Loop.PLAY_ONCE) : a.loop() == Animation.Loop.PLAY_ONCE ? a.with(Animation.Loop.LOOP) : a;
    }
}
