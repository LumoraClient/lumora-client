package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.anim.Animation;
import dev.lumora.core.cosmetics.model.GeoModel;

import java.util.Map;

/**
 * One cosmetic: id, texts (language keys for built-in ones, plain text for own ones), category and finer type,
 * the slot it occupies (equipping another one of the same slot takes this one off), rarity, the GeckoLib model and
 * texture, its animations by player state ({@code idle}, {@code walk}, {@code run}, {@code sneak}, {@code air},
 * {@code jump}, {@code fall}, {@code fly}, {@code swim}, {@code emote}) plus an optional overlay animation that
 * always runs on top, and how the preview shows it.
 *
 * @param texture   texture id {@code namespace:path} for built-in ones; for own ones {@code null} until uploaded
 * @param pixels    own texture as ARGB pixels ({@code null} for built-in ones)
 * @param previewYaw angle (degrees) the preview turns the player to, e.g. 180 to show wings from behind
 * @param variants   colours or styles to choose from (empty: only the texture); the first is the default
 * @param nameStyle  symbol, title or animation of the player's name; such a cosmetic has no {@code model} ({@code null} otherwise)
 * @param follow     how it follows the player on its own, {@code null} if it hangs on the player
 * @param options    what the player can set for it, besides the variant
 * @param skin       drawn with the skin of the player who has it on; {@code texture} is for players whose skin is not known.
 *                   Bones of the model that end in {@code _wide} or {@code _slim} are only drawn for skins with such arms
 * @param parts      texture of what a cosmetic with a {@code skin} wears itself (wings, a crown): the bones that end in
 *                   {@link #PART}. Its variants change this texture. {@code null} if it wears nothing
 * @param sparks     the fireworks it is made of or has besides its {@code model} (which is empty then or not), {@code null} for none
 * @param swims      a pet that stays with the player under water
 * @param season     the time of the year it belongs to, {@code null} for none
 */
public record CosmeticDefinition(String id, String name, String description, boolean translated, CosmeticCategory category,
                                 String type, String slot, Rarity rarity, boolean unlocked, GeoModel model,
                                 String texture, int[] pixels, int pixelWidth, int pixelHeight,
                                 Map<String, Animation> animations, Animation overlay, RenderMode render,
                                 float previewYaw, boolean custom, java.util.List<Variant> variants,
                                 NameStyle nameStyle, Follower.Mode follow, java.util.List<CosmeticOption.Spec> options,
                                 boolean skin, String parts, Fireworks.Kind sparks, boolean swims, Season season) {
    /** End of the names of bones that keep their own texture on a cosmetic with a skin. */
    static final String PART = "_part";

    /** A colour or style of a cosmetic: id ({@code [a-z0-9_-]}), language key (built-in) or name, its texture ({@code null} for a colour of a name style). */
    public record Variant(String id, String name, String texture) {
    }

    /** Whether there is anything to choose for it. */
    public boolean customizable() {
        return !options.isEmpty() || variants.size() > 1;
    }

    /** The variant with this id, else the first one; {@code null} if the cosmetic has none. */
    public Variant variant(String id) {
        if (variants.isEmpty()) {
            return null;
        }
        for (Variant v : variants) {
            if (v.id().equals(id)) {
                return v;
            }
        }
        return variants.get(0);
    }

    /** {@code true} if it has any animation. */
    public boolean animated() {
        return overlay != null || !animations.isEmpty() || sparks != null;
    }

    /** {@code true} if it consists of nothing but sparks. */
    public boolean onlySparks() {
        return sparks != null && model.boneCount() == 0;
    }
}
