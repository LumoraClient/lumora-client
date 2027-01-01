package dev.lumora.core.browser;

import java.util.OptionalLong;

/**
 * What the player chose in Lumora's "create world" menu. The version adapter turns it into the settings of its
 * Minecraft version.
 *
 * @param seed seed as typed, empty for a random one
 */
public record WorldPlan(String name, Mode mode, Difficulty difficulty, boolean cheats, String seed, Type type,
                        boolean structures, boolean bonusChest) {
    public enum Mode { SURVIVAL, CREATIVE, HARDCORE }

    /** In Minecraft's order, so {@code ordinal()} is Minecraft's difficulty id. */
    public enum Difficulty { PEACEFUL, EASY, NORMAL, HARD }

    /** World types every supported Minecraft version has; {@link #id()} is the id of Minecraft's world preset. */
    public enum Type {
        NORMAL("normal"), FLAT("flat"), LARGE_BIOMES("large_biomes"), AMPLIFIED("amplified");

        private final String id;

        Type(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }
    }

    /** Applies Minecraft's rules: hardcore is always hard, without cheats and without a bonus chest. */
    public WorldPlan {
        name = name == null ? "" : name.strip();
        seed = seed == null ? "" : seed.strip();
        if (mode == Mode.HARDCORE) {
            difficulty = Difficulty.HARD;
            cheats = false;
            bonusChest = false;
        }
    }

    public boolean hardcore() {
        return mode == Mode.HARDCORE;
    }

    public boolean creative() {
        return mode == Mode.CREATIVE;
    }

    /** The seed as Minecraft reads it: a number as is, other text by its hash code; empty for a random seed. */
    public OptionalLong seedValue() {
        if (seed.isEmpty()) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Long.parseLong(seed));
        } catch (NumberFormatException e) {
            return OptionalLong.of(seed.hashCode());
        }
    }
}
