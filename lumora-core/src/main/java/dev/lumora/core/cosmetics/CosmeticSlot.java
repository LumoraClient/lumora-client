package dev.lumora.core.cosmetics;

import java.util.Locale;

/**
 * The places on (and around) the player that can hold one cosmetic each. A cosmetic names its place with
 * {@code "slot"}; own cosmetics may also use any other word, which then is a place of its own that the menu does not
 * list. {@link #attach} is where the model hangs if the cosmetic does not say so.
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
    WAIST(AttachPoint.BODY),
    HIP(AttachPoint.BODY),
    ARMS(AttachPoint.ROOT),
    HANDS(AttachPoint.ROOT),
    LEGS(AttachPoint.ROOT),
    FEET(AttachPoint.ROOT),
    SHOES(AttachPoint.ROOT),
    AROUND(AttachPoint.ROOT),
    GROUND(AttachPoint.ROOT, "underglow"),
    AURA(AttachPoint.ROOT),
    PARTICLES(AttachPoint.ROOT, "trail"),
    PET(AttachPoint.ROOT),
    SHOULDER_PET(AttachPoint.BODY, "shoulder"),
    COMPANION(AttachPoint.ROOT),
    /** How the player's name moves and which colours it has. */
    NAME_STYLE(AttachPoint.ROOT, "name_effect"),
    /** A symbol behind the player's name. */
    NAME_TAG(AttachPoint.ROOT),
    /** A title above the name and in the tab list. */
    TITLE(AttachPoint.ROOT);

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

    /** The place with this id or older name ({@code head_top}, {@code shoulder}, {@code trail}), or {@code null}. */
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
