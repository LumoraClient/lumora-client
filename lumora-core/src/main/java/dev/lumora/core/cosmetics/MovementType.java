package dev.lumora.core.cosmetics;

/** Whether the player can walk during an emote. */
public enum MovementType {
    /** The player stands still: walking or jumping ends the emote. */
    STATIONARY,
    /** The emote goes on while the player walks, runs and jumps. */
    TRAVERSAL
}
