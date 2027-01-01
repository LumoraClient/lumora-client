package dev.lumora.core.cosmetics;

import java.util.Locale;

/**
 * Category of a cosmetic as the menu groups it. It follows from the place on the player ({@link #of(CosmeticSlot)});
 * the finer kind is the definition's {@code type}, what belongs to a time of the year has a {@link Season} besides.
 */
public enum CosmeticCategory {
    /** Everything on the head, on the face and above it. */
    HEADWEAR,
    /** From the neck to the feet, with capes and backpacks. */
    BODYWEAR,
    WINGS,
    /** Around the player, on the ground and trails. */
    AURAS,
    /** Walking, flying and on the shoulder. */
    PETS,
    /** Everything about the name: effects, styles, own symbols and titles. */
    NAMETAGS,
    /** Own cosmetics that fit nowhere else; the menu lists it only if there are some. */
    OTHER;

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The category with this name; own cosmetics may use an older name or none, then the place decides. */
    public static CosmeticCategory of(String name, CosmeticSlot slot) {
        String n = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        for (CosmeticCategory c : values()) {
            if (c.id().equals(n)) {
                return c;
            }
        }
        if (slot != null) {
            return of(slot);
        }
        return switch (n) {
            case "hats" -> HEADWEAR;
            case "capes", "accessories" -> BODYWEAR;
            case "effects" -> AURAS;
            case "companions" -> PETS;
            default -> OTHER;
        };
    }

    public static CosmeticCategory of(CosmeticSlot slot) {
        return switch (slot) {
            case HEAD, FACE, EYES, EARS, FOREHEAD, ABOVE_HEAD, BEHIND_HEAD -> HEADWEAR;
            case NECK, SHOULDERS, CHEST, BACK, CAPE, WAIST, ARMS, HANDS, LEGS, FEET -> BODYWEAR;
            case WINGS -> WINGS;
            case AROUND, GROUND, PARTICLES -> AURAS;
            case PET, SHOULDER_PET, COMPANION -> PETS;
            case NAME_EFFECT, NAME_STYLE -> NAMETAGS;
        };
    }
}
