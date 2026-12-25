package dev.lumora.client.perf;

/** Added to EntityRenderState by a mixin: a player hidden behind blocks, of whom only the name tag is drawn. */
public interface NameOnly {
    boolean lumora$nameOnly();

    void lumora$nameOnly(boolean nameOnly);
}
