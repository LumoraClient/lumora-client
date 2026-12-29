package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.anim.Animation;

/** Which part of the player an emote moves; everything else keeps Minecraft's own motion. */
public enum BodyType {
    FULL_BODY,
    /** Head, body and arms: the legs walk as usual, and the player as a whole is not moved or turned. */
    UPPER_BODY;

    /** {@code a} with only the bones this type moves. */
    Animation limit(Animation a) {
        return a == null || this == FULL_BODY ? a : a.only(bone -> {
            AttachPoint p = AttachPoint.byBone(bone);
            return p != AttachPoint.RIGHT_LEG && p != AttachPoint.LEFT_LEG && p != AttachPoint.ROOT;
        });
    }
}
