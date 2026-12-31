package dev.lumora.social.server;

import com.google.gson.JsonObject;

import java.io.IOException;

/**
 * What the REST API ({@code /api/v1/me}, {@code /api/v1/admin/social}) may ask of the social server. The same rules as
 * over the WebSocket apply: the implementation checks everything about the accounts, the caller only who is asking and
 * the permission of the role. Safe on any thread; never called while holding the lock of the {@link Hub}.
 * {@link Hub.Refusal} carries the code of a refusal, {@link IOException} means the store cannot be reached.
 */
interface SocialApi {
    /**
     * {@code {uuid, name, rank, firstSeen, deletion: {requested, due} | null, sanctions: [{kind, reason, issued, expires}]}},
     * only what is in force; null if the account has never signed in.
     */
    JsonObject me(String uuid);

    /** Everything stored about the account, in a readable form; nothing private about others. */
    JsonObject export(String uuid) throws IOException;

    /**
     * The PCs of the account: {@code {pcs: [{pc, name, state: "active" | "blocked" | "pending", devices: [{id, kind, lastActive}],
     * since}]}}; lastActive only to the day.
     */
    JsonObject devices(String uuid);

    /** Blocks a PC at once and ends its connections; refused with {@code device.unknown} if there is none. Stored when this returns. */
    void revokeDevice(String uuid, String pc) throws IOException;

    /** {@code {sessions: [{id, kind: "launcher" | "game", since, device | null}]}}: the connections that are open now. */
    JsonObject sessions(String uuid);

    /** Ends one of them, and its client does not come back by itself; false if there is none with this id. */
    boolean endSession(String uuid, String id);

    /** Asks for the deletion after the time to think it over; gives the time it is due. A second call changes nothing. */
    long requestDeletion(String uuid) throws IOException;

    /** Keeps the account after all; false if no deletion was asked for. */
    boolean cancelDeletion(String uuid) throws IOException;

    /** {@code {sanctions: [{id, kind, reason, by, issued, expires, lifted, liftedBy}]}}, newest first, with the past ones. */
    JsonObject sanctions(String uuid) throws IOException;

    /**
     * A warning, mute or ban, effective at once and on all connections. Stored when this returns.
     *
     * @param by      the moderator; never the account itself, nor somebody of the same or a higher rank
     * @param expires end in epoch milliseconds, 0 for good
     * @return the new entry as in {@link #sanctions}
     */
    JsonObject sanction(String by, String uuid, String kind, String reason, long expires) throws IOException;

    /**
     * Ends a sanction early; false if there is none with this id in force. The caller knows only the id, so this checks the
     * same as {@link #sanction}: refused for the own account and for one of the same or a higher rank.
     */
    boolean lift(String by, long id) throws IOException;

    /**
     * {@code {reports: [{id, reporter: {uuid, name} | null, target: {uuid, name}, reason, text, created, status, closed,
     * closedBy: {uuid, name} | null, note}], more}}: what players reported, newest first, at most 50.
     *
     * @param by     the moderator, who sees nothing about the own account nor about one of the same or a higher rank
     * @param open   those still to be looked at, or the ones that were
     * @param before only older ones than the one with this id
     */
    JsonObject reports(String by, boolean open, long before) throws IOException;

    /**
     * {@code {size, ticket}}: to download a file that is part of a report ({@code GET /api/v1/social/files/{file}}), once and within
     * ten minutes. Null if there is none, or none this moderator sees.
     */
    JsonObject reportedFile(String by, long id, String file) throws IOException;

    /** Notes that somebody looked at a report; gives it as in {@link #reports}, null if there is no open one the moderator sees. */
    JsonObject closeReport(String by, long id, String note) throws IOException;

    /**
     * What a player wrote for the profile, for looking into a report: {@code {profile: {about, color, banner, links, servers}}}.
     * Null if there is no such account; refused like {@link #sanction}.
     */
    JsonObject profile(String by, String uuid);

    /** Takes away the text, the links and the servers of a profile and tells the player; false if there is nothing. */
    boolean clearProfile(String by, String uuid) throws IOException;

    /** {@code {settings: [{key, value, default, min, max}]}}, sorted by key. */
    JsonObject settings();

    /** Changes a limit for everybody at once; refused if the key is unknown or the value out of its range. */
    void changeSetting(String by, String key, long value) throws IOException;
}
