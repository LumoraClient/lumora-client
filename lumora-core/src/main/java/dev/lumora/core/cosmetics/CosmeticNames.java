package dev.lumora.core.cosmetics;

import dev.lumora.api.render.NameTags;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Draws own cosmetics with a symbol or a title: the symbol behind the name, the title above it in the world, and both
 * behind the name in the tab list. Goes through the name tags of the core, so no version needs code of its own.
 */
public final class CosmeticNames implements NameTags.Decorator {
    /** Minecraft's own font has the symbols; 1.8.9 and 1.12.2 draw the same text as the fallback. */
    private static final String FONT = "minecraft:default";

    /** Symbol and title of one player, each {@code null} if there is none. */
    public record Look(String symbol, NameStyle.Color symbolColor, String title, NameStyle.Color titleColor) {
    }

    private final Cosmetics cosmetics;
    private final Function<String, String> translate;

    public CosmeticNames(Cosmetics cosmetics, Function<String, String> translate) {
        this.cosmetics = cosmetics;
        this.translate = translate;
    }

    @Override
    public Optional<NameTags.Icon> icon(UUID player, NameTags.Place place) {
        Look l = look(cosmetics.names(player));
        if (l == null) {
            return Optional.empty();
        }
        boolean tab = place == NameTags.Place.TAB_LIST;
        String text = l.symbol;
        if (tab && l.title != null) {
            text = text == null ? l.title : text + " " + l.title;
        }
        if (text == null) {
            return Optional.empty();
        }
        // one icon has one colour: with a title in the tab list, the title's
        NameStyle.Color color = tab && l.title != null ? l.titleColor : l.symbolColor;
        return Optional.of(new NameTags.Icon(FONT, text, color.rgb, text, ""));
    }

    @Override
    public Optional<NameTags.Lines> lines(UUID player) {
        Look l = look(cosmetics.names(player));
        return l == null || l.title == null ? Optional.empty()
                : Optional.of(new NameTags.Lines("\u00a7" + l.titleColor.code + l.title, ""));
    }

    /** What these cosmetics make of a name, {@code null} if nothing. */
    public Look look(Iterable<Cosmetics.WornDefinition> worn) {
        String symbol = null;
        String title = null;
        NameStyle.Color symbolColor = NameStyle.Color.WHITE;
        NameStyle.Color titleColor = NameStyle.Color.WHITE;
        for (Cosmetics.WornDefinition w : worn) {
            NameStyle s = w.definition().nameStyle();
            if (s == null) {
                continue;
            }
            CosmeticDefinition.Variant v = w.definition().variant(w.options().variant());
            NameStyle.Color color = v == null ? s.color() : NameStyle.Color.of(v.id(), s.color());
            if (s.symbol() != null && symbol == null) {
                symbol = s.symbol();
                symbolColor = color;
            }
            if (s.title() && title == null) {
                CosmeticDefinition d = w.definition();
                title = s.text() != null ? s.text() : d.translated() ? translate.apply(d.name()) : d.name();
                titleColor = color;
            }
        }
        return symbol == null && title == null ? null : new Look(symbol, symbolColor, title, titleColor);
    }
}
