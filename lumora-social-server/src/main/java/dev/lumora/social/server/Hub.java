package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.ConversationInfo;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Profile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The connections of the server: login, handing requests to the service in charge, sending, saving. What a request does
 * is up to the services, which {@link #on register} their operations here and share one lock ({@code this}) that guards
 * all state; sending only queues frames, so holding the lock while broadcasting never blocks on a slow client.
 *
 * <p>Login: {@code hello} (claimed profile) → {@code challenge} (random server id) → client joins at Mojang →
 * {@code login} → {@link Verifier} asks Mojang → {@code welcome}. Every request is checked against the verified profile;
 * replies carry the request id ({@code rid}) as {@code ok} or {@code error}. A request that changed something is
 * confirmed once the change is stored ({@link #persist}), a message is delivered only then.
 */
final class Hub implements WsServer.Handler {
    interface Verifier {
        /** The verified profile, or null when the player did not join this server id. */
        Profile verify(String name, String serverId) throws IOException;
    }

    /** A request that is refused; {@code code} is a key of {@link Texts}, the clients show it in their language. */
    static final class Refusal extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final transient String[] args;
        /** In how many milliseconds the same request can work; 0 if waiting does not help. */
        private long retryAfter;

        Refusal(String code, String... args) {
            super(code, null, false, false);
            this.args = args;
        }

        Refusal retryAfter(long ms) {
            retryAfter = Math.max(1, ms);
            return this;
        }
    }

    /** One request of a signed-in player. */
    record Request(Client client, String me, JsonObject body, long rid) {
        /** The answer, to be completed. */
        Js.Obj ok() {
            return Js.op("ok").put("rid", rid);
        }
    }

    interface Handler {
        /** The answer, null for a plain {@code ok}, or {@link #ANSWERED}. Called under the lock. */
        Js.Obj handle(Request r);
    }

    /** The handler answers itself, or this kind of request gets no answer. */
    static final Js.Obj ANSWERED = Js.obj();

    /**
     * @param rate  how often an account may send it, null if there is no limit or the handler counts it itself
     * @param muted whether muted accounts may send it
     * @param cap   what the client has to understand; for others there is no such operation. Null if it does not matter
     */
    private record Op(LimitService.Limit rate, boolean muted, String cap, Handler handler) {
    }

    /** What this server offers beyond the first version of the protocol ({@code welcome.caps}). */
    private static final List<String> CAPS = List.of("account", "privacy", "friend.meta", "status", "report", DeviceService.CAP, ChatService.CAP,
            CircleService.CAP, ProfileService.CAP, NotificationService.CAP, DiscoverService.CAP);

    /**
     * Clients send these by themselves and without a request id. They would show the player an error nobody understands, so
     * a refusal without an id stays silent.
     */
    private static final Set<String> SILENT = Set.of("presence", "presence.afk", "msg.read", "status.set", "typing", "mls.ack");

    private static final SecureRandom RANDOM = new SecureRandom();
    /** Messages per user in 10 seconds unless the settings say otherwise (raised by tests that page through history). */
    static int messageBurst = 12;

    final Persistence store;
    final State state;
    private final Verifier verifier;
    private final boolean dev;
    private final Map<String, Op> ops = new HashMap<>();
    private final Map<String, List<Client>> online = new HashMap<>();

    final PrivacyService privacy;
    final PrivacySettingsService privacySettings;
    final LimitService limits;
    final AccountService accounts;
    final DeletionService deletions;
    final PresenceService presence;
    final CosmeticsService cosmetics;
    final FriendService friends;
    final SortingService sorting;
    final ConversationService conversations;
    final GroupService groups;
    final PartyService parties;
    final ReportService reports;
    final DeviceService devices;
    final ChatService chat;
    final CircleService circles;
    final ProfileService profiles;
    final NotificationService notices;
    final DiscoverService discover;
    final FileService files;
    final WorldService worlds;
    final Franking franking;
    /** For the REST service: overview, export and deletion of an account, punishments, limits. */
    final SocialAdmin admin;

    private final ExecutorService verifyPool = Executors.newVirtualThreadPerTaskExecutor();
    /** Never asks the store, which can hang: logins that take too long, saving and deletions depend on it. */
    private final ScheduledExecutorService timer = timer("social-timer");
    /** What is read from the store or removed there regularly. */
    private final ScheduledExecutorService reader = timer("social-reader");
    /** Writes to the store, one after the other and never under the lock. */
    private final ExecutorService saver = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "social-store");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean saverWoken = new AtomicBoolean();
    /** {@link State#changes} when the state was written last. */
    private long written;
    /** The next write takes the changes of the state and not only the messages. */
    private boolean writeAll;
    /** The next write compares the whole state, noted changes or not. */
    private boolean compareAll;
    private boolean saveFailed;
    /** Everybody counts as gone, and nobody can sign in any more. */
    private boolean stopping;

    /** Answers held back until what they confirm is stored; {@code refused} if the store did not take the message. */
    private record Waiting(long message, Runnable stored, Runnable refused) {
    }

    private List<Waiting> waiting = new ArrayList<>();
    /** How often ranks and bans are read again, in seconds (lowered by tests). */
    static int rankRefreshSeconds = 30;

    Hub(Persistence store, State state, Verifier verifier, boolean dev) {
        this.store = store;
        this.state = state;
        this.verifier = verifier;
        this.dev = dev;
        privacy = new PrivacyService(state, this::banned);
        limits = new LimitService();
        accounts = new AccountService(this);
        privacySettings = new PrivacySettingsService(this);
        deletions = new DeletionService(this);
        presence = new PresenceService(this);
        cosmetics = new CosmeticsService(this);
        friends = new FriendService(this);
        sorting = new SortingService(this);
        conversations = new ConversationService(this);
        groups = new GroupService(this);
        parties = new PartyService(this);
        reports = new ReportService(this);
        devices = new DeviceService(this);
        chat = new ChatService(this);
        circles = new CircleService(this);
        profiles = new ProfileService(this);
        notices = new NotificationService(this);
        discover = new DiscoverService(this);
        files = new FileService(this);
        worlds = new WorldService(this);
        admin = new SocialAdmin(this);
        try {
            accounts.load();
            devices.load();
            chat.load();
            files.load();
            franking = new Franking(store.serverKey("frank"));
        } catch (IOException e) {
            throw new UncheckedIOException("Bans, devices or groups cannot be read", e); // never run without knowing them
        }
        state.frozenReaders().forEach(conversations::showReads); // an older server may have changed what is shown
        reader.scheduleWithFixedDelay(accounts::refresh, rankRefreshSeconds, rankRefreshSeconds, TimeUnit.SECONDS);
        reader.scheduleWithFixedDelay(accounts::forgetOld, 1, 60, TimeUnit.MINUTES);
        reader.scheduleWithFixedDelay(devices::forgetPackages, 2, 60, TimeUnit.MINUTES);
        reader.scheduleWithFixedDelay(chat::forgetLate, 3, 60, TimeUnit.MINUTES);
        reader.scheduleWithFixedDelay(files::clean, 1, 1, TimeUnit.MINUTES);
        every(1, chat::run);
        every(1, accounts::endSanctions);
        every(1, deletions::run);
        every(1, devices::run);
        every(1800, devices::seenToday);
        every(1, this::saveChanges);
        every(1, worlds::run);
        every(10, () -> writeAll |= store.checkNext(state));
        every(60, circles::prune);
        every(600, limits::prune);
        every(30, parties::pruneInvites);
        every(1, friends::sendWaiting);
        every(5, friends::endRequests);
        every(600, presence::forgetTexts);
        every(600, reports::prune);
        every(60, profiles::minute);
        every(3600, notices::prune);
        every(3600, discover::prune);
    }

    /** Runs something short once, off the lock. */
    Future<?> after(long ms, Runnable r) {
        return timer.schedule(r, ms, TimeUnit.MILLISECONDS);
    }

    private static ScheduledExecutorService timer(String name) {
        return Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    private boolean banned(String uuid) {
        return accounts.banned(uuid);
    }

    /** All operations clients can send once they are signed in. */
    Set<String> ops() {
        return Set.copyOf(ops.keySet());
    }

    /** Runs something again and again under the lock. An exception must not end it: the timer would stop calling. */
    private void every(int seconds, Runnable r) {
        timer.scheduleWithFixedDelay(() -> {
            try {
                synchronized (this) {
                    r.run();
                }
            } catch (RuntimeException e) {
                Log.warn("Regular task failed: " + Log.where(e));
            }
        }, seconds, seconds, TimeUnit.SECONDS);
    }

    /** Registers an operation of the protocol. */
    void on(String op, LimitService.Limit rate, Handler h) {
        register(op, new Op(rate, true, null, h));
    }

    /** One that exists only for clients that said they know it. */
    void onFor(String op, String cap, LimitService.Limit rate, Handler h) {
        register(op, new Op(rate, true, cap, h));
    }

    /** The same for one that reaches others with something new: refused while the account is muted. */
    void onUnlessMuted(String op, LimitService.Limit rate, Handler h) {
        register(op, new Op(rate, false, null, h));
    }

    private void register(String op, Op o) {
        if (ops.put(op, o) != null) {
            throw new IllegalStateException("two handlers for " + op);
        }
    }

    // ------------------------------------------------------------------ saving

    /** Something was handed to the store or changed directly: written at the latest after a second. Under the lock. */
    void changed() {
        state.changes++;
    }

    /** Records a security-relevant action (written with the next save). */
    void audit(String actor, String action, String target, String detail) {
        store.audit(actor, action, target, detail);
        changed();
    }

    /** Runs {@code then} once everything changed so far is stored. The caller holds the lock. */
    void whenStored(Runnable then) {
        writeAll = true;
        whenStored(0, then, then);
    }

    /** The same for a message only, which is much less to write. */
    void whenStored(long message, Runnable stored, Runnable refused) {
        waiting.add(new Waiting(message, stored, refused));
        wakeSaver();
    }

    /** Waits until everything changed so far is stored. Never under the lock, or nothing could be stored. */
    void flush() throws IOException {
        CountDownLatch done = new CountDownLatch(1);
        synchronized (this) {
            whenStored(done::countDown);
        }
        try {
            if (!done.await(10, TimeUnit.SECONDS)) {
                throw new IOException("Saving takes too long");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    /** The next write takes the state too, even if only a message waits for it: messages refer to accounts. */
    void writeStateNext() {
        writeAll = true;
    }

    private void wakeSaver() {
        if (saverWoken.compareAndSet(false, true)) {
            try {
                saver.execute(this::persist);
            } catch (RejectedExecutionException e) {
                // shutting down, which writes everything once more
            }
        }
    }

    /** Every second: what nobody waits for, and what failed before. */
    private void saveChanges() {
        writeAll |= state.changes != written;
        if (writeAll || !waiting.isEmpty()) {
            wakeSaver();
        }
    }

    /**
     * Writes the changes and then sends the answers that waited for them; requests that arrive meanwhile share the next
     * write. After a failure everything stays queued and is tried again. Must not throw.
     */
    private void persist() {
        saverWoken.set(false);
        List<Waiting> done;
        boolean all;
        Set<Long> refused;
        try {
            Persistence.Write write;
            synchronized (this) {
                if (!writeAll && waiting.isEmpty()) {
                    return;
                }
                all = writeAll;
                write = compareAll ? store.prepareAll(state) : all ? store.prepare(state) : store.prepareMessages(state.nextMessageId);
                done = waiting;
                waiting = new ArrayList<>();
                if (all) {
                    written = state.changes;
                    writeAll = false;
                }
            }
            try {
                refused = write.run();
            } catch (IOException | RuntimeException e) {
                synchronized (this) {
                    done.addAll(waiting);
                    waiting = done;
                    writeAll |= all; // or a message alone would confirm what is still missing
                }
                throw e;
            }
        } catch (IOException | RuntimeException e) {
            if (!saveFailed) {
                Log.warn("Saving failed, trying again every second: " + e);
            }
            saveFailed = true;
            return;
        }
        if (saveFailed) {
            Log.info("Saving works again");
            saveFailed = false;
        }
        synchronized (this) {
            for (Waiting w : done) {
                try {
                    (refused.contains(w.message) ? w.refused : w.stored).run();
                } catch (RuntimeException e) {
                    Log.warn("Answer after saving failed: " + Log.where(e));
                }
            }
        }
    }

    void shutdown() {
        timer.shutdownNow();
        reader.shutdownNow();
        verifyPool.shutdownNow();
        devices.close();
        endConnections();
        saver.shutdown();
        try {
            saver.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (this) {
            writeAll = true;
            compareAll = true;
        }
        persist();
        synchronized (this) {
            writeAll |= state.changes != written; // what was stored may have moved read marks
        }
        persist();
        store.close();
    }

    /**
     * Whoever is still there leaves now, by the same rules as at the end of a connection. The real ends come at any time while
     * the server stops: before the last save, in the middle of it or never.
     */
    private synchronized void endConnections() {
        stopping = true;
        profiles.store();
        for (List<Client> sessions : List.copyOf(online.values())) {
            for (Client c : List.copyOf(sessions)) {
                try {
                    c.gone();
                } catch (RuntimeException e) {
                    Log.warn("End of a connection failed: " + e); // everything else still has to be saved
                }
            }
        }
    }

    // ------------------------------------------------------------------ connections

    synchronized int onlineUsers() {
        return online.size();
    }

    /** Everybody who is connected. */
    Set<String> players() {
        return online.keySet();
    }

    boolean online(String uuid) {
        return online.containsKey(uuid);
    }

    List<Client> sessions(String uuid) {
        return online.getOrDefault(uuid, List.of());
    }

    @Override
    public WsServer.Session open(WsServer.Conn conn) {
        Client c = new Client(conn);
        timer.schedule(() -> {
            if (c.profile == null) {
                c.conn.close(1008, "login timeout");
            }
        }, 30, TimeUnit.SECONDS);
        return c;
    }

    /** One connection. */
    final class Client implements WsServer.Session {
        final WsServer.Conn conn;
        Profile claimed;
        String serverId;
        volatile Profile profile;
        String kind = "game";
        Presence presence = Presence.OFFLINE;
        /** Since when nobody has touched the game, 0 if somebody does. Gone with the connection. */
        long afk;
        /** Shared status lines of this session by key (addon id): text and scope; gone with the connection. */
        final Map<String, String[]> statuses = new HashMap<>();
        /** Worn cosmetics (cleaned loadout) and who sees them; null if none. Gone with the connection. */
        JsonArray cosmetics;
        String cosmeticsScope = "all";
        /** Players whose cosmetics this session watches (the players near it in the game). */
        Set<String> watching = new LinkedHashSet<>();
        boolean verifying;
        /** What the client understands beyond the first version of the protocol. */
        Set<String> caps = Set.of();
        /** The connection is gone (guarded by the hub's lock): a login that is still being checked must not count. */
        boolean closed;
        /** Known to the account itself only: names the connection in the REST API. */
        final String id = HexFormat.of().formatHex(random(16));
        /** What this connection has to sign, never the same for two. */
        final byte[] challenge = random(KeyFormat.RANDOM);
        /** Since when the player is signed in here. */
        long since;
        /** The device this connection proved to be, or null. */
        String device;
        /** What it got of the encrypted chats; null if it did not ask, or another one of the same device did since. */
        ChatService.Line line;
        /** What the login brought to prove that it has the identity of the account, or null. */
        private String proof;
        /** The identity this connection proved to have when it signed in, or null. */
        byte[] identity;

        Client(WsServer.Conn conn) {
            this.conn = conn;
        }

        boolean game() {
            return kind.equals("game");
        }

        /** What the player does in this session until the client says more. */
        Presence idle() {
            return new Presence(kind.equals("launcher") ? Presence.State.LAUNCHER : Presence.State.MENU, "", "");
        }

        @Override
        public void onText(String text) {
            JsonObject o;
            try {
                o = Js.object(text);
            } catch (RuntimeException e) {
                conn.close(1007, "invalid json");
                return;
            }
            String op = Js.str(o, "op", "");
            long rid = Js.num(o, "rid", -1);
            if (profile == null) {
                handshake(op, o);
                return;
            }
            try {
                synchronized (Hub.this) {
                    if (!closed) {
                        handle(op, new Request(this, profile.uuid, o, rid));
                    }
                }
            } catch (Refusal r) {
                if (rid >= 0 || !SILENT.contains(op)) {
                    conn.send(error(rid, r));
                }
            } catch (RuntimeException e) {
                Log.warn("Request " + Rules.clean(op, 32, false) + " failed: " + Log.where(e));
                conn.send(error(rid, new Refusal("server.internal")));
            }
        }

        private void handshake(String op, JsonObject o) {
            if (op.equals("hello") && claimed == null) {
                if (Js.num(o, "v", -1) != Rules.PROTOCOL) {
                    reject(false, "login.protocol", String.valueOf(Js.num(o, "v", -1)), String.valueOf(Rules.PROTOCOL));
                    return;
                }
                claimed = Profile.read(Js.obj(o, "profile"));
                if (claimed == null) {
                    reject(false, "login.invalid_profile");
                    return;
                }
                kind = "launcher".equals(Js.str(o, "client", "")) ? "launcher" : "game";
                caps = Rules.caps(o.get("caps"));
                serverId = Rules.newLoginId(RANDOM);
                Js.Obj answer = Js.op("challenge").put("serverId", serverId).put("dev", dev);
                if (caps.contains(DeviceService.CAP)) {
                    answer.put("e2ee", KeyFormat.text(challenge));
                }
                conn.send(answer.toString());
            } else if (op.equals("login") && serverId != null && !verifying) {
                verifying = true;
                proof = caps.contains(DeviceService.CAP) ? Js.str(o, "e2eeSig", null) : null;
                verifyPool.execute(this::verify);
            } else {
                conn.close(1008, "login first");
            }
        }

        private void verify() {
            Profile p;
            try {
                p = dev ? claimed : verifier.verify(claimed.name, serverId);
            } catch (IOException | RuntimeException e) {
                Log.warn("Mojang check failed: " + e.getMessage());
                reject(true, "login.mojang_unreachable");
                return;
            }
            if (p == null || !p.uuid.equals(claimed.uuid)) {
                reject(false, "account.not_verified", claimed.name);
                return;
            }
            // only now: who is not that player does not get the server to check signatures
            byte[] proven = proof == null ? null : devices.identityOf(p.uuid, challenge, proof);
            synchronized (Hub.this) {
                if (closed || stopping) {
                    return;
                }
                if (accounts.banned(p.uuid)) {
                    reject(false, "account.banned");
                    return;
                }
                if (deletions.running(p.uuid)) {
                    reject(true, "account.deleting");
                    return;
                }
                identity = proven;
                Client instead = null;
                if (sessions(p.uuid).size() >= limits.get(LimitService.Limit.CONNECTIONS)) {
                    // a stolen session is enough to take every place, but not to keep out whoever has the identity
                    instead = devices.proven(p.uuid, this)
                            ? sessions(p.uuid).stream().filter(c -> !devices.proven(p.uuid, c)).findFirst().orElse(null) : null;
                    if (instead == null) {
                        reject(false, "account.too_many_connections");
                        return;
                    }
                }
                try {
                    login(this, p);
                    if (instead != null) {
                        end(instead, false, "account.too_many_connections"); // after the login: the player never was away
                    }
                } catch (RuntimeException e) {
                    // or the client waits for an answer that never comes, and may count as online
                    reject(true, "server.internal");
                    gone();
                    throw e; // printed with its place
                }
            }
        }

        /** {@code retry}: only for now, the client may try again by itself. */
        void reject(boolean retry, String code, String... args) {
            conn.send(Js.op("rejected").put("code", code).put("args", args(args)).put("reason", Texts.text(code, args))
                    .put("retry", retry).toString());
            conn.close(1008, "rejected");
        }

        @Override
        public void onClose() {
            synchronized (Hub.this) {
                gone();
            }
        }

        private void gone() {
            if (closed) {
                return;
            }
            closed = true;
            if (profile != null) {
                logout(this);
            }
        }
    }

    /** Ends all connections of an account. They count as gone at once, whatever the clients do. Under the lock. */
    void end(String uuid, String code) {
        List.copyOf(sessions(uuid)).forEach(c -> end(c, false, code));
    }

    /** The same for one connection; {@code retry}: its client may sign in again by itself. */
    void end(Client c, boolean retry, String code) {
        c.reject(retry, code);
        c.gone();
    }

    private void login(Client c, Profile p) {
        boolean renamed = accounts.seen(p);
        presence.change(p.uuid, () -> {
            c.presence = c.idle();
            c.profile = p;
            c.since = System.currentTimeMillis();
            online.computeIfAbsent(p.uuid, k -> new ArrayList<>()).add(c);
            Log.info("Login (" + c.kind + ")"); // not whose: the log is not there to tell who played when
            audit(p.uuid, "login", c.kind, renamed ? "renamed to " + p.name : null);
            JsonObject welcome = welcome(p.uuid);
            if (c.caps.contains(DeviceService.CAP)) {
                welcome.add("e2ee", devices.welcome(c));
            }
            if (c.caps.contains(ChatService.CAP)) {
                welcome.add("archived", conversations.archived(p.uuid));
            }
            if (c.caps.contains(CircleService.CAP)) {
                circles.welcome(p.uuid, welcome);
            }
            c.conn.trust();
            c.conn.send(welcome.toString());
            c.conn.send(accounts.json(p.uuid));
            privacySettings.welcome(c);
            sorting.welcome(c);
            profiles.welcome(c);
            notices.welcome(c);
            discover.welcome(c);
            worlds.welcome(c);
        });
        if (renamed) {
            accounts.renamed(p.uuid);
        }
    }

    private JsonObject welcome(String uuid) {
        JsonArray groupList = new JsonArray();
        List<ConversationInfo> convs = new ArrayList<>();
        groups.welcome(uuid, groupList, convs);
        conversations.welcome(uuid, convs);
        return Js.op("welcome").put("self", accounts.self(uuid).json()).put("friends", friends.json(uuid))
                .put("requests", friends.requestsJson(uuid)).put("groups", groupList)
                .put("conversations", Js.array(convs, ConversationInfo::json))
                .put("party", parties.json(uuid)).put("partyInvites", parties.invitesJson(uuid))
                .put("settings", accounts.settingsJson(uuid)).put("blocked", friends.blockedJson(uuid))
                .put("caps", Js.array(caps(), Js::prim)).put("limits", limits.forClients()).json();
    }

    private List<String> caps() {
        List<String> all = new ArrayList<>(CAPS);
        if (files.ready()) {
            all.add(FileService.CAP);
        }
        if (worlds.ready()) {
            all.add(WorldService.CAP);
        }
        return all;
    }

    private void logout(Client c) {
        String uuid = c.profile.uuid;
        accounts.left(uuid);
        presence.change(uuid, () -> {
            cosmetics.end(c);
            worlds.gone(c);
            List<Client> list = online.get(uuid);
            if (list != null) {
                list.remove(c);
                if (list.isEmpty()) {
                    online.remove(uuid);
                }
            }
        });
        if (!online(uuid)) {
            profiles.end(uuid);
        }
    }

    // ------------------------------------------------------------------ requests

    private void handle(String name, Request r) {
        Op op = ops.get(name);
        if (op == null || op.cap != null && !r.client.caps.contains(op.cap)) {
            throw new Refusal("request.unknown", Rules.clean(name, 32, false));
        }
        if (!op.muted) {
            accounts.checkMuted(r.me);
        }
        long changesBefore = state.changes;
        if (op.rate != null) {
            limits.take(r.me, op.rate);
        }
        Js.Obj reply = op.handler.handle(r);
        if (reply == ANSWERED || r.rid < 0) {
            return;
        }
        String msg = (reply == null ? r.ok() : reply).toString();
        if (state.changes != changesBefore) {
            whenStored(() -> r.client.conn.send(msg));
        } else {
            r.client.conn.send(msg);
        }
    }

    static String error(long rid, Refusal r) {
        String code = r.getMessage();
        Js.Obj o = Js.op("error").put("rid", rid).put("code", code).put("args", args(r.args)).put("message", Texts.text(code, r.args));
        return (r.retryAfter > 0 ? o.put("retryAfter", r.retryAfter) : o).toString();
    }

    private static JsonArray args(String... args) {
        return Js.array(List.of(args), Js::prim);
    }

    static byte[] random(int len) {
        byte[] b = new byte[len];
        RANDOM.nextBytes(b);
        return b;
    }

    static String randomId(int len) {
        String chars = "abcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < len; i++) {
            s.append(chars.charAt(RANDOM.nextInt(chars.length())));
        }
        return s.toString();
    }

    static String uuidArg(JsonObject o) {
        String u = Rules.uuid(Js.str(o, "uuid", null));
        if (u == null) {
            throw new Refusal("player.invalid");
        }
        return u;
    }

    /** At most {@code max} players; what is no uuid is skipped. */
    static Set<String> uuidList(JsonObject o, String key, int max) {
        Set<String> out = new LinkedHashSet<>();
        JsonElement a = o.get(key);
        if (a != null && a.isJsonArray()) {
            for (JsonElement e : a.getAsJsonArray()) {
                if (out.size() >= max) {
                    break;
                }
                String u = e.isJsonPrimitive() ? Rules.uuid(e.getAsString()) : null;
                if (u != null) {
                    out.add(u);
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ sending

    void sendTo(String uuid, String msg) {
        for (Client c : sessions(uuid)) {
            c.conn.send(msg);
        }
    }

    /** Only to connections whose client said that it knows such messages. */
    void sendTo(String uuid, String cap, String msg) {
        for (Client c : sessions(uuid)) {
            if (c.caps.contains(cap)) {
                c.conn.send(msg);
            }
        }
    }

    /** The same for many: it is encoded only once. */
    void sendTo(Collection<String> uuids, String cap, String msg) {
        byte[] frame = WsServer.text(msg);
        for (String uuid : uuids) {
            for (Client c : sessions(uuid)) {
                if (c.caps.contains(cap)) {
                    c.conn.queue(frame);
                }
            }
        }
    }

    void notice(String uuid, String code, String... args) {
        sendTo(uuid, Js.op("notice").put("code", code).put("args", args(args)).put("text", Texts.text(code, args)).toString());
    }
}
