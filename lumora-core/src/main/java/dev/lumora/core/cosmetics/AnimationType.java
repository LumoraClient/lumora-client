package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.anim.Animation;

/** How long an emote lasts, whatever its animation file says. */
public enum AnimationType {
    /** "Infinity": starts again until it is stopped. */
    LOOPED(Animation.Loop.LOOP),
    /** Plays exactly once. */
    ONE_TAKE(Animation.Loop.PLAY_ONCE),
    /** Plays once and stays in its last pose until it is stopped (sitting, lying). */
    HOLD(Animation.Loop.HOLD_ON_LAST_FRAME);

    final Animation.Loop loop;

    AnimationType(Animation.Loop loop) {
        this.loop = loop;
    }

    static AnimationType of(Animation.Loop loop) {
        for (AnimationType t : values()) {
            if (t.loop == loop) {
                return t;
            }
        }
        return ONE_TAKE;
    }

    /** {@code true} if it only ends when it is stopped. */
    public boolean endless() {
        return this != ONE_TAKE;
    }
}
