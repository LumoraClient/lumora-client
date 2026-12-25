package dev.lumora.core.social;

import dev.lumora.api.i18n.Translations;
import dev.lumora.api.render.NameTags;
import dev.lumora.social.model.Rank;

import java.util.EnumMap;
import java.util.Map;

/**
 * How the game shows a Lumora {@link Rank}: a symbol of its own behind the Lumora star, which stays the same for
 * everybody. The symbols are glyphs of the badge font ({@code assets/lumora/textures/font/ranks.png}, made by
 * {@code packaging/RankArt.java}); versions without custom fonts and Lumora's own screens use a plain character.
 */
public final class Ranks {
    private static final Map<Rank, NameTags.Icon> ALONE = new EnumMap<>(Rank.class);
    private static final Map<Rank, NameTags.Icon> WITH_STAR = new EnumMap<>(Rank.class);

    static {
        for (Rank r : Rank.values()) {
            if (!r.shown()) {
                WITH_STAR.put(r, LumoraBadgeModule.BADGE);
                continue;
            }
            String glyph = switch (r) {
                case LAC_PLUS -> "\uE001";
                case GREMIUM -> "\uE002";
                case TEAM -> "\uE003";
                default -> "\uE004";
            };
            // the nearest chat color, readable on dark ground
            String code = switch (r) {
                case LAC_PLUS -> "§a";
                case GREMIUM -> "§d";
                case TEAM -> "§c";
                default -> "§6";
            };
            String fallback = code + symbol(r);
            ALONE.put(r, new NameTags.Icon(LumoraBadgeModule.FONT, glyph, LumoraBadgeModule.COLOR, fallback, ""));
            WITH_STAR.put(r, new NameTags.Icon(LumoraBadgeModule.FONT, LumoraBadgeModule.GLYPH + glyph, LumoraBadgeModule.COLOR,
                    LumoraBadgeModule.FALLBACK + " " + fallback, ""));
        }
    }

    private Ranks() {
    }

    /** The star, followed by the symbol of the rank if there is one. */
    public static NameTags.Icon withStar(Rank rank) {
        return WITH_STAR.get(rank);
    }

    /** Only the symbol of the rank; null for a normal user. */
    static NameTags.Icon alone(Rank rank) {
        return ALONE.get(rank);
    }

    /** The symbol as a character every Minecraft font has. */
    static String symbol(Rank rank) {
        return SocialView.glyph(rank.icon);
    }

    /** The name of the rank in the player's language. */
    public static String name(Translations translations, Rank rank) {
        return translations.translate("lumora.rank." + rank.id);
    }
}
