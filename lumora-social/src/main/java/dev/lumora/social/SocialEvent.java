package dev.lumora.social;

import dev.lumora.social.model.ChatMessage;

/**
 * A change of the client state, delivered on the client's worker thread (UIs hand it to their own thread).
 * {@link Kind#MESSAGE} is a new message from someone else (for notifications); {@code conv} is set for
 * CONVERSATION/MESSAGE/HISTORY, {@code info} for NOTICE/ERROR. {@link Kind#META} is how the player sorted his friends,
 * {@link Kind#KEYS} the keys of this device or what is known about the identity of a friend.
 */
public final class SocialEvent {
    public enum Kind {
        STATUS, FRIENDS, REQUESTS, GROUPS, PARTY, CONVERSATION, MESSAGE, HISTORY, NOTICE, ERROR, SETTINGS, PRIVACY, META, KEYS,
        /** The own profile. */
        PROFILE,
        /** The history of what happened. */
        NOTICES,
        /** What the player shares, and who follows whom. */
        DISCOVER,
        /** The worlds of friends, or the own one. */
        WORLDS
    }

    public final Kind kind;
    public final String conv;
    public final ChatMessage message;
    /** What to tell the player (NOTICE/ERROR), else null. */
    public final SocialText info;
    /** With {@link Kind#MESSAGE}: this player is named in it. */
    public final boolean mentioned;
    /** The plain text of {@link #info} as the server sent it, or null. */
    public final String text;

    public SocialEvent(Kind kind, String conv, ChatMessage message, SocialText info) {
        this(kind, conv, message, info, false);
    }

    SocialEvent(Kind kind, String conv, ChatMessage message, SocialText info, boolean mentioned) {
        this.mentioned = mentioned;
        this.kind = kind;
        this.conv = conv;
        this.message = message;
        this.info = info;
        this.text = info == null ? null : info.fallback;
    }

    static SocialEvent of(Kind kind) {
        return new SocialEvent(kind, null, null, null);
    }

    @Override
    public String toString() {
        return kind + (conv != null ? " " + conv : "");
    }
}
