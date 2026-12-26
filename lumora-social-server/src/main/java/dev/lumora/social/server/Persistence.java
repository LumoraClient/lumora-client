package dev.lumora.social.server;

import dev.lumora.social.model.ChatMessage;

import java.io.IOException;
import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * Where the server keeps its data. {@link Hub} works on the in-memory {@link State} and hands it over once a second when
 * something changed; new and changed messages are passed on as they happen. Implementations: {@link PgStore}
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
     * The changes of the state (players, friends, requests, blocks, groups, read positions, settings) and the messages
     * queued so far.
     */
    Write prepare(State s);

    /** Only the queued messages, for confirming them quickly. {@code nextMessageId} is stored with them. */
    Write prepareMessages(long nextMessageId);

    default void save(State s) throws IOException {
        prepare(s).run();
    }

    /** A new message, written with the next {@link Write}; {@code nonce} is the sender's own id for it (may be null). */
    void append(ChatMessage m, String nonce) throws IOException;

    /**
     * A message was edited or deleted. {@code conversation} is the conversation's current in-memory history, for
     * stores that rewrite whole conversations.
     */
    void update(ChatMessage m, Collection<ChatMessage> conversation) throws IOException;

    void deleteConversation(String conv) throws IOException;

    /**
     * What the administrator sets for accounts.
     *
     * @param ranks  uuid to role of all accounts that are more than a normal user
     * @param banned accounts that may not use Lumora Social
     */
    record Accounts(Map<String, String> ranks, Set<String> banned) {
    }

    /**
     * The administrator changes ranks and bans in the store while the server runs ({@code --set-role}, {@code --ban}), so
     * {@link Hub} reads them again and again and never writes them. Called off the hub's lock.
     */
    default Accounts accounts() throws IOException {
        return new Accounts(Map.of(), Set.of());
    }

    /** Records a security-relevant action (login, block, ban, settings). Never throws. */
    default void audit(String actor, String action, String target, String detail) {
    }

    @Override
    default void close() {
    }
}
