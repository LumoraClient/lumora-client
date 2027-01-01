package dev.lumora.core.cosmetics;

import java.util.Locale;

/**
 * The places on (and around) the player that can hold one cosmetic each. A cosmetic names its place with
 * {@code "slot"}; own cosmetics may also use any other word, which then is a place of its own. The
 * menu sorts by {@link CosmeticCategory} and does not show the places. {@link #attach} is where the model hangs if the cosmetic does not say so.
 */
public enum CosmeticSlot {
    HEAD(AttachPoint.HEAD, "head_top"),
    FACE(AttachPoint.HEAD),
    EYES(AttachPoint.HEAD),
    EARS(AttachPoint.HEAD),
    FOREHEAD(AttachPoint.HEAD),
    ABOVE_HEAD(AttachPoint.HEAD),
    BEHIND_HEAD(AttachPoint.HEAD),
    NECK(AttachPoint.BODY),
    SHOULDERS(AttachPoint.BODY),
    CHEST(AttachPoint.BODY),
    BACK(AttachPoint.BODY),
    WINGS(AttachPoint.BODY),
    CAPE(AttachPoint.BODY),
    WAIST(AttachPoint.BODY, "hip"),
    ARMS(AttachPoint.ROOT),
    HANDS(AttachPoint.ROOT),
    LEGS(AttachPoint.ROOT),
    FEET(AttachPoint.ROOT, "shoes"),
    AROUND(AttachPoint.ROOT, "aura"),
    GROUND(AttachPoint.ROOT, "underglow"),
    PARTICLES(AttachPoint.ROOT, "trail"),
    /** Walks after the player. */
    PET(AttachPoint.ROOT),
    SHOULDER_PET(AttachPoint.BODY, "shoulder"),
    /** Flies after the player. */
    COMPANION(AttachPoint.ROOT),
    /** Colours and light of the player's name ({@link NameFx.Effect#colorsOnly}). */
    NAME_EFFECT(AttachPoint.ROOT),
    /** How the player's name moves and what flies around it. */
    NAME_STYLE(AttachPoint.ROOT);

    /** Where a model of this place hangs by default. */
    public final AttachPoint attach;
    private final String[] aliases;

    CosmeticSlot(AttachPoint attach, String... aliases) {
        this.attach = attach;
        this.aliases = aliases;
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The place with this id or older name ({@code head_top}, {@code shoulder}, {@code shoes}), or {@code null}. */
    public static CosmeticSlot of(String name) {
        String n = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        for (CosmeticSlot s : values()) {
            if (s.id().equals(n)) {
                return s;
            }
            for (String a : s.aliases) {
                if (a.equals(n)) {
                    return s;
                }
            }
        }
        return null;
    }

    /** The id a definition stores: that of the place, or {@code name} itself if it is a place of its own. */
    public static String normalize(String name) {
        CosmeticSlot s = of(name);
        return s == null ? name : s.id();
    }
}
