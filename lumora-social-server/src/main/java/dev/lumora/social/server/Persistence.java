package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.model.ChatMessage;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Where the server keeps its data. {@link Hub} works on the in-memory {@link State} and hands over what changed, at the
 * latest after a second; new and changed messages are passed on as they happen. Implementations: {@link PgStore}
 * (PostgreSQL, production) and {@link FileStore} (files, for development, tests and importing old data).
 *
 * <p>Saving has two steps, so that a slow disk or database never holds up the server: {@link #prepare} takes what has to
 * be written (under the hub's lock, only memory), {@link Write#run} writes it (without the lock, one after the other).
 */
interface Persistence extends AutoCloseable {
    State load() throws IOException;

    /** What {@link #prepare} took. After a failure it is part of the next write again. */
    interface Write {
        /** Writes everything; gives the ids of the new messages the store refused (normally none). */
        Set<Long> run() throws IOException;
    }

    /**
     * The changes the state noted ({@link State#takeChanged}: players, friends, requests, blocks, groups, read positions,
     * settings) and the messages queued so far.
     */
    Write prepare(State s);

    /** The same after comparing the whole state with what was written, whether a change was noted or not. */
    default Write prepareAll(State s) {
        return prepare(s);
    }

    /**
     * Compares the next part of the state with the next {@link #prepare}, so that a change nobody noted is found in time.
     * Called regularly under the hub's lock; false if there is nothing to compare.
     */
    default boolean checkNext(State s) {
        return false;
    }

    /** Only the queued messages, for confirming them quickly. {@code nextMessageId} is stored with them. */
    Write prepareMessages(long nextMessageId);

    default void save(State s) throws IOException {
        prepareAll(s).run();
    }

    /** A new message, written with the next {@link Write}; {@code nonce} is the sender's own id for it (may be null). */
    void append(ChatMessage m, String nonce) throws IOException;

    /**
     * A message was edited or deleted. {@code conversation} is the conversation's current in-memory history, for
     * stores that rewrite whole conversations.
     */
    void update(ChatMessage m, Collection<ChatMessage> conversation) throws IOException;

    void deleteConversation(String conv) throws IOException;

    // ------------------------------------------------------------------ administration

    /**
     * A warning, mute or ban.
     *
     * @param by      the moderator; null if that account is gone
     * @param expires end in epoch milliseconds, 0 for good
     * @param lifted  when it was ended early, 0 if it was not
     */
    record Sanction(long id, String uuid, String kind, String reason, String by, long issued, long expires, long lifted,
                    String liftedBy) {
        boolean inForce(long now) {
            return lifted == 0 && (expires == 0 || expires > now);
        }
    }

    /** A deletion somebody asked for: when, and when it is due. */
    record Deletion(long requested, long due) {
    }

    /**
     * What is kept about accounts besides the state.
     *
     * @param ranks     uuid to role of all accounts that are more than a normal user
     * @param banned    accounts the administrator locked out
     * @param sanctions those in force
     * @param deletions uuid to the deletion the account asked for
     * @param settings  limits that differ from the standard, unchecked
     * @param permissions role to what it may do here ({@code lumora.social.*})
     */
    record Accounts(Map<String, String> ranks, Set<String> banned, List<Sanction> sanctions, Map<String, Deletion> deletions,
                    Map<String, Long> settings, Map<String, Set<String>> permissions) {
    }

    /** What the roles may do without a database that says so; the same as in the migrations. */
    Map<String, Set<String>> PERMISSIONS = Map.of("team", Set.of(AccountApi.MODERATE),
            "founder", Set.of(AccountApi.MODERATE, AccountApi.SETTINGS));

    /**
     * The administrator changes ranks and bans in the store while the server runs ({@code --set-role}, {@code --ban}), so
     * {@link AccountService} reads them again and again and never writes them. Called off the hub's lock, as everything
     * below that writes at once: it is stored when the method returns.
     */
    default Accounts accounts() throws IOException {
        return new Accounts(Map.of(), Set.of(), List.of(), Map.of(), Map.of(), PERMISSIONS);
    }

    /** @param value null for the standard */
    default void saveSetting(String key, Long value, String by) throws IOException {
        throw new UnsupportedOperationException();
    }

    /** Stores a new one; gives it back with its id. */
    default Sanction addSanction(Sanction s) throws IOException {
        throw new UnsupportedOperationException();
    }

    /** Ends one early; false if there is none in force with this id. */
    default boolean liftSanction(long id, String by, long at) throws IOException {
        throw new UnsupportedOperationException();
    }

    /** All of an account, newest first, also those that are over. */
    default List<Sanction> sanctions(String uuid) throws IOException {
        throw new UnsupportedOperationException();
    }

    /**
     * Something a player told the moderation about another one.
     *
     * @param reporter null if that account is gone
     * @param closed   when a moderator dealt with it, 0 while it is open
     * @param messages what the reporter chose to show of an encrypted chat; this server checked that it was sent like this
     */
    record Report(long id, String reporter, String target, String reason, String text, long created, long closed, String closedBy,
                  String note, List<Said> messages) {
        boolean open() {
            return closed == 0;
        }

        /** The account of the reporter is gone, the report is still to be looked at. */
        Report withoutReporter() {
            return new Report(id, null, target, reason, text, created, closed, closedBy, note, messages);
        }
    }

    /**
     * A message in a report: written by the reporter or by the other one.
     *
     * @param edited it is what the message was changed to
     * @param files  what came with it: names, sizes and the keys to open them
     * @param link   the address of a link with a card, or null
     */
    record Said(boolean mine, long at, String text, boolean edited, JsonArray files, String link) {
        static JsonArray json(List<Said> l) {
            return Js.array(l, s -> Js.obj().put("mine", s.mine).put("at", s.at).put("text", s.text).put("edited", s.edited)
                    .put("files", s.files).put("link", s.link).json());
        }

        static List<Said> read(JsonObject o) {
            return List.copyOf(Js.list(o, "messages", s -> new Said(Js.bool(s, "mine", false), Js.num(s, "at", 0), Js.str(s, "text", ""),
                    Js.bool(s, "edited", false), Js.array(Js.list(s, "files", f -> f), f -> f), Js.str(s, "link", null))));
        }
    }

    /** A new one, stored with the next {@link #prepare}. Called under the hub's lock. */
    default void addReport(Report r) {
        throw new UnsupportedOperationException();
    }

    /** Newest first, only ids below {@code before}. */
    default List<Report> reports(boolean open, long before, int max) throws IOException {
        throw new UnsupportedOperationException();
    }

    /** Null if there is no open one with this id. */
    default Report closeReport(long id, String by, String note, long at) throws IOException {
        throw new UnsupportedOperationException();
    }

    /** Deletes logins from before {@code logins} and everything else that was noted before {@code others}. */
    default void forgetAudits(long logins, long others) throws IOException {
    }

    /** Removes reports that were closed before {@code time}. */
    default void forgetReports(long time) throws IOException {
    }

    default void addDeletion(String uuid, Deletion d) throws IOException {
        throw new UnsupportedOperationException();
    }

    default void removeDeletion(String uuid) throws IOException {
        throw new UnsupportedOperationException();
    }

    /**
     * Deletes everything about an account and its deletion job with the next {@link #prepare}, after the changes of the
     * state: all of it or nothing. Punishments in force stay, entries of the protocol and open reports of the account lose it.
     * Called under the hub's lock, after the account is gone from the state.
     */
    default void deleteAccount(String uuid) {
        throw new UnsupportedOperationException();
    }

    /** Removes punishments that are over and belong to accounts that do not exist any more. */
    default void forgetSanctions() throws IOException {
    }

    /** An entry of the protocol; the actor is the account asked for. */
    record Audit(long at, String action, String target, String detail) {
    }

    /**
     * What the store alone knows about an account.
     *
     * @param names    every name it was seen with, and since when
     * @param messages all of its own ones, also those the state does not keep
     * @param reports  those it made
     * @param entries  those its devices sent and those that wait for them, without the encrypted content
     */
    record Stored(Map<String, Long> names, List<ChatMessage> messages, List<Audit> audits, List<Report> reports,
                  List<ChatEntry> entries) {
    }

    /** Called off the hub's lock; may take a while but never holds up saving. */
    default Stored stored(String uuid) throws IOException {
        throw new UnsupportedOperationException();
    }

    /** Records a security-relevant action (login, block, ban, settings). Never throws. */
    default void audit(String actor, String action, String target, String detail) {
    }

    // ------------------------------------------------------------------ keys and devices

    /** All accounts that have any; read once when the server starts. */
    default Map<String, Keyring> keyrings() throws IOException {
        return Map.of();
    }

    /** What is stored of one account, {@link Keyring#NONE} if there is nothing. */
    default Keyring keyring(String uuid) throws IOException {
        return Keyring.NONE;
    }

    /**
     * Stores what differs between the two, all of it or nothing. Fails if the stored identity is not the one of {@code before}.
     * The packages of devices that are revoked now go in the same step.
     */
    default void saveKeyring(String uuid, Keyring before, Keyring after) throws IOException {
        throw new UnsupportedOperationException();
    }

    /** How many packages of a device can be given out once each. */
    int PACKAGES = 50;
    /** How many hashes of packages that were given out are remembered for a device. */
    int ISSUED = 2000;

    /**
     * New packages of a device, all of them or none: refused if one was there before. Beyond {@link #PACKAGES} the oldest go.
     *
     * @param lastResort replaces the one there is; null to keep it
     * @param replace    only if that one was made before this time
     * @param since      older ones have ended
     * @return how many there are now, without the last resort
     */
    default int publish(String device, List<byte[]> packages, byte[] lastResort, long replace, long now, long since) throws IOException {
        throw new UnsupportedOperationException();
    }

    /**
     * A package that is given to somebody.
     *
     * @param data null if the device has none at all
     * @param left how many others there are
     */
    record Issued(String device, byte[] data, boolean lastResort, int left) {
    }

    /**
     * Takes one package of each device, each only once ever; the last resort stays. Stored when this returns, or not taken.
     *
     * @param perDay only the last resort of a device that gave out so many others in 24 hours
     */
    default List<Issued> claim(Collection<String> devices, int perDay, long now, long since) throws IOException {
        throw new UnsupportedOperationException();
    }

    /** Which of these devices have any package at all. */
    default Set<String> supplied(Collection<String> devices, long since) throws IOException {
        throw new UnsupportedOperationException();
    }

    /** How many packages these devices have, without the last resorts. */
    default Map<String, Integer> packages(Collection<String> devices, long since) throws IOException {
        throw new UnsupportedOperationException();
    }

    /** Removes packages from before {@code time}, also what is left of those that were given out. */
    default void forgetPackages(long time) throws IOException {
    }

    // ------------------------------------------------------------------ encrypted chats

    /**
     * The devices of a direct chat or of a group. Never changed, always replaced.
     *
     * @param members the devices in it; false for one that cannot read it any more and gets nothing
     */
    record ChatGroup(byte[] id, long epoch, Map<String, Boolean> members) {
    }

    /**
     * What a device sent into a chat, encrypted.
     *
     * @param n      its place among all entries of the server
     * @param sender the device; it gets the entry back without the data
     * @param kind   message, commit or welcome
     * @param id     chosen by the sender
     * @param proof  of a message: see {@link Franking#proof}; else null
     */
    record ChatEntry(long n, String conv, String sender, byte[] group, long epoch, String kind, byte[] id, long at, byte[] data,
                     byte[] proof) {
    }

    /**
     * @param circles the encrypted groups by their ID
     * @param last    the highest number any entry ever had
     */
    record Chats(Map<String, ChatGroup> groups, Map<String, Circle> circles, long last) {
    }

    /** All groups; read once when the server starts. */
    default Chats chats() throws IOException {
        return new Chats(Map.of(), Map.of(), 0);
    }

    // These five are called under the hub's lock and written with the next Write, all of them together.

    /** Null: the group is gone, with everything of its chat. */
    default void saveCircle(String id, Circle c) {
        throw new UnsupportedOperationException();
    }

    default void saveGroup(String conv, ChatGroup g) {
        throw new UnsupportedOperationException();
    }

    /** One for these devices. If the store refuses it, {@link Write#run} gives back its number. */
    default void addEntry(ChatEntry e, Collection<String> devices) {
        throw new UnsupportedOperationException();
    }

    /** The device has everything up to this number. What all devices have is deleted. */
    default void ackEntries(String device, long n) {
        throw new UnsupportedOperationException();
    }

    /** The same for one chat only: the device does not need it any more. */
    default void dropEntries(String conv, String device, long n) {
        throw new UnsupportedOperationException();
    }

    record Page(List<ChatEntry> entries, boolean more) {
    }

    /** What is stored for a device after {@code n}, in order: at most so many and, beyond the first one, so many bytes. */
    default Page entries(String device, long n, int max, int bytes) throws IOException {
        throw new UnsupportedOperationException();
    }

    record Late(String conv, String device) {
    }

    /** Devices for which something waits in a chat since before {@code time}, or more than {@code max} entries. */
    default List<Late> late(long time, int max) throws IOException {
        return List.of();
    }

    // ------------------------------------------------------------------ files

    /**
     * An encrypted file of a message; the bytes are not in the store.
     *
     * @param owner who sent it; null if that account is gone
     * @param size  of the encrypted file
     * @param held  part of a report: the owner cannot delete it any more
     */
    record StoredFile(String id, String owner, long size, byte[] hash, long created, long expires, boolean held) {
    }

    /** All of them; read once when the server starts. */
    default List<StoredFile> files() throws IOException {
        return List.of();
    }

    // These two are called under the hub's lock and written with the next Write.

    default void saveFile(StoredFile f) {
        throw new UnsupportedOperationException();
    }

    default void forgetFile(String id) {
        throw new UnsupportedOperationException();
    }

    /** 32 random bytes only this server knows; made when they are asked for the first time. */
    default byte[] serverKey(String name) throws IOException {
        return Hub.random(32);
    }

    @Override
    default void close() {
    }
}
