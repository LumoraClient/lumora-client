package dev.lumora.api.tablist;

/**
 * A piece of Minecraft text as the server or the game made it: its colours, styles and fonts stay with it. Draw it with
 * {@link TabList#drawText}. It is immutable and can be kept, but not beyond the server it came from.
 *
 * @since 1.14.0
 */
public interface StyledText {
    /** Width in GUI pixels, unscaled. */
    int width();

    /** The characters without any formatting, e.g. for sorting and searching. */
    String plain();
}
