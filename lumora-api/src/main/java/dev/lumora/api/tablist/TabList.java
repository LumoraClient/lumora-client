package dev.lumora.api.tablist;

import dev.lumora.api.Registration;
import dev.lumora.api.render.HudGraphics;

import java.util.List;
import java.util.UUID;

/**
 * Minecraft's tab list for addons that draw their own (permission {@code tablist}): what the server put into it, and a
 * renderer in place of Minecraft's. Everything here belongs on the client/render thread; outside a world the lists are
 * empty.
 *
 * @since 1.14.0
 */
public interface TabList {
    /** Draws the tab list with {@code renderer} instead of Minecraft's until it is unregistered; the newest one wins. */
    Registration replace(TabListRenderer renderer);

    /**
     * All entries in Minecraft's order, the own player included and without Minecraft's limit of 80. Cheap: the list is
     * built only a few times per second, and a new list object means
     * it was built again (so a layout made from it can be kept as long as the object is the same).
     */
    List<TabPlayer> players();

    /** The server's text above the list, wrapped at {@code maxWidth} GUI pixels; empty if it sent none. */
    List<StyledText> header(int maxWidth);

    /** The server's text below the list, wrapped at {@code maxWidth} GUI pixels; empty if it sent none. */
    List<StyledText> footer(int maxWidth);

    /**
     * Draws {@code text} with its own colours.
     *
     * @param color ARGB; its colour counts where the text has none, its alpha for the whole text
     */
    void drawText(HudGraphics graphics, StyledText text, int x, int y, int color, boolean shadow);

    /**
     * Draws the head (with its second layer) of a player of the list; the default skin while it is loading.
     *
     * @param size  edge length in GUI pixels, 8 is one pixel per skin pixel
     * @param alpha 0 (invisible) to 255
     */
    void drawHead(HudGraphics graphics, UUID player, int x, int y, int size, int alpha);

    /** The star of the Lumora Badge, for players with {@link TabPlayer#lumora()}. */
    StyledText lumoraBadge();
}
