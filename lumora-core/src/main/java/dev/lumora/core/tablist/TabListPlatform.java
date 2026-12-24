package dev.lumora.core.tablist;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.render.NameTags;
import dev.lumora.api.tablist.StyledText;
import dev.lumora.api.tablist.TabPlayer;

import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/** Minecraft's tab list, implemented once per supported version. Render thread only. */
public interface TabListPlatform {
    /**
     * All entries in Minecraft's order, without a limit. {@link TabPlayer#displayName()} without icons (the adapter's
     * name mixin asks {@link TabListService#plainNames()}).
     *
     * @param lumora answers {@link TabPlayer#lumora()}
     */
    List<TabPlayer> players(Predicate<UUID> lumora);

    List<StyledText> header(int maxWidth);

    List<StyledText> footer(int maxWidth);

    /** The glyph of an icon as text, its fallback on versions without custom fonts. */
    StyledText icon(NameTags.Icon icon);

    void drawText(HudGraphics graphics, StyledText text, int x, int y, int color, boolean shadow);

    void drawHead(HudGraphics graphics, UUID player, int x, int y, int size, int alpha);

    /** For adapters without a tab list and for tests: empty. */
    TabListPlatform NONE = new TabListPlatform() {
        @Override public List<TabPlayer> players(Predicate<UUID> lumora) { return List.of(); }
        @Override public List<StyledText> header(int maxWidth) { return List.of(); }
        @Override public List<StyledText> footer(int maxWidth) { return List.of(); }
        @Override public StyledText icon(NameTags.Icon icon) { return EMPTY; }
        @Override public void drawText(HudGraphics g, StyledText t, int x, int y, int color, boolean shadow) { }
        @Override public void drawHead(HudGraphics g, UUID player, int x, int y, int size, int alpha) { }
    };

    StyledText EMPTY = new StyledText() {
        @Override public int width() { return 0; }
        @Override public String plain() { return ""; }
    };
}
