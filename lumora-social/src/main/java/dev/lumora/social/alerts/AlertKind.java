package dev.lumora.social.alerts;

import dev.lumora.social.model.Notice;

import java.util.Locale;

/** What a player can be told about, the same in launcher and game ({@code alerts.rs}). */
public enum AlertKind {
    MESSAGE(Category.MESSAGES, true, "short"),
    MENTION(Category.MESSAGES, true, "bright"),
    FRIEND_REQUEST(Category.FRIENDS, true, "soft"),
    FRIEND_ACCEPTED(Category.FRIENDS, true, "soft"),
    FRIEND_REMOVED(Category.FRIENDS, true, "none"),
    FOLLOWER(Category.FRIENDS, true, "none"),
    ONLINE(Category.FRIENDS, true, "none"),
    OFFLINE(Category.FRIENDS, false, "none"),
    SERVER(Category.FRIENDS, false, "none"),
    STATUS(Category.FRIENDS, false, "none"),
    WORLD_INVITE(Category.FRIENDS, true, "soft"),
    PARTY_INVITE(Category.GROUPS, true, "soft"),
    GROUP_INVITE(Category.GROUPS, true, "soft"),
    GROUP(Category.GROUPS, true, "none");

    /** What the history can be filtered by. */
    public enum Category { MESSAGES, FRIENDS, GROUPS }

    public final String id = name().toLowerCase(Locale.ROOT);
    public final Category category;
    final boolean on;
    final String sound;

    AlertKind(Category category, boolean on, String sound) {
        this.category = category;
        this.on = on;
        this.sound = sound;
    }

    public static AlertKind of(Notice.Kind k) {
        return switch (k) {
            case FRIEND_REQUEST -> FRIEND_REQUEST;
            case FRIEND_ACCEPTED -> FRIEND_ACCEPTED;
            case FRIEND_REMOVED -> FRIEND_REMOVED;
            case PARTY_INVITE -> PARTY_INVITE;
            case GROUP_INVITE -> GROUP_INVITE;
            case FOLLOWER -> FOLLOWER;
        };
    }

    /** What friends do right now: it is in the history of this session, but nobody has to look at it. */
    public boolean passing() {
        return this == MESSAGE || this == ONLINE || this == OFFLINE || this == SERVER || this == STATUS;
    }
}
