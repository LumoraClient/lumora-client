package dev.lumora.client.perf;

/** On player render states: the player is completely hidden behind opaque blocks, only the name tag is drawn. */
public interface NameOnly {
    boolean lumora$nameOnly();

    void lumora$nameOnly(boolean nameOnly);
}
