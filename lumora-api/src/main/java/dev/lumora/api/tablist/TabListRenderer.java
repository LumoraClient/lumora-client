package dev.lumora.api.tablist;

import dev.lumora.api.render.HudGraphics;

/**
 * Draws the tab list in place of Minecraft's.
 *
 * @since 1.14.0
 */
@FunctionalInterface
public interface TabListRenderer {
    /**
     * Called every frame while Minecraft would draw its tab list (normally while the key is held), on the render thread.
     * The origin is the top left corner of the screen.
     *
     * @param width  screen width in GUI pixels
     * @param height screen height in GUI pixels
     * @return {@code true} if the list was drawn; {@code false} lets Minecraft draw its own (then nothing must have been
     *         drawn)
     */
    boolean render(HudGraphics graphics, int width, int height);
}
