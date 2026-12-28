package dev.lumora.core.social;

import dev.lumora.api.Registration;
import dev.lumora.api.render.NameTags;
import dev.lumora.core.render.NameTagRegistry;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Rank;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The icon before a player's name, put together from what the modules know: the Lumora star, the symbol of the rank
 * ({@link LumoraBadgeModule}) and the heart of a friend ({@link FriendMarksModule}). Minecraft shows one icon there, so
 * there is one owner. The answers are ready in a map that is built when something changed: drawing a name costs one
 * lookup and creates nothing.
 */
public final class LeadingMarks {
    /** A friend without a color of his own. */
    static final int NO_COLOR = 0;
    private static final char FIRST_HEART = '\uE010';
    private static final Optional<NameTags.Icon> NONE = Optional.empty();

    /** What one module marks and where. */
    private record Part<T>(Map<UUID, T> players, boolean world, boolean tab) {
        static <T> Part<T> none() {
            return new Part<>(Map.of(), false, false);
        }
    }

    /** One look: rank ({@code null}: no star), heart ({@code null}: no friend), with or without the star. */
    private record Look(Rank rank, Integer heart, boolean star) {
    }

    /** The marks in use, for the tab list of addons. */
    private static volatile LeadingMarks active;

    private final Supplier<NameTagRegistry> names;
    private final Map<Look, Optional<NameTags.Icon>> looks = new HashMap<>();
    private Part<Rank> badges = Part.none();
    private Part<Integer> friends = Part.none();
    private volatile Map<UUID, Optional<NameTags.Icon>> world = Map.of();
    private volatile Map<UUID, Optional<NameTags.Icon>> tab = Map.of();
    /** Without the star, which an addon's list has already. */
    private volatile Map<UUID, Optional<NameTags.Icon>> symbols = Map.of();
    private Registration registration;

    public LeadingMarks(Supplier<NameTagRegistry> names) {
        this.names = names;
    }

    /** Client thread: players with the star; a rank other than {@link Rank#USER} adds its symbol. */
    void badges(Map<UUID, Rank> players, boolean inWorld, boolean inTab) {
        Part<Rank> next = new Part<>(players, inWorld, inTab);
        if (!next.equals(badges)) {
            badges = next;
            build();
        }
    }

    /** Client thread: friends with their color ({@link #NO_COLOR}: the usual one). */
    void friends(Map<UUID, Integer> players, boolean inWorld, boolean inTab) {
        Part<Integer> next = new Part<>(players, inWorld, inTab);
        if (!next.equals(friends)) {
            friends = next;
            build();
        }
    }

    private void build() {
        world = map(badges.world, friends.world, true);
        tab = map(badges.tab, friends.tab, true);
        symbols = map(badges.tab, friends.tab, false);
        boolean need = !world.isEmpty() || !tab.isEmpty();
        NameTagRegistry registry = names.get();
        if (need && registration == null && registry != null) {
            registration = registry.registerLeading(this::icon); // no cost for the names while there is nothing to draw
        } else if (!need && registration != null) {
            registration.unregister();
            registration = null;
        }
        active = this;
    }

    private Map<UUID, Optional<NameTags.Icon>> map(boolean withBadges, boolean withFriends, boolean star) {
        Set<UUID> all = new HashSet<>();
        if (withBadges) {
            all.addAll(badges.players.keySet());
        }
        if (withFriends) {
            all.addAll(friends.players.keySet());
        }
        Map<UUID, Optional<NameTags.Icon>> out = new HashMap<>();
        for (UUID id : all) {
            Look look = new Look(withBadges ? badges.players.get(id) : null, withFriends ? friends.players.get(id) : null, star);
            Optional<NameTags.Icon> icon = looks.computeIfAbsent(look, LeadingMarks::icon);
            if (icon.isPresent()) {
                out.put(id, icon);
            }
        }
        return out;
    }

    /** Star, rank, heart in this order; the textures have their colors, so any of them fit together. */
    private static Optional<NameTags.Icon> icon(Look look) {
        NameTags.Icon badge = look.rank == null ? null : look.star ? Ranks.withStar(look.rank) : Ranks.alone(look.rank);
        if (look.heart == null) {
            return Optional.ofNullable(badge);
        }
        NameTags.Icon heart = heart(look.heart);
        return Optional.of(badge == null ? heart
                : new NameTags.Icon(LumoraBadgeModule.FONT, badge.glyph() + heart.glyph(), LumoraBadgeModule.COLOR,
                badge.fallback() + " " + heart.fallback(), ""));
    }

    static NameTags.Icon heart(int color) {
        int i = Rules.COLORS.indexOf(color) + 1; // the first one is for friends without a color
        // the nearest chat color, readable on dark ground
        String code = switch (i) {
            case 1 -> "§3";
            case 2 -> "§9";
            case 3 -> "§5";
            case 5 -> "§c";
            case 6 -> "§6";
            case 7 -> "§a";
            case 8 -> "§b";
            case 9 -> "§7";
            case 10 -> "§f";
            default -> "§d";
        };
        return new NameTags.Icon(LumoraBadgeModule.FONT, String.valueOf((char) (FIRST_HEART + i)), LumoraBadgeModule.COLOR, code + "♥", "");
    }

    /** Render thread. */
    Optional<NameTags.Icon> icon(UUID player, NameTags.Place place) {
        Optional<NameTags.Icon> found = (place == NameTags.Place.WORLD ? world : tab).get(player);
        return found == null ? NONE : found;
    }

    /** Rank and heart of {@code player}, for the tab list an addon draws: it has the star already. */
    public static Optional<NameTags.Icon> tabListSymbols(UUID player) {
        LeadingMarks m = active;
        Optional<NameTags.Icon> found = m == null || player == null ? null : m.symbols.get(player);
        return found == null ? NONE : found;
    }
}
