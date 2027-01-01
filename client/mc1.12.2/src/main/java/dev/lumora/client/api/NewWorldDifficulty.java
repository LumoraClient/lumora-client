package dev.lumora.client.api;

import net.minecraft.world.Difficulty;

/**
 * Minecraft 1.12.2 has no difficulty in its create world screen: the one chosen in Lumora's menu is handed from that
 * screen to the integrated server, which sets it before anyone joins.
 */
public final class NewWorldDifficulty {
    /** Implemented by Minecraft's create world screen (mixin). */
    public interface Holder {
        void lumora$difficulty(Difficulty difficulty);
    }

    private static volatile Difficulty next;

    private NewWorldDifficulty() {
    }

    /** The world being created now gets this difficulty; null for Minecraft's default. */
    public static void set(Difficulty difficulty) {
        next = difficulty;
    }

    public static Difficulty take() {
        Difficulty d = next;
        next = null;
        return d;
    }
}
