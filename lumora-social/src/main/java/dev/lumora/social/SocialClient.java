package dev.lumora.social;

import com.google.gson.JsonObject;
import dev.lumora.social.e2ee.ChatFiles;
import dev.lumora.social.e2ee.Chats;
import dev.lumora.social.e2ee.DeviceKeys;
import dev.lumora.social.model.Activity;
import dev.lumora.social.model.ChatMessage;
import dev.lumora.social.model.Circle;
import dev.lumora.social.model.ConversationInfo;
import dev.lumora.social.model.Discover;
import dev.lumora.social.model.Folder;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.FriendMetas;
import dev.lumora.social.model.FriendRequest;
import dev.lumora.social.model.FriendWorld;
import dev.lumora.social.model.Group;
import dev.lumora.social.model.GroupInvite;
import dev.lumora.social.model.Party;
import dev.lumora.social.model.PartyInvite;
import dev.lumora.social.model.PlayerCard;
import dev.lumora.social.model.Member;
import dev.lumora.social.model.Notice;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.ProfileInfo;
import dev.lumora.social.model.Role;
import dev.lumora.social.model.SharedWorld;
import dev.lumora.social.model.StatusText;
import dev.lumora.social.model.Suggestion;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Client of a Lumora Social server (friends, groups, chat), used by the launcher and the companion mod.
 * <p>
 * Connection: WebSocket ({@code java.net.http}, no extra library) → {@code hello} with the profile → the server hands out
 * a random server id → {@link Identity#join} proves the account to Mojang (official session join) → {@code login} → the
 * server checks with Mojang ({@code hasJoined}) and answers {@code welcome} with friends, requests, groups and
 * conversations. No token or password ever reaches the Lumora server. Lost connections are re-established with
 * backoff (2 s … 60 s), also when Mojang cannot be reached; a rejected login stops until {@link #reconnect()}.
 * <p>
 * Everything meant for the player is a {@link SocialText}: a code the user interface has its own text for.
 * <p>
 * All state getters return copies and may be called from any thread; listeners run on the client's worker thread.
 */
public final class SocialClient implements AutoCloseable {
    public enum Status { STOPPED, CONNECTING, ONLINE, OFFLINE, REJECTED }

    /** Who is connecting and how the account is proven. */
    public interface Identity {
        Profile profile();

        /**
         * Official Mojang session join for {@code serverId} (see {@link MojangSession}). Only a
         * {@link MojangSession.SessionException} that is not temporary ends in REJECTED; after any other failure the
         * client tries again later.
         */
        void join(String serverId) throws IOException;
    }

    /** A message typed here and not yet confirmed by the server. */
    public static final class Pending {
        public final String nonce;
        public final String conv;
        public final String text;
        public final long at;
        /** Why it was not sent; null while it is on its way. */
        public final SocialText error;

        Pending(String nonce, String conv, String text, long at, SocialText error) {
            this.nonce = nonce;
            this.conv = conv;
            this.text = text;
            this.at = at;
            this.error = error;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long WATCHDOG_MS = 75_000;
    /** After a page of history could not be loaded, the next try waits this long. */
    private static final long HISTORY_RETRY_MS = 10_000;

    /** What this client understands beyond the first version of the protocol ({@code hello.caps}). */
    private static final List<String> CAPS = List.of("account", "privacy", "friend.meta", "status", "report", "profile", "notify", "discover", "worlds");
    /** Additionally with keys for this account. */
    private static final List<String> CAPS_KEYS = List.of("account", "privacy", "friend.meta", "status", "report", "profile", "notify", "discover", "worlds",
            DeviceKeys.CAP, Chats.CAP, Chats.CAP_GROUPS, ChatFiles.CAP);
    /** The server passes on that somebody is typing at most this often. */
    private static final long TYPING_EVERY_MS = 3_000;
    /** So long after the last sign somebody counts as typing. */
    private static final long TYPING_SHOWN_MS = 6_000;
    /** Messages one report can carry. */
    public static final int REPORT_MESSAGES_MAX = 20;
    /** So long a connection waits for the library with the keys, before the server is contacted. */
    private static final long KEYS_WAIT_MS = 10_000;

    private final URI uri;
    private final Identity identity;
    private final String clientKind;
    private final String clientVersion;
    /** Null without keys (the launcher has its own client). */
    private final DeviceKeys keys;
    private final ChatFiles files;
    /** Messages are never sent without encryption, whatever the server says it knows and even if the keys are missing. */
    private final boolean encryptedOnly;
    /** This connection told the server that it knows keys. */
    private volatile boolean keysOffered;
    private final List<Consumer<SocialEvent>> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lumora-social");
        t.setDaemon(true);
        return t;
    });
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    // state, guarded by this
    private Status status = Status.STOPPED;
    private SocialText statusText = SocialText.NONE;
    private Profile self;
    private final Map<String, Friend> friends = new LinkedHashMap<>();
    private List<FriendRequest> requests = List.of();
    private Party party;
    private List<PartyInvite> partyInvites = List.of();
    /** Own settings as the server keeps them: who may send requests, the chosen status. */
    private String requestPolicy = "everyone";
    private String presenceMode = "online";
    private boolean showBadge = true;
    /** Players in this game who play with Lumora and show the badge (from the watched players and tab-list lookups). */
    private final Set<String> lumoraPlayers = new HashSet<>();
    /** The Lumora ranks of those players, only the ones that are shown. */
    private final Map<String, dev.lumora.social.model.Rank> lumoraRanks = new HashMap<>();
    private List<Profile> blocked = List.of();
    private Limits limits = Limits.STANDARD;
    private long mutedUntil;
    private long deletionDue;
    /** What the server can beyond the first version ({@code welcome.caps}). */
    private Set<String> serverCaps = Set.of();
    /** Null until the server told it after the login. */
    private Privacy privacy;
    private FriendMetas metas = FriendMetas.EMPTY;
    private StatusText ownStatusText;
    /** What the player wrote for the profile; null until the server told it. */
    private ProfileInfo profile;
    /** What happened, as the server keeps it, newest first; never changed, only replaced. */
    private List<Notice> notices = List.of();
    /** Null until the server told it. */
    private Discover discover;
    /** Whether nobody touches the game; told again after every login. */
    private boolean afk;
    /** {@link #friends()} and {@link #groups()} as they are, null once something changed: views ask for them all the time. */
    private List<Friend> friendList;
    private List<Group> groupList;
    private volatile long revision;
    private volatile int logins;
    /** Those from before encryption. */
    private final Map<String, Group> groups = new LinkedHashMap<>();
    /** The encrypted ones by ID, as far as the server knows them; never changed, only replaced. */
    private volatile Map<String, Circle> circles = Map.of();
    /** Open invitations to encrypted groups, the oldest first; never changed, only replaced. */
    private volatile List<GroupInvite> groupInvites = List.of();
    private final Map<String, ConversationInfo> convs = new HashMap<>();
    private final Map<String, List<ChatMessage>> messages = new HashMap<>();
    private final Set<String> historyComplete = new HashSet<>();
    /** Conversations whose history is being loaded, with the token of that request. */
    private final Map<String, Object> historyLoading = new HashMap<>();
    /** Conversations whose history could not be loaded, with the time of the next try. */
    private final Map<String, Long> historyRetry = new HashMap<>();
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private Presence presence;
    /** Own shared status lines by key: text and scope; sent again after every login. */
    private final Map<String, String[]> statuses = new LinkedHashMap<>();
    /** Own cosmetics loadout and its scope; sent again after every login (null: none). */
    private com.google.gson.JsonArray cosmetics;
    private String cosmeticsScope = "all";
    private volatile CosmeticsListener cosmeticsListener;
    /** The worlds this player can join, by friend. */
    private final Map<String, FriendWorld> worlds = new LinkedHashMap<>();
    /** The own world as the server sees it, null while it is not shared. */
    private SharedWorld sharedWorld;
    /** How the own world was opened; sent again after every login, until it is closed. */
    private JsonObject openedWorld;
    private volatile WorldListener worldListener;
    private String focused;
    /** Conversations the player put away; views show them again as long as something in them is unread. */
    private final Set<String> archived = new HashSet<>();
    /** Who is typing to this player, with the time of the last sign. */
    private final Map<String, Long> typing = new ConcurrentHashMap<>();
    /** The same for each encrypted group. */
    private final Map<String, Map<String, Long>> groupTyping = new ConcurrentHashMap<>();
    private String typingTo;
    private long typingAt;

    // connection
    private volatile WebSocket ws;
    /** Completes with the reason when the current connection ends. */
    private volatile CompletableFuture<SocialText> connection;
    private CompletableFuture<WebSocket> sendChain = CompletableFuture.completedFuture(null);
    private final AtomicLong rids = new AtomicLong();
    private final Map<Long, CompletableFuture<JsonObject>> calls = new ConcurrentHashMap<>();
    private volatile boolean closed;
    private volatile boolean rejected;
    private volatile long lastSeen;
    private Thread loop;

    /**
     * @param clientKind "launcher" or "game" (shown nowhere, for server statistics and debugging)
     */
    public SocialClient(URI uri, Identity identity, String clientKind, String clientVersion, Presence initial) {
        this(uri, identity, clientKind, clientVersion, initial, null, false);
    }

    /**
     * A client that writes messages only encrypted.
     *
     * @param keys the keys of this device, or null; started and closed together with this client
     */
    public SocialClient(URI uri, Identity identity, String clientKind, String clientVersion, Presence initial, DeviceKeys keys) {
        this(uri, identity, clientKind, clientVersion, initial, keys, true);
    }

    private SocialClient(URI uri, Identity identity, String clientKind, String clientVersion, Presence initial, DeviceKeys keys,
            boolean encryptedOnly) {
        this.encryptedOnly = encryptedOnly;
        this.keys = keys;
        this.uri = uri;
        this.identity = identity;
        this.clientKind = clientKind;
        this.clientVersion = clientVersion;
        this.presence = initial;
        this.files = keys == null ? null : new ChatFiles(keys.chats(), body -> call(Js.obj().putAll(body)), http, uri);
        if (keys != null) {
            keys.attach(new KeysLink());
            keys.chats().attach(new ChatsLink());
        }
    }

    /** What the encrypted chats need of the connection. */
    private final class ChatsLink implements Chats.Link {
        @Override
        public CompletableFuture<JsonObject> call(JsonObject body) {
            return SocialClient.this.call(Js.obj().putAll(body));
        }

        @Override
        public void send(JsonObject body) {
            sendRaw(body.toString());
        }

        @Override
        public void changed(String uuid) {
            later(() -> fire(new SocialEvent(SocialEvent.Kind.CONVERSATION, conv(uuid), null, null)));
        }

        @Override
        public void message(Chats.Line m, boolean mentioned) {
            if (m.group()) {
                Map<String, Long> t = groupTyping.get(m.uuid());
                if (t != null) {
                    t.remove(m.sender());
                }
            } else {
                typing.remove(m.uuid());
            }
            if (m.kind() == Chats.Kind.INVITE) {
                return; // the server tells about it, too
            }
            String conv = m.group() ? Conv.group(m.uuid()) : conv(m.uuid());
            later(() -> fire(new SocialEvent(SocialEvent.Kind.MESSAGE, conv, new ChatMessage(m.n(), conv,
                    m.group() ? m.sender() : m.uuid(), m.kind() == Chats.Kind.TEXT ? m.text() : "", m.at()), null, mentioned)));
        }

        @Override
        public void failed(String uuid, SocialText why) {
            later(() -> fire(new SocialEvent(SocialEvent.Kind.ERROR, null, null, why)));
        }

        @Override
        public List<String> groups() {
            return can(Chats.CAP_GROUPS) ? List.copyOf(circles.keySet()) : null;
        }

        @Override
        public boolean tellsRead(String uuid) {
            return showsOnline(uuid);
        }

        private String conv(String uuid) {
            Chats.Chat c = keys.chats().chat(uuid);
            return c != null && c.group() || circles.containsKey(uuid) ? Conv.group(uuid) : Conv.dm(identity.profile().uuid, uuid);
        }
    }

    /** Whether a friend may see that this player is there; as long as the server has not told the settings, it is a no. */
    private synchronized boolean showsOnline(String uuid) {
        if (privacy == null || presenceMode.equals("invisible") || !friends.containsKey(uuid)) {
            return false;
        }
        for (Privacy.Rule r : privacy.exceptions) {
            if (r.key() == Privacy.Key.ONLINE && r.profile().uuid.equals(uuid)) {
                return r.allow();
            }
        }
        return privacy.level(Privacy.Key.ONLINE) != Privacy.Level.NOBODY;
    }

    /** What the keys need of the connection. */
    private final class KeysLink implements DeviceKeys.Link {
        @Override
        public CompletableFuture<JsonObject> call(Js.Obj body) {
            return SocialClient.this.call(body);
        }

        @Override
        public void changed() {
            later(() -> fire(SocialEvent.of(SocialEvent.Kind.KEYS)));
        }

        @Override
        public void warn(String uuid, DeviceKeys.Trust what) {
            String name = nameOf(uuid);
            tell(switch (what) {
                case CHANGED -> SocialText.client("identity_changed", name);
                case BACK -> SocialText.client("identity_back", name);
                case ROLLBACK -> SocialText.client("identity_rollback", name);
                default -> SocialText.client("identity_invalid", name);
            });
        }

        @Override
        public void resetRequested(long due) {
            tell(SocialText.client("identity_reset", Long.toString(due)));
        }

        /** Shown also to a player who does not want to be disturbed. */
        private void tell(SocialText text) {
            later(() -> fire(new SocialEvent(SocialEvent.Kind.ERROR, null, null, text)));
        }
    }

    /** The keys of this device, or null. */
    public DeviceKeys keys() {
        return keys;
    }

    /** The encrypted chats of this device, or null without keys. */
    public Chats chats() {
        return keys == null ? null : keys.chats();
    }

    /** Files of encrypted chats, null without keys; the server has to know {@link ChatFiles#CAP}. */
    public ChatFiles files() {
        return files;
    }

    public URI uri() {
        return uri;
    }

    public void addListener(Consumer<SocialEvent> l) {
        listeners.add(l);
    }

    public void removeListener(Consumer<SocialEvent> l) {
        listeners.remove(l);
    }

    // ------------------------------------------------------------------ lifecycle

    public synchronized void start() {
        if (closed || (loop != null && loop.isAlive())) {
            return;
        }
        rejected = false;
        if (keys != null) {
            keys.start();
        }
        loop = new Thread(this::run, "lumora-social-connection");
        loop.setDaemon(true);
        loop.start();
    }

    /** Reconnect now (after a rejected login, e.g. once the user signed in again, or to skip the backoff). */
    public synchronized void reconnect() {
        if (closed) {
            return;
        }
        if (loop != null && loop.isAlive()) {
            rejected = false;
            WebSocket w = ws;
            if (w != null) {
                w.abort();
            }
            loop.interrupt();
        } else {
            start();
        }
    }

    @Override
    public void close() {
        Thread t;
        synchronized (this) {
            closed = true;
            t = loop;
        }
        WebSocket w = ws;
        if (w != null) {
            try {
                w.sendClose(WebSocket.NORMAL_CLOSURE, "bye").orTimeout(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // closing anyway
            }
            w.abort();
        }
        if (t != null) {
            t.interrupt();
        }
        if (keys != null) {
            files.close();
            keys.close();
        }
        setStatus(Status.STOPPED, SocialText.NONE);
        worker.shutdown();
    }

    private void run() {
        long backoff = 2000;
        while (!closed) {
            setStatus(Status.CONNECTING, SocialText.NONE);
            boolean wasOnline = false;
            SocialText reason;
            CompletableFuture<SocialText> done = new CompletableFuture<>();
            connection = done;
            try {
                keysOffered = keys != null && keys.ready(identity.profile().uuid, KEYS_WAIT_MS);
                WebSocket w = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
                        .buildAsync(uri, new Receiver(done)).get(20, TimeUnit.SECONDS);
                ws = w;
                synchronized (this) {
                    sendChain = CompletableFuture.completedFuture(w);
                }
                lastSeen = System.currentTimeMillis();
                sendRaw(Js.op("hello").put("v", Rules.PROTOCOL).put("profile", identity.profile().json())
                        .put("client", clientKind).put("version", clientVersion)
                        .put("caps", Js.array(keysOffered ? CAPS_KEYS : CAPS, Js::prim)).toString());
                reason = null;
                while (reason == null && !closed) {
                    try {
                        reason = done.get(5, TimeUnit.SECONDS);
                    } catch (TimeoutException e) {
                        if (System.currentTimeMillis() - lastSeen > WATCHDOG_MS) {
                            w.abort();
                            reason = SocialText.client("no_answer");
                        }
                    }
                    wasOnline |= status() == Status.ONLINE;
                }
            } catch (InterruptedException e) {
                reason = SocialText.client("reconnecting");
            } catch (Exception e) {
                reason = describe(e);
            }
            connection = null;
            WebSocket w = ws;
            ws = null;
            if (w != null) {
                w.abort();
            }
            failCalls(SocialText.client("disconnected"));
            if (keys != null) {
                keys.disconnected();
            }
            if (closed) {
                break;
            }
            if (rejected) {
                return; // status REJECTED stays until reconnect()
            }
            setStatus(Status.OFFLINE, reason == null ? SocialText.NONE : reason);
            if (wasOnline) {
                backoff = 2000;
            }
            try {
                Thread.sleep(backoff + RANDOM.nextInt(1000));
            } catch (InterruptedException e) {
                backoff = 1000;
                continue;
            }
            backoff = Math.min(backoff * 2, 60_000);
        }
    }

    /** Ends the current connection; the loop in {@link #run()} tries again later. */
    private void lost(SocialText reason) {
        CompletableFuture<SocialText> c = connection;
        if (c != null) {
            c.complete(reason);
        }
    }

    /** The login failed for good: status REJECTED until {@link #reconnect()}. */
    private void reject(SocialText reason, String closeReason) {
        rejected = true;
        setStatus(Status.REJECTED, reason);
        WebSocket w = ws;
        if (w != null) {
            w.sendClose(WebSocket.NORMAL_CLOSURE, closeReason);
        }
    }

    /** Runs on the worker thread after everything received so far; nothing once the client is closed. */
    private void later(Runnable r) {
        try {
            worker.execute(r);
        } catch (RejectedExecutionException e) {
            // closed
        }
    }

    private static SocialText describe(Throwable e) {
        Throwable c = e;
        while (c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
        }
        String m = c.getMessage();
        String detail = Rules.clean(m == null || m.isBlank() ? c.getClass().getSimpleName() : m, 200, false);
        if (c instanceof java.net.ConnectException || c instanceof java.nio.channels.UnresolvedAddressException
                || c instanceof java.net.http.HttpTimeoutException || c instanceof TimeoutException) {
            return SocialText.client("unreachable");
        }
        if (c instanceof javax.net.ssl.SSLException) {
            return SocialText.client("tls", detail);
        }
        if (c instanceof java.net.http.WebSocketHandshakeException) {
            return SocialText.client("not_social");
        }
        return new SocialText("", List.of(), detail);
    }

    private final class Receiver implements WebSocket.Listener {
        private final CompletableFuture<SocialText> done;
        private final StringBuilder text = new StringBuilder();

        Receiver(CompletableFuture<SocialText> done) {
            this.done = done;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            lastSeen = System.currentTimeMillis();
            text.append(data);
            if (text.length() > 4_000_000) {
                done.complete(SocialText.client("too_large"));
                webSocket.abort();
                return null;
            }
            if (last) {
                String msg = text.toString();
                text.setLength(0);
                later(() -> {
                    if (connection == done) { // not from a connection that is over
                        handle(msg);
                    }
                });
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
            lastSeen = System.currentTimeMillis();
            webSocket.request(1);
            return null; // the JDK answers with a pong
        }

        @Override
        public CompletionStage<?> onPong(WebSocket webSocket, ByteBuffer message) {
            lastSeen = System.currentTimeMillis();
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            String r = Rules.clean(reason, 200, false);
            // after the messages before it: a "rejected" must not be missed
            later(() -> done.complete(r.isEmpty() ? SocialText.client("closed") : new SocialText("", List.of(), r)));
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            later(() -> done.complete(describe(error)));
        }
    }

    // ------------------------------------------------------------------ incoming

    void handle(String raw) {
        JsonObject o;
        try {
            o = Js.object(raw);
        } catch (RuntimeException e) {
            return;
        }
        String op = Js.str(o, "op", "");
        switch (op) {
            case "challenge" -> onChallenge(o);
            case "welcome" -> onWelcome(o);
            case "rejected" -> {
                SocialText reason = SocialText.read(o, "reason");
                if (reason.isEmpty()) {
                    reason = SocialText.client("rejected");
                }
                if (Js.bool(o, "retry", false)) {
                    lost(reason);
                } else {
                    reject(reason, "rejected");
                }
            }
            case "self" -> {
                // the own rank changed
                Profile me = Profile.read(Js.obj(o, "self"));
                if (me != null) {
                    synchronized (this) {
                        self = me;
                    }
                    fire(SocialEvent.of(SocialEvent.Kind.SETTINGS));
                }
            }
            case "device.changed" -> {
                if (keysOffered) {
                    keys.ownChanged(o.get("identity"));
                }
            }
            case "identity.changed" -> {
                String uuid = Rules.uuid(Js.str(o, "uuid", null));
                if (keysOffered && uuid != null && (friend(uuid) != null || circles.values().stream().anyMatch(c -> c.member(uuid) != null))) {
                    keys.changed(uuid, o.get("identity"));
                }
            }
            case "identity.reset" -> {
                if (keysOffered) {
                    keys.reset(Js.num(o, "due", 0));
                }
            }
            case "keys.low" -> {
                if (keysOffered) {
                    keys.low(Js.num(o, "count", 0));
                }
            }
            case "mls.entry", "mls.changed", "mls.tidy" -> {
                if (keysOffered) {
                    keys.chats().pushed(o);
                }
            }
            case "typing" -> {
                String uuid = Rules.uuid(Js.str(o, "uuid", null));
                String chat = Rules.uuid(Js.str(o, "chat", null));
                Circle circle = chat == null ? null : circles.get(chat);
                if (circle != null && uuid != null && circle.member(uuid) != null) {
                    groupTyping.computeIfAbsent(chat, k -> new ConcurrentHashMap<>()).put(uuid, System.currentTimeMillis());
                } else if (chat == null && uuid != null && friend(uuid) != null) {
                    typing.put(uuid, System.currentTimeMillis());
                }
            }
            case "conv.archived" -> {
                String conv = Js.str(o, "conv", "");
                synchronized (this) {
                    if (Js.bool(o, "on", false)) {
                        archived.add(conv);
                    } else {
                        archived.remove(conv);
                    }
                }
                fire(new SocialEvent(SocialEvent.Kind.CONVERSATION, conv, null, null));
            }
            case "account" -> {
                JsonObject deletion = Js.obj(o, "deletion");
                synchronized (this) {
                    mutedUntil = Js.num(o, "mutedUntil", 0);
                    deletionDue = Js.num(deletion, "due", 0);
                }
                fire(SocialEvent.of(SocialEvent.Kind.SETTINGS));
            }
            case "friends" -> {
                List<Friend> list = Js.list(o, "friends", Friend::read);
                synchronized (this) {
                    friends.clear();
                    for (Friend f : list) {
                        friends.put(f.profile.uuid, f);
                    }
                    friendList = null;
                }
                fire(SocialEvent.of(SocialEvent.Kind.FRIENDS));
            }
            case "requests" -> {
                List<FriendRequest> list = Js.list(o, "requests", FriendRequest::read);
                synchronized (this) {
                    requests = List.copyOf(list);
                }
                fire(SocialEvent.of(SocialEvent.Kind.REQUESTS));
            }
            case "presence" -> {
                String uuid = Rules.uuid(Js.str(o, "uuid", null));
                synchronized (this) {
                    Friend f = uuid == null ? null : friends.get(uuid);
                    if (f == null) {
                        return;
                    }
                    friends.put(uuid, f.withPush(o));
                    friendList = null;
                }
                fire(SocialEvent.of(SocialEvent.Kind.FRIENDS));
            }
            case "privacy" -> {
                Privacy p = Privacy.read(o);
                synchronized (this) {
                    privacy = p;
                }
                fire(SocialEvent.of(SocialEvent.Kind.PRIVACY));
            }
            case "profile" -> {
                ProfileInfo p = ProfileInfo.read(Js.obj(o, "profile"));
                synchronized (this) {
                    profile = p;
                }
                fire(SocialEvent.of(SocialEvent.Kind.PROFILE));
            }
            case "discover" -> {
                Discover d = Discover.read(o);
                synchronized (this) {
                    discover = d;
                }
                fire(SocialEvent.of(SocialEvent.Kind.DISCOVER));
            }
            case "notices" -> {
                List<Notice> list = Notice.list(o);
                synchronized (this) {
                    notices = list;
                }
                fire(SocialEvent.of(SocialEvent.Kind.NOTICES));
            }
            case "friend.meta" -> {
                synchronized (this) {
                    metas = metas.with(o);
                }
                fire(SocialEvent.of(SocialEvent.Kind.META));
            }
            case "group" -> {
                JsonObject group = Js.obj(o, "group");
                if (Js.bool(group, "encrypted", false)) {
                    Circle c = Circle.read(group);
                    if (c != null) {
                        circle(c.id(), c);
                        fire(SocialEvent.of(SocialEvent.Kind.GROUPS));
                        toChats(o);
                    }
                    return;
                }
                Group g = Group.read(group);
                if (g != null) {
                    synchronized (this) {
                        groups.put(g.id, g);
                        groupList = null;
                    }
                    fire(SocialEvent.of(SocialEvent.Kind.GROUPS));
                }
            }
            case "group.removed" -> {
                String id = Js.str(o, "id", "");
                Circle circle = circle(id, null);
                if (circle != null) {
                    synchronized (this) {
                        convs.remove(circle.conv());
                    }
                    groupTyping.remove(id);
                    String name = keys == null ? null : keys.chats().groupName(id);
                    String why = Js.str(o, "why", "");
                    if (name != null && why.equals("kicked")) {
                        fire(new SocialEvent(SocialEvent.Kind.NOTICE, null, null, SocialText.client("group_kicked", name)));
                    } else if (name != null && why.equals("deleted") && !circle.owner().equals(self().uuid)) {
                        fire(new SocialEvent(SocialEvent.Kind.NOTICE, null, null, SocialText.client("group_deleted", name)));
                    }
                    fire(SocialEvent.of(SocialEvent.Kind.GROUPS));
                    toChats(o);
                    return;
                }
                synchronized (this) {
                    groups.remove(id);
                    groupList = null;
                    String conv = Conv.group(id);
                    convs.remove(conv);
                    messages.remove(conv);
                    historyComplete.remove(conv);
                    historyLoading.remove(conv);
                    historyRetry.remove(conv);
                    pending.values().removeIf(p -> p.conv.equals(conv));
                }
                fire(SocialEvent.of(SocialEvent.Kind.GROUPS));
            }
            case "group.invite" -> {
                GroupInvite invite = GroupInvite.read(Js.obj(o, "invite"));
                if (invite != null) {
                    invites(invite.id(), invite);
                }
            }
            case "group.invite.gone" -> invites(Js.str(o, "id", ""), null);
            case "conv" -> {
                ConversationInfo c = ConversationInfo.read(Js.obj(o, "info"));
                if (c != null) {
                    synchronized (this) {
                        convs.put(c.conv, c);
                        groupList = null;
                    }
                    fire(new SocialEvent(SocialEvent.Kind.CONVERSATION, c.conv, null, null));
                }
            }
            case "party" -> {
                Party p = Party.read(Js.obj(o, "party"));
                synchronized (this) {
                    party = p;
                }
                fire(SocialEvent.of(SocialEvent.Kind.PARTY));
            }
            case "party.invites" -> {
                List<PartyInvite> list = Js.list(o, "invites", PartyInvite::read);
                synchronized (this) {
                    partyInvites = List.copyOf(list);
                }
                fire(SocialEvent.of(SocialEvent.Kind.PARTY));
            }
            case "worlds" -> {
                synchronized (this) {
                    worlds.clear();
                    for (JsonObject w : Js.list(o, "worlds", x -> x)) {
                        world(Js.str(w, "uuid", null), FriendWorld.read(Js.obj(w, "world")));
                    }
                }
                fire(SocialEvent.of(SocialEvent.Kind.WORLDS));
            }
            case "world" -> {
                synchronized (this) {
                    world(Js.str(o, "uuid", null), FriendWorld.read(Js.obj(o, "world")));
                }
                fire(SocialEvent.of(SocialEvent.Kind.WORLDS));
            }
            case "world.mine" -> {
                SharedWorld w = SharedWorld.read(Js.obj(o, "world"));
                synchronized (this) {
                    sharedWorld = w;
                    if (w == null) {
                        openedWorld = null; // ended, for example because another game shares one now
                    }
                }
                fire(SocialEvent.of(SocialEvent.Kind.WORLDS));
            }
            case "world.guest" -> {
                WorldListener l = worldListener;
                Profile guest = Profile.read(Js.obj(o, "guest"));
                String ticket = Js.str(o, "ticket", "");
                if (l != null && guest != null && !ticket.isEmpty()) {
                    l.guest(guest, ticket);
                }
            }
            case "world.invited" -> {
                WorldListener l = worldListener;
                String uuid = Rules.uuid(Js.str(o, "uuid", null));
                FriendWorld w = FriendWorld.read(Js.obj(o, "world"));
                if (l != null && uuid != null && w != null && friend(uuid) != null) {
                    l.invited(uuid, w);
                }
            }
            case "cosmetics" -> {
                CosmeticsListener l = cosmeticsListener;
                String u = Rules.uuid(Js.str(o, "uuid", null));
                if (l != null && u != null) {
                    l.loadout(u, Rules.cosmetics(o.get("loadout")));
                }
            }
            case "recognized" -> {
                String u = Rules.uuid(Js.str(o, "uuid", null));
                if (u != null) {
                    synchronized (this) {
                        mark(u, Js.bool(o, "lumora", false), Js.str(o, "rank", null));
                    }
                }
            }
            case "emote" -> {
                CosmeticsListener l = cosmeticsListener;
                String u = Rules.uuid(Js.str(o, "uuid", null));
                String id = Js.str(o, "id", "");
                if (l != null && u != null && (id.isEmpty() || Rules.cosmeticId(id) != null)) {
                    l.emote(u, id);
                }
            }
            case "msg" -> onMessage(o);
            case "msg.update" -> onMessageUpdate(o);
            case "settings" -> {
                synchronized (this) {
                    applySettings(Js.obj(o, "settings"), Js.list(o, "blocked", Profile::read));
                }
                fire(SocialEvent.of(SocialEvent.Kind.SETTINGS));
            }
            case "history" -> onHistory(o);
            case "notice" -> fire(new SocialEvent(SocialEvent.Kind.NOTICE, null, null, SocialText.read(o, "text")));
            case "ok", "error" -> {
                CompletableFuture<JsonObject> call = calls.remove(Js.num(o, "rid", -1));
                if (op.equals("ok")) {
                    if (call != null) {
                        call.complete(o);
                    }
                    return;
                }
                SocialText error = SocialText.read(o, "message");
                if (error.isEmpty()) {
                    error = SocialText.client("error");
                }
                if (call == null) {
                    fire(new SocialEvent(SocialEvent.Kind.ERROR, null, null, error));
                } else {
                    call.completeExceptionally(new SocialException(error, Js.num(o, "retryAfter", 0)));
                }
            }
            default -> {
                // unknown op from a newer server: ignore
            }
        }
    }

    /** What is there now of a friend's world; null if nothing. Guarded by this. */
    private void world(String uuid, FriendWorld w) {
        String u = Rules.uuid(uuid);
        if (u == null) {
            return;
        }
        if (w == null) {
            worlds.remove(u);
        } else {
            worlds.put(u, w);
        }
    }

    private void toChats(JsonObject message) {
        if (keysOffered) {
            keys.chats().pushed(message);
        }
    }

    /** Replaces an encrypted group, or removes it with null; gives back the one before. */
    private synchronized Circle circle(String id, Circle now) {
        Map<String, Circle> next = new LinkedHashMap<>(circles);
        Circle before = now == null ? next.remove(id) : next.put(id, now);
        circles = java.util.Collections.unmodifiableMap(next);
        return before;
    }

    private void invites(String id, GroupInvite now) {
        synchronized (this) {
            List<GroupInvite> next = new ArrayList<>(groupInvites);
            next.removeIf(i -> i.id().equals(id));
            if (now != null) {
                next.add(now);
            }
            groupInvites = List.copyOf(next);
        }
        fire(SocialEvent.of(SocialEvent.Kind.GROUPS));
    }

    private void onChallenge(JsonObject o) {
        String serverId = Js.str(o, "serverId", "");
        if (!Rules.isLoginId(serverId)) { // could sign this account in on somebody else's Minecraft server
            lost(SocialText.client("unsafe_login"));
            return;
        }
        if (!Js.bool(o, "dev", false)) {
            CompletableFuture<SocialText> mine = connection;
            SocialText failed = null;
            boolean temporary = true;
            try {
                identity.join(serverId);
            } catch (MojangSession.SessionException e) {
                failed = e.text;
                temporary = e.temporary;
            } catch (IOException e) {
                failed = SocialText.client("mojang_unreachable");
            }
            if (connection != mine) {
                return; // the connection ended while Mojang was asked: the join belongs to no login any more
            }
            if (failed != null) {
                if (temporary) {
                    lost(failed);
                } else {
                    reject(failed, "no session");
                }
                return;
            }
        }
        sendRaw(Js.op("login").toString());
    }

    private void onWelcome(JsonObject o) {
        Profile me = Profile.read(Js.obj(o, "self"));
        List<Friend> fl = Js.list(o, "friends", Friend::read);
        List<FriendRequest> rl = Js.list(o, "requests", FriendRequest::read);
        List<Group> gl = Js.list(o, "groups", Group::read);
        Map<String, Circle> encrypted = new LinkedHashMap<>();
        Js.list(o, "encryptedGroups", Circle::read).forEach(c -> encrypted.put(c.id(), c));
        List<ConversationInfo> cl = Js.list(o, "conversations", ConversationInfo::read);
        Party pa = Party.read(Js.obj(o, "party"));
        List<PartyInvite> pi = Js.list(o, "partyInvites", PartyInvite::read);
        JsonObject settingsJson = Js.obj(o, "settings");
        List<Profile> bl = Js.list(o, "blocked", Profile::read);
        List<Pending> resend;
        String focus;
        Map<String, String[]> ownStatuses;
        String ownCosmetics;
        String ownWorld = null;
        synchronized (this) {
            self = me;
            logins++;
            friendList = null;
            groupList = null;
            friends.clear();
            for (Friend f : fl) {
                friends.put(f.profile.uuid, f);
            }
            requests = List.copyOf(rl);
            party = pa;
            partyInvites = List.copyOf(pi);
            applySettings(settingsJson, bl);
            limits = Limits.read(Js.obj(o, "limits"));
            // told right after this; an older server knows neither
            mutedUntil = 0;
            deletionDue = 0;
            serverCaps = Rules.caps(o.get("caps"));
            privacy = null;
            metas = FriendMetas.EMPTY;
            profile = null;
            notices = List.of();
            discover = null;
            worlds.clear();
            if (!serverCaps.contains("worlds")) {
                sharedWorld = null;
            } else if (openedWorld != null) { // with its ID: the guests are still in it after a short break
                ownWorld = openedWorld(sharedWorld).toString();
            }
            groups.clear();
            for (Group g : gl) {
                groups.put(g.id, g);
            }
            circles = java.util.Collections.unmodifiableMap(encrypted);
            groupInvites = List.copyOf(Js.list(o, "groupInvites", GroupInvite::read));
            convs.clear();
            for (ConversationInfo c : cl) {
                convs.put(c.conv, c);
            }
            lumoraPlayers.clear();
            typing.clear();
            groupTyping.clear();
            archived.clear();
            com.google.gson.JsonElement put = o.get("archived");
            if (put != null && put.isJsonArray()) {
                for (com.google.gson.JsonElement e : put.getAsJsonArray()) {
                    if (e.isJsonPrimitive()) {
                        archived.add(e.getAsString());
                    }
                }
            }
            // history may have changed while offline: reloaded when a conversation is shown
            messages.clear();
            historyComplete.clear();
            historyLoading.clear();
            historyRetry.clear();
            resend = new ArrayList<>(pending.values());
            focus = focused;
            ownStatuses = new LinkedHashMap<>(statuses);
            ownCosmetics = cosmetics == null ? null : cosmeticsOp(cosmetics, cosmeticsScope).toString();
        }
        setStatus(Status.ONLINE, SocialText.NONE);
        synchronized (this) { // together with setPresence and setAfk: a change while logging in is not lost
            sendRaw(Js.op("presence").put("presence", presence.json()).toString());
            if (afk && serverCaps.contains("status")) {
                sendRaw(Js.op("presence.afk").put("afk", true).toString());
            }
        }
        ownStatuses.forEach((key, st) -> sendRaw(statusOp(key, st[0], st[1]).toString()));
        if (ownCosmetics != null) {
            sendRaw(ownCosmetics);
        }
        if (ownWorld != null) {
            sendRaw(ownWorld);
        }
        for (Pending m : resend) {
            sendPending(m);
        }
        fire(SocialEvent.of(SocialEvent.Kind.FRIENDS));
        fire(SocialEvent.of(SocialEvent.Kind.REQUESTS));
        fire(SocialEvent.of(SocialEvent.Kind.GROUPS));
        fire(SocialEvent.of(SocialEvent.Kind.SETTINGS));
        fire(SocialEvent.of(SocialEvent.Kind.PARTY));
        if (keysOffered) {
            keys.connected(can(DeviceKeys.CAP) ? Js.obj(o, "e2ee") : null, self().uuid, fl.stream().map(f -> f.profile.uuid).toList(),
                    can(Chats.CAP));
        }
        if (focus != null) {
            loadHistory(focus);
        }
    }

    private void onMessage(JsonObject o) {
        ChatMessage m = ChatMessage.read(Js.obj(o, "message"));
        if (m == null) {
            return;
        }
        String nonce = Js.str(o, "nonce", null);
        boolean own;
        boolean focus;
        synchronized (this) {
            own = self != null && m.sender.equals(self.uuid);
            if (nonce != null) {
                pending.remove(nonce);
            }
            List<ChatMessage> list = messages.get(m.conv);
            if (list != null && list.stream().noneMatch(x -> x.id == m.id)) {
                list.add(m);
                list.sort(Comparator.comparingLong(x -> x.id));
            }
            focus = m.conv.equals(focused);
        }
        fire(new SocialEvent(SocialEvent.Kind.CONVERSATION, m.conv, m, null));
        if (!own) {
            if (focus) {
                markRead(m.conv);
            }
            fire(new SocialEvent(SocialEvent.Kind.MESSAGE, m.conv, m, null));
        }
    }

    private void applySettings(JsonObject st, List<Profile> bl) {
        if (st != null) {
            requestPolicy = switch (Js.str(st, "requestPolicy", "everyone")) {
                case "friends_of_friends" -> "friends_of_friends";
                case "nobody" -> "nobody";
                default -> "everyone";
            };
            presenceMode = switch (Js.str(st, "presenceMode", "online")) {
                case "busy" -> "busy";
                case "away" -> "away";
                case "invisible" -> "invisible";
                default -> "online";
            };
            showBadge = Js.bool(st, "showBadge", true);
            ownStatusText = StatusText.read(Js.obj(st, "statusText"));
        }
        blocked = bl == null ? List.of() : List.copyOf(bl);
    }

    /** An edited or deleted message replaces the copy in the loaded history. */
    private void onMessageUpdate(JsonObject o) {
        ChatMessage m = ChatMessage.read(Js.obj(o, "message"));
        if (m == null) {
            return;
        }
        synchronized (this) {
            List<ChatMessage> list = messages.get(m.conv);
            if (list != null) {
                list.replaceAll(x -> x.id == m.id ? m : x);
            }
        }
        fire(new SocialEvent(SocialEvent.Kind.CONVERSATION, m.conv, m, null));
    }

    private void onHistory(JsonObject o) {
        String conv = Js.str(o, "conv", "");
        List<ChatMessage> got = Js.list(o, "messages", ChatMessage::read);
        boolean complete = Js.bool(o, "complete", false);
        synchronized (this) {
            historyLoading.remove(conv);
            historyRetry.remove(conv);
            List<ChatMessage> list = messages.computeIfAbsent(conv, k -> new ArrayList<>());
            Set<Long> have = new HashSet<>();
            for (ChatMessage m : list) {
                have.add(m.id);
            }
            for (ChatMessage m : got) {
                if (m.conv.equals(conv) && have.add(m.id)) {
                    list.add(m);
                }
            }
            list.sort(Comparator.comparingLong(x -> x.id));
            if (complete) {
                historyComplete.add(conv);
            }
        }
        fire(new SocialEvent(SocialEvent.Kind.HISTORY, conv, null, null));
        String focus;
        synchronized (this) {
            focus = focused;
        }
        if (conv.equals(focus)) {
            markRead(conv);
        }
    }

    // ------------------------------------------------------------------ outgoing

    private void sendRaw(String text) {
        synchronized (this) {
            sendChain = sendChain.thenCompose(w -> w == null ? CompletableFuture.completedFuture(null) : w.sendText(text, true))
                    .exceptionally(e -> null);
        }
    }

    private CompletableFuture<JsonObject> call(Js.Obj body) {
        if (ws == null || status() != Status.ONLINE) {
            return CompletableFuture.failedFuture(new SocialException(SocialText.client("not_connected")));
        }
        long rid = rids.incrementAndGet();
        CompletableFuture<JsonObject> f = new CompletableFuture<>();
        calls.put(rid, f);
        sendRaw(body.put("rid", rid).toString());
        return f.orTimeout(15, TimeUnit.SECONDS).whenComplete((r, e) -> calls.remove(rid));
    }

    private CompletableFuture<Void> action(Js.Obj body) {
        return call(body).thenApply(r -> null);
    }

    private void failCalls(SocialText reason) {
        for (Long rid : new ArrayList<>(calls.keySet())) {
            CompletableFuture<JsonObject> f = calls.remove(rid);
            if (f != null) {
                f.completeExceptionally(new SocialException(reason));
            }
        }
    }

    /** Shown to friends; sent now if connected, else after the next login. */
    public void setPresence(Presence p) {
        synchronized (this) {
            if (p.equals(presence)) {
                return;
            }
            presence = p;
            if (status == Status.ONLINE) {
                sendRaw(Js.op("presence").put("presence", p.json()).toString());
            }
        }
    }

    /** Tells that nobody has touched the game for a while, or that somebody does again. */
    public void setAfk(boolean away) {
        synchronized (this) {
            if (afk == away) {
                return;
            }
            afk = away;
            if (status != Status.ONLINE || !serverCaps.contains("status")) {
                return; // told after the login
            }
            sendRaw(Js.op("presence.afk").put("afk", away).toString()); // in the order of the changes
        }
    }

    /** What you write about yourself; empty text and emoji clear it. {@code until} in epoch milliseconds, 0 = stays. */
    public CompletableFuture<Void> setStatusText(String text, String emoji, long until) {
        return action(Js.op("status.text.set").put("text", Rules.clean(text, Rules.STATUS_TEXT_MAX, false))
                .put("emoji", Rules.emoji(emoji)).put("until", until));
    }

    public CompletableFuture<Void> setPrivacy(Privacy.Key key, Privacy.Level level) {
        return action(Js.op("privacy.set").put("key", key.id).put("level", level.id));
    }

    /** A rule for one player that counts before the level; null removes it. */
    public CompletableFuture<Void> setPrivacyException(String uuid, Privacy.Key key, Boolean allow) {
        return action(Js.op("privacy.exception").put("uuid", uuid).put("key", key.id)
                .put("allow", allow == null ? com.google.gson.JsonNull.INSTANCE : new com.google.gson.JsonPrimitive(allow)));
    }

    /** The whole profile at once; whether time is counted is a decision of its own ({@link #countTime}). */
    public CompletableFuture<Void> saveProfile(ProfileInfo p) {
        return action(Js.op("profile.set").putAll(p.json()));
    }

    /** Whether the server counts the time in worlds; switching it off deletes what there is. */
    public CompletableFuture<Void> countTime(boolean on) {
        return action(Js.op("profile.count").put("on", on));
    }

    /** @param ids null for all */
    public CompletableFuture<Void> readNotices(List<Long> ids) {
        return notices("notify.read", ids);
    }

    /** @param ids null for all */
    public CompletableFuture<Void> deleteNotices(List<Long> ids) {
        return notices("notify.delete", ids);
    }

    private CompletableFuture<Void> notices(String op, List<Long> ids) {
        return action(ids == null ? Js.op(op).put("all", true) : Js.op(op).put("ids", Js.array(ids, com.google.gson.JsonPrimitive::new)));
    }

    /** By the full name, the uuid or a link to the profile; completes with null if there is nobody who may be found. */
    public CompletableFuture<Profile> findPlayer(String asked) {
        return call(Js.op("player.find").put("q", asked.strip())).thenApply(r -> Profile.read(Js.obj(r, "player")));
    }

    /** Players who want to be discovered, those you have most in common with first. */
    public CompletableFuture<List<Suggestion>> suggestions() {
        return call(Js.op("discover.list")).thenApply(r -> List.copyOf(Js.list(r, "players", Suggestion::read)));
    }

    /** Does not suggest the player any more. */
    public CompletableFuture<Void> hideSuggestion(String uuid) {
        return action(Js.op("discover.hide").put("uuid", uuid));
    }

    public CompletableFuture<Void> showSuggestionsAgain() {
        return action(Js.op("discover.unhide"));
    }

    /** Activities others are told about; those of a kind that is switched off are deleted. */
    public CompletableFuture<Void> shareActivities(Set<Activity.Kind> kinds) {
        return action(Js.op("discover.set").put("feed", Js.array(Discover.ids(kinds), Js::prim)));
    }

    public CompletableFuture<Void> showLevels(boolean on) {
        return action(Js.op("discover.set").put("levels", on));
    }

    /** Whether servers visited together with friends are kept; switching it off deletes them. */
    public CompletableFuture<Void> keepSharedServers(boolean on) {
        return action(Js.op("discover.set").put("history", on));
    }

    public CompletableFuture<Void> follow(String uuid, boolean on) {
        return action(Js.op(on ? "follow.add" : "follow.remove").put("uuid", uuid));
    }

    /** The player does not follow you any more. */
    public CompletableFuture<Void> dropFollower(String uuid) {
        return action(Js.op("follow.drop").put("uuid", uuid));
    }

    /** @param more whether there are older ones */
    public record Feed(List<Activity> list, boolean more) {
    }

    /** Activities of friends, followed players and your own, newest first; {@code before} 0 for the newest. */
    public CompletableFuture<Feed> activities(long before) {
        return call(Js.op("feed.list").put("before", before))
                .thenApply(r -> new Feed(List.copyOf(Js.list(r, "list", Activity::read)), Js.bool(r, "more", false)));
    }

    /** An activity of your own. */
    public CompletableFuture<Void> deleteActivity(long at) {
        return action(Js.op("feed.delete").put("at", at));
    }

    /** All levels as at the beginning, no rules for single players. */
    public CompletableFuture<Void> resetPrivacy() {
        return action(Js.op("privacy.reset"));
    }

    /** Sorts a friend; only the server's answer ({@link SocialEvent.Kind#META}) changes {@link #metas()}. */
    public CompletableFuture<Void> saveMeta(String uuid, FriendMeta meta) {
        JsonObject m = metas().of(uuid).changes(meta);
        if (m.entrySet().isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        m.addProperty("uuid", uuid);
        return action(Js.op("friend.meta").putAll(m));
    }

    /** Spreads the positions of all friends anew in this order. */
    public CompletableFuture<Void> orderFriends(List<String> uuids) {
        return action(Js.op("friend.order").put("uuids", Js.array(uuids, Js::prim)));
    }

    /** Creates a folder ({@code id} 0) or changes one; completes with its id. */
    public CompletableFuture<Integer> saveFolder(int id, int position, int color, String icon) {
        Js.Obj o = Js.op("friend.folder.save").put("position", Rules.position(position)).put("color", Rules.markColor(color))
                .put("icon", Rules.icon(icon));
        if (id != 0) {
            o.put("id", id);
        }
        return call(o).thenApply(r -> Folder.id(Js.num(r, "id", id)));
    }

    public CompletableFuture<Void> deleteFolder(int id) {
        return action(Js.op("friend.folder.delete").put("id", id));
    }

    /** Reports a player to the Lumora team ({@code reason} of {@link Rules#REPORT_REASONS}); completes with the number. */
    public CompletableFuture<Long> report(String uuid, String reason, String text) {
        return call(Js.op("report").put("uuid", uuid).put("reason", reason).put("text", Rules.clean(text, Rules.REPORT_TEXT_MAX, true)))
                .thenApply(r -> Js.num(r, "id", 0));
    }

    /**
     * Reports a player together with messages of an encrypted chat, his and own ones. This is the only way the server ever learns what they say,
     * so the player has to have chosen them and seen this text. The server can check that they were written like this.
     */
    public CompletableFuture<Long> report(String uuid, String reason, String text, List<Chats.Line> messages) {
        List<Chats.Line> said = messages.stream().filter(m -> (m.mine() || (m.group() ? m.sender() : m.uuid()).equals(uuid))
                && m.kind() == Chats.Kind.TEXT).limit(REPORT_MESSAGES_MAX).toList();
        if (said.isEmpty()) {
            return report(uuid, reason, text);
        }
        Chats.Line first = said.get(0);
        return chats().evidence(first.uuid(), said.stream().map(Chats.Line::id).toList()).thenCompose(proof -> {
            Js.Obj o = Js.op("report").put("uuid", uuid).put("reason", reason).put("text", Rules.clean(text, Rules.REPORT_TEXT_MAX, true))
                    .put("messages", proof);
            return call(first.group() ? o.put("chat", first.uuid()) : o);
        }).thenApply(r -> Js.num(r, "id", 0));
    }

    /** Puts a conversation away or brings it back; on all devices of the player. */
    public CompletableFuture<Void> archive(String conv, boolean on) {
        return action(Js.op("conv.archive").put("conv", conv).put("on", on));
    }

    public synchronized boolean archived(String conv) {
        return archived.contains(conv);
    }

    /** The player changed the text for {@code uuid}, a friend or an encrypted group; may be called with every key. */
    public void typing(String uuid) {
        long now = System.currentTimeMillis();
        boolean group = circles.containsKey(uuid);
        synchronized (this) {
            // to a group the server passes it on only if the player is not invisible
            if (status != Status.ONLINE || !serverCaps.contains(Chats.CAP) || !group && !showsOnline(uuid)
                    || uuid.equals(typingTo) && now - typingAt < TYPING_EVERY_MS) {
                return;
            }
            typingTo = uuid;
            typingAt = now;
        }
        sendRaw(Js.op("typing").put(group ? "chat" : "uuid", uuid).toString());
    }

    /** Who is writing in an encrypted group right now; cheap enough for every frame. */
    public List<String> typingIn(String group) {
        Map<String, Long> t = groupTyping.get(group);
        if (t == null || t.isEmpty()) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        List<String> l = new ArrayList<>(2);
        t.forEach((uuid, at) -> {
            if (now - at < TYPING_SHOWN_MS) {
                l.add(uuid);
            } else {
                t.remove(uuid, at);
            }
        });
        return l;
    }

    /** Whether {@code uuid} is writing to this player right now; cheap enough for every frame. */
    public boolean isTyping(String uuid) {
        Long at = typing.get(uuid);
        return at != null && System.currentTimeMillis() - at < TYPING_SHOWN_MS;
    }

    public CompletableFuture<Void> addFriend(String name) {
        String n = name == null ? "" : name.strip();
        if (!Rules.validName(n)) {
            return CompletableFuture.failedFuture(new SocialException(SocialText.client("invalid_name")));
        }
        return action(Js.op("friend.request").put("name", n));
    }

    public CompletableFuture<Void> acceptFriend(String uuid) {
        return action(Js.op("friend.accept").put("uuid", uuid));
    }

    /** Declines an incoming or withdraws an outgoing request. */
    public CompletableFuture<Void> declineFriend(String uuid) {
        return action(Js.op("friend.decline").put("uuid", uuid));
    }

    public CompletableFuture<Void> removeFriend(String uuid) {
        return action(Js.op("friend.remove").put("uuid", uuid));
    }

    /**
     * Blocks a player: ends a friendship and open requests in both directions; the player can no longer send you
     * requests, invitations, cosmetics or emotes. The block is private (they see "accepts no requests").
     */
    public CompletableFuture<Void> block(String uuid) {
        return action(Js.op("block").put("uuid", uuid));
    }

    public CompletableFuture<Void> unblock(String uuid) {
        return action(Js.op("unblock").put("uuid", uuid));
    }

    /** Who may send you friend requests: "everyone", "friends_of_friends" or "nobody". */
    public CompletableFuture<Void> setRequestPolicy(String policy) {
        return action(Js.op("settings.set").put("requestPolicy", policy));
    }

    /** Your status for others: "online", "busy", "away" or "invisible" (others then see you offline). */
    public CompletableFuture<Void> setPresenceMode(String mode) {
        return action(Js.op("settings.set").put("presenceMode", mode));
    }

    /** Whether other Lumora players see the Lumora badge at your name. */
    public CompletableFuture<Void> setShowBadge(boolean show) {
        return action(Js.op("settings.set").put("showBadge", show));
    }

    /** Changes the text of one of your messages (everybody in the conversation sees "bearbeitet"). */
    public CompletableFuture<Void> editMessage(String conv, long id, String text) {
        String t = Rules.clean(text, limits().message, true);
        if (t.isEmpty()) {
            return CompletableFuture.failedFuture(new SocialException(SocialText.client("empty_message")));
        }
        return action(Js.op("msg.edit").put("conv", conv).put("id", id).put("text", t));
    }

    /** Deletes one of your messages for everybody (its place stays as "gelöscht"). */
    public CompletableFuture<Void> deleteMessage(String conv, long id) {
        return action(Js.op("msg.delete").put("conv", conv).put("id", id));
    }

    /** Searches your conversations (or only {@code conv} if not null), newest first, at most 50 hits. */
    public CompletableFuture<List<ChatMessage>> searchMessages(String query, String conv) {
        Js.Obj body = Js.op("msg.search").put("q", query == null ? "" : query);
        if (conv != null) {
            body.put("conv", conv);
        }
        return call(body).thenApply(r -> Js.list(r, "messages", ChatMessage::read));
    }

    /** Invites a player (UUID) into your party; starts a party if you have none. Only the leader invites. */
    public CompletableFuture<Void> inviteToParty(String uuid) {
        return action(Js.op("party.invite").put("uuid", uuid));
    }

    public CompletableFuture<Void> acceptParty(String partyId) {
        return action(Js.op("party.accept").put("id", partyId));
    }

    public CompletableFuture<Void> declineParty(String partyId) {
        return action(Js.op("party.decline").put("id", partyId));
    }

    public CompletableFuture<Void> leaveParty() {
        return action(Js.op("party.leave"));
    }

    /** Removes a member or withdraws an invitation (leader only). */
    public CompletableFuture<Void> kickFromParty(String uuid) {
        return action(Js.op("party.kick").put("uuid", uuid));
    }

    // ------------------------------------------------------------------ worlds

    public void setWorldListener(WorldListener l) {
        worldListener = l;
    }

    /** The worlds of friends this player can join now, by the UUID of the friend. */
    public synchronized Map<String, FriendWorld> worlds() {
        return new LinkedHashMap<>(worlds);
    }

    /** The world of this friend, or null if there is none to join. */
    public synchronized FriendWorld world(String uuid) {
        return worlds.get(uuid);
    }

    /** The own world while it is shared, or null. */
    public synchronized SharedWorld sharedWorld() {
        return sharedWorld;
    }

    /** Whether the own world is shared, or is to be as soon as there is a connection again. */
    public synchronized boolean sharesWorld() {
        return openedWorld != null;
    }

    /**
     * Shares the own world, or changes how it is shared. It stays shared over a lost connection until {@link #closeWorld}.
     *
     * @param name    empty if friends are not to see it
     * @param friends whether every friend may join, otherwise only invited ones
     */
    public CompletableFuture<Void> openWorld(String version, String name, boolean friends, int max) {
        JsonObject wanted = Js.obj().put("version", version).put("name", name).put("friends", friends).put("max", max).json();
        JsonObject before;
        Js.Obj body;
        synchronized (this) {
            before = openedWorld;
            openedWorld = wanted;
            body = openedWorld(sharedWorld);
        }
        return action(body).whenComplete((r, e) -> {
            synchronized (this) {
                if (e != null && openedWorld == wanted) {
                    openedWorld = before;
                }
            }
        });
    }

    /** Guarded by this. */
    private Js.Obj openedWorld(SharedWorld now) {
        Js.Obj o = Js.op("world.open").putAll(openedWorld);
        return now == null ? o : o.put("id", now.id());
    }

    /** Nobody can join any more, and the tunnels of all guests end. */
    public void closeWorld() {
        boolean was;
        synchronized (this) {
            was = openedWorld != null || sharedWorld != null;
            openedWorld = null;
            sharedWorld = null;
        }
        if (was) {
            sendRaw(Js.op("world.close").toString());
            fire(SocialEvent.of(SocialEvent.Kind.WORLDS));
        }
    }

    public CompletableFuture<Void> inviteToWorld(String uuid) {
        return action(Js.op("world.invite").put("uuid", uuid));
    }

    /** Sends a guest away or takes an invitation back. */
    public CompletableFuture<Void> kickFromWorld(String uuid) {
        return action(Js.op("world.kick").put("uuid", uuid));
    }

    /** Asks to join the world of a friend; gives back the ticket for {@link #guestTunnel}. */
    public CompletableFuture<String> joinWorld(String uuid, String version) {
        return call(Js.op("world.join").put("uuid", uuid).put("version", version)).thenApply(r -> Js.str(r, "ticket", ""));
    }

    public WorldTunnel guestTunnel(String ticket, java.util.function.IntConsumer ended) throws IOException {
        return WorldTunnel.guest(http, WorldTunnel.address(uri), ticket, ended);
    }

    /** @param port where the own world is open on this computer */
    public WorldTunnel hostTunnel(String ticket, int port, java.util.function.IntConsumer ended) {
        return WorldTunnel.host(http, WorldTunnel.address(uri), ticket, port, ended);
    }

    /**
     * A short status line under {@code key} (an addon id) that other Lumora players see at this player's name, e.g. the
     * song: {@code scope} "all", "friends" or "none"; empty text or "none" clears it. Sent now if connected and again
     * after every login; the server forgets it when the connection ends.
     */
    public void setSharedStatus(String key, String text, String scope) {
        String k = Rules.statusKey(key);
        if (k == null) {
            throw new IllegalArgumentException("status key: " + key);
        }
        String t = Rules.clean(text, Rules.STATUS_MAX, false);
        String s = Rules.statusScope(scope);
        boolean clear = t.isEmpty() || s.equals("none");
        synchronized (this) {
            String[] old = statuses.get(k);
            if (clear ? old == null : old != null && old[0].equals(t) && old[1].equals(s)) {
                return;
            }
            if (clear) {
                statuses.remove(k);
            } else {
                statuses.put(k, new String[]{t, s});
            }
        }
        if (status() == Status.ONLINE) {
            sendRaw(statusOp(k, clear ? "" : t, s).toString());
        }
    }

    // --- cosmetics and emotes (game sessions)

    /** Pushes from the server about the cosmetics and emotes of watched players (called on the WebSocket thread). */
    public interface CosmeticsListener {
        /** The loadout {@code uuid} now shows to this player (empty: none or not visible). */
        void loadout(String uuid, com.google.gson.JsonArray loadout);

        /** {@code uuid} started the emote {@code id} near this player; an empty id stops it. */
        void emote(String uuid, String id);
    }

    public void setCosmeticsListener(CosmeticsListener listener) {
        this.cosmeticsListener = listener;
    }

    /**
     * The cosmetics this player wears ({@link Rules#cosmetics} cleans them) and who sees them ({@code scope} "all",
     * "friends" or "none"). Sent now if connected and again after every login; the server forgets it with the
     * connection. Unchanged values send nothing.
     */
    public void setCosmetics(com.google.gson.JsonArray loadout, String scope) {
        com.google.gson.JsonArray l = Rules.cosmetics(loadout);
        String s = Rules.statusScope(scope);
        String msg;
        synchronized (this) {
            com.google.gson.JsonArray next = l.size() == 0 ? null : l;
            if (java.util.Objects.equals(next, cosmetics) && s.equals(cosmeticsScope)) {
                return;
            }
            cosmetics = next;
            cosmeticsScope = s;
            msg = cosmeticsOp(next == null ? new com.google.gson.JsonArray() : next, s).toString();
        }
        if (status() == Status.ONLINE) {
            sendRaw(msg);
        }
    }

    private static Js.Obj cosmeticsOp(com.google.gson.JsonArray loadout, String scope) {
        return Js.op("cosmetics.set").put("loadout", loadout).put("scope", scope);
    }

    /**
     * The players near this one in the game (UUIDs, at most {@link Rules#COSMETICS_WATCH_MAX}): completes with the
     * loadouts this player may see; later changes arrive through the {@link CosmeticsListener}. Replaces the previous
     * list, so send it only when the players around change.
     */
    public CompletableFuture<Map<String, com.google.gson.JsonArray>> watchCosmetics(java.util.Collection<String> uuids) {
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        uuids.stream().map(Rules::uuid).filter(java.util.Objects::nonNull).distinct().limit(Rules.COSMETICS_WATCH_MAX)
                .forEach(u -> a.add(Js.prim(u)));
        return call(Js.op("cosmetics.watch").put("uuids", a)).thenApply(r -> {
            markLumora(a, r);
            Map<String, com.google.gson.JsonArray> m = new HashMap<>();
            JsonObject found = Js.obj(r, "loadouts");
            if (found != null) {
                for (Map.Entry<String, com.google.gson.JsonElement> e : found.entrySet()) {
                    String u = Rules.uuid(e.getKey());
                    if (u != null) {
                        m.put(u, Rules.cosmetics(e.getValue()));
                    }
                }
            }
            return m;
        });
    }

    /**
     * Asks which of these players (the tab list, at most {@link Rules#LUMORA_LOOKUP_MAX}) play with Lumora and show the
     * badge; the answer also feeds {@link #isLumoraPlayer}. One-shot: ask again when the list changes.
     */
    public CompletableFuture<Set<String>> lookupLumora(java.util.Collection<String> uuids) {
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        uuids.stream().map(Rules::uuid).filter(java.util.Objects::nonNull).distinct().limit(Rules.LUMORA_LOOKUP_MAX)
                .forEach(u -> a.add(Js.prim(u)));
        if (a.size() == 0) {
            return CompletableFuture.completedFuture(Set.of());
        }
        return call(Js.op("lumora.who").put("uuids", a)).thenApply(r -> markLumora(a, r));
    }

    /** Takes the "lumora" answer for the asked players: those listed play with Lumora, the others do not. */
    private Set<String> markLumora(com.google.gson.JsonArray asked, JsonObject reply) {
        Set<String> yes = new HashSet<>();
        com.google.gson.JsonElement l = reply == null ? null : reply.get("lumora");
        if (l != null && l.isJsonArray()) {
            for (com.google.gson.JsonElement e : l.getAsJsonArray()) {
                String u = e.isJsonPrimitive() ? Rules.uuid(e.getAsString()) : null;
                if (u != null) {
                    yes.add(u);
                }
            }
        }
        JsonObject ranks = reply == null ? null : Js.obj(reply, "ranks");
        synchronized (this) {
            for (com.google.gson.JsonElement e : asked) {
                String u = e.getAsString();
                mark(u, yes.contains(u), ranks == null ? null : Js.str(ranks, u, null));
            }
        }
        return yes;
    }

    /** Notes what the server said about {@code uuid}; the caller holds the lock. */
    private void mark(String uuid, boolean lumora, String rankId) {
        if (lumora) {
            lumoraPlayers.add(uuid);
        } else {
            lumoraPlayers.remove(uuid);
        }
        dev.lumora.social.model.Rank rank = dev.lumora.social.model.Rank.of(rankId);
        if (lumora && rank.shown()) {
            lumoraRanks.put(uuid, rank);
        } else {
            lumoraRanks.remove(uuid);
        }
    }

    /** The Lumora rank of a player for whom {@link #isLumoraPlayer} is true (USER: none, or not known). */
    public synchronized dev.lumora.social.model.Rank rankOf(String uuid) {
        return uuid == null ? dev.lumora.social.model.Rank.USER : lumoraRanks.getOrDefault(uuid, dev.lumora.social.model.Rank.USER);
    }

    /** Whether {@code uuid} plays with Lumora right now and shows the badge (known for watched and looked-up players). */
    public synchronized boolean isLumoraPlayer(String uuid) {
        return uuid != null && lumoraPlayers.contains(uuid);
    }

    /** Tells the players near this one ({@code targets}, UUIDs) that this player started emote {@code id}; "" stops it. */
    public void sendEmote(String id, java.util.Collection<String> targets) {
        if (status() != Status.ONLINE || targets.isEmpty()) {
            return;
        }
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        targets.stream().map(Rules::uuid).filter(java.util.Objects::nonNull).distinct().limit(Rules.EMOTE_TARGETS_MAX)
                .forEach(u -> a.add(Js.prim(u)));
        if (id == null || id.isEmpty()) {
            sendRaw(Js.op("emote.stop").put("targets", a).toString());
        } else if (Rules.cosmeticId(id) != null) {
            sendRaw(Js.op("emote.play").put("id", id).put("targets", a).toString());
        }
    }

    private static Js.Obj statusOp(String key, String text, String scope) {
        return Js.op("status.set").put("key", key).put("text", text).put("scope", scope);
    }

    /**
     * The status lines under {@code key} of these players (UUIDs without dashes, at most {@link Rules#STATUS_LOOKUP_MAX})
     * that this player may see; players without one (or not on Lumora) are missing from the map.
     */
    public CompletableFuture<Map<String, String>> sharedStatuses(String key, java.util.Collection<String> uuids) {
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        uuids.stream().map(Rules::uuid).filter(java.util.Objects::nonNull).distinct().limit(Rules.STATUS_LOOKUP_MAX).forEach(u -> a.add(Js.prim(u)));
        return call(Js.op("status.get").put("key", key).put("uuids", a)).thenApply(r -> {
            Map<String, String> m = new HashMap<>();
            JsonObject found = Js.obj(r, "statuses");
            for (Map.Entry<String, com.google.gson.JsonElement> e : found == null ? java.util.Set.<Map.Entry<String, com.google.gson.JsonElement>>of() : found.entrySet()) {
                String u = Rules.uuid(e.getKey());
                if (u != null && e.getValue().isJsonPrimitive()) {
                    m.put(u, Rules.clean(e.getValue().getAsString(), Rules.STATUS_MAX, false));
                }
            }
            return m;
        });
    }

    /** What the server tells about a player (UUID): Lumora user, friendship, shared groups, party. */
    public CompletableFuture<PlayerCard> playerCard(String uuid) {
        return call(Js.op("player.card").put("uuid", uuid)).thenApply(r -> PlayerCard.read(Js.obj(r, "card")));
    }

    // ------------------------------------------------------------------ encrypted groups; the rest of it is in the chats

    /** The encrypted groups by ID, without a certain order; unchangeable. */
    public Map<String, Circle> circles() {
        return circles;
    }

    /** The encrypted group with this ID, or null. */
    public Circle circle(String id) {
        return id == null ? null : circles.get(id);
    }

    /** Open invitations to encrypted groups, the oldest first. */
    public List<GroupInvite> groupInvites() {
        return groupInvites;
    }

    public CompletableFuture<Void> acceptGroup(String id) {
        return action(Js.op("group.accept").put("id", id));
    }

    public CompletableFuture<Void> declineGroup(String id) {
        return action(Js.op("group.decline").put("id", id));
    }

    /** Takes back an invitation. */
    public CompletableFuture<Void> uninvite(String id, String uuid) {
        return action(Js.op("group.uninvite").put("id", id).put("uuid", uuid));
    }

    /** Looks up a group code. The code itself stays here: the server gets something made of it that opens nothing. */
    public CompletableFuture<Chats.Preview> lookUp(String code) {
        Chats chats = chats();
        if (chats == null) {
            return CompletableFuture.failedFuture(new SocialException(SocialText.client("chat_failed")));
        }
        return chats.open(code).thenCompose(asked -> call(Js.op("group.link.open").put("lookup", asked.lookup())).thenCompose(found -> {
            String id = Js.str(found, "id", "");
            return chats.open(code, id, Js.str(found, "data", "")).thenApply(o -> new Chats.Preview(id, o.name(), o.icon(), o.color(),
                    (int) Js.num(found, "members", 0), Js.bool(found, "member", false), asked.lookup(), o.sig()));
        }));
    }

    /** Goes into the group that was looked up. */
    public CompletableFuture<Void> join(Chats.Preview group) {
        return action(Js.op("group.link.join").put("lookup", group.lookup()).put("sig", group.sig()));
    }

    // ------------------------------------------------------------------ groups from before encryption

    /** Creates a group; completes with its id. */
    public CompletableFuture<String> createGroup(String name, String description, String icon, int color) {
        return call(Js.op("group.create").put("name", Rules.clean(name, Rules.GROUP_NAME_MAX, false))
                .put("description", Rules.clean(description, Rules.GROUP_DESCRIPTION_MAX, true))
                .put("icon", Rules.icon(icon)).put("color", Rules.color(color)))
                .thenApply(r -> Js.str(r, "id", null));
    }

    public CompletableFuture<Void> updateGroup(String id, String name, String description, String icon, int color) {
        return action(Js.op("group.update").put("id", id).put("name", Rules.clean(name, Rules.GROUP_NAME_MAX, false))
                .put("description", Rules.clean(description, Rules.GROUP_DESCRIPTION_MAX, true))
                .put("icon", Rules.icon(icon)).put("color", Rules.color(color)));
    }

    public CompletableFuture<Void> deleteGroup(String id) {
        return action(Js.op("group.delete").put("id", id));
    }

    /** Adds a friend to a group (needs a managing role). */
    public CompletableFuture<Void> addMember(String groupId, String uuid) {
        return action(Js.op("group.add").put("id", groupId).put("uuid", uuid));
    }

    public CompletableFuture<Void> kickMember(String groupId, String uuid) {
        return action(Js.op("group.kick").put("id", groupId).put("uuid", uuid));
    }

    public CompletableFuture<Void> leaveGroup(String groupId) {
        return action(Js.op("group.leave").put("id", groupId));
    }

    /** Creates ({@code role.id} null) or changes a role (owner only). */
    public CompletableFuture<Void> saveRole(String groupId, String roleId, String name, String icon, int color, boolean manage) {
        Js.Obj r = Js.obj().put("name", Rules.clean(name, Rules.ROLE_NAME_MAX, false)).put("icon", Rules.icon(icon))
                .put("color", Rules.color(color)).put("manage", manage);
        if (roleId != null) {
            r.put("id", roleId);
        }
        return action(Js.op("group.role.save").put("id", groupId).put("role", r.json()));
    }

    public CompletableFuture<Void> deleteRole(String groupId, String roleId) {
        return action(Js.op("group.role.delete").put("id", groupId).put("roleId", roleId));
    }

    public CompletableFuture<Void> setMemberRole(String groupId, String uuid, String roleId) {
        return action(Js.op("group.member.role").put("id", groupId).put("uuid", uuid).put("roleId", roleId));
    }

    public CompletableFuture<Void> setMuted(String conv, boolean muted) {
        return action(Js.op("conv.mute").put("conv", conv).put("muted", muted));
    }

    /**
     * Sends a message that the server can read; it shows as pending until the server confirms it (also across a reconnect).
     * Only for a client without keys; others write through {@link #chats()}.
     */
    public void send(String conv, String text) {
        if (encryptedOnly) {
            throw new IllegalArgumentException("a message without encryption");
        }
        String t = Rules.clean(text, limits().message, true);
        if (t.isEmpty()) {
            return;
        }
        byte[] b = new byte[8];
        RANDOM.nextBytes(b);
        StringBuilder nonce = new StringBuilder();
        for (byte x : b) {
            nonce.append(String.format(Locale.ROOT, "%02x", x));
        }
        Pending p = new Pending(nonce.toString(), conv, t, System.currentTimeMillis(), null);
        synchronized (this) {
            pending.put(p.nonce, p);
        }
        fire(new SocialEvent(SocialEvent.Kind.CONVERSATION, conv, null, null));
        if (status() == Status.ONLINE) {
            sendPending(p);
        }
    }

    private void sendPending(Pending p) {
        call(Js.op("msg.send").put("conv", p.conv).put("text", p.text).put("nonce", p.nonce)).whenComplete((r, e) -> {
            if (e != null) {
                synchronized (this) {
                    if (pending.containsKey(p.nonce)) {
                        SocialText why = SocialException.textOf(e);
                        pending.put(p.nonce, new Pending(p.nonce, p.conv, p.text, p.at, why != null ? why : SocialText.client("not_sent")));
                    }
                }
                fire(new SocialEvent(SocialEvent.Kind.CONVERSATION, p.conv, null, null));
            }
        });
    }

    /**
     * Removes a failed pending message, or sends it again with {@code retry}: in its old place and with the same nonce,
     * so the server recognises a message it already stored instead of storing it twice.
     */
    public void discardPending(String nonce, boolean retry) {
        Pending p;
        synchronized (this) {
            p = pending.get(nonce);
            if (p == null) {
                return;
            }
            if (retry) {
                p = new Pending(p.nonce, p.conv, p.text, p.at, null);
                pending.put(nonce, p);
            } else {
                pending.remove(nonce);
            }
        }
        fire(new SocialEvent(SocialEvent.Kind.CONVERSATION, p.conv, null, null));
        if (retry && status() == Status.ONLINE) {
            sendPending(p); // else after the next login
        }
    }

    /** Loads the newest page of a conversation if nothing is loaded yet. */
    public void ensureHistory(String conv) {
        boolean need;
        synchronized (this) {
            need = !messages.containsKey(conv);
        }
        if (need) {
            loadHistory(conv);
        }
    }

    /**
     * Loads the page before the oldest loaded message. Does nothing while a page is on its way, when everything is
     * loaded, and for a short time after a failure, so a view may ask again in every frame.
     */
    public void loadHistory(String conv) {
        long before;
        Object token;
        synchronized (this) {
            if (status != Status.ONLINE || historyLoading.containsKey(conv) || historyComplete.contains(conv)) {
                return;
            }
            Long retryAt = historyRetry.get(conv);
            if (retryAt != null && System.currentTimeMillis() < retryAt) {
                return;
            }
            token = new Object();
            historyLoading.put(conv, token);
            List<ChatMessage> list = messages.get(conv);
            before = list == null || list.isEmpty() ? 0 : list.get(0).id;
        }
        call(Js.op("msg.history").put("conv", conv).put("before", before).put("limit", Rules.HISTORY_PAGE))
                .whenComplete((r, e) -> historyEnded(conv, token, e));
    }

    /**
     * The request for a page is over. Usually the page arrived before ({@link #onHistory}) and nothing is left to do; an
     * older server never answers the request itself, so its timeout is no failure either.
     */
    private void historyEnded(String conv, Object token, Throwable e) {
        SocialText why = SocialException.textOf(e);
        boolean tell;
        synchronized (this) {
            if (!historyLoading.remove(conv, token)) {
                return;
            }
            boolean first = historyRetry.put(conv, System.currentTimeMillis() + HISTORY_RETRY_MS) == null;
            tell = first && why != null && !why.code.startsWith("client.");
        }
        if (tell) {
            fire(new SocialEvent(SocialEvent.Kind.ERROR, null, null, why));
        }
        fire(new SocialEvent(SocialEvent.Kind.HISTORY, conv, null, null));
    }

    /** The conversation on screen; its new messages are marked read right away. Null when none is shown. */
    public void setFocused(String conv) {
        // of these the server has only old messages, if any
        boolean own = conv != null && !(encryptedOnly && (Conv.isDm(conv) || Conv.isEncryptedGroup(conv)));
        synchronized (this) {
            focused = own ? conv : null;
        }
        Chats chats = chats();
        if (chats != null) {
            chats.focus(chatOf(conv));
        }
        if (own) {
            ensureHistory(conv);
            markRead(conv);
        }
    }

    /** The friend or the encrypted group of a conversation, as {@link Chats} names them; null for an old group. */
    private String chatOf(String conv) {
        return Conv.isEncryptedGroup(conv) ? Conv.groupId(conv) : Conv.other(conv, identity.profile().uuid);
    }

    /** The old messages of a direct chat, which are not encrypted, are on the screen; until {@link #setFocused} is called again. */
    public void readPlain(String conv) {
        synchronized (this) {
            focused = conv;
        }
        ensureHistory(conv);
        markRead(conv);
    }

    /** Unread messages of a direct chat that came without encryption, from a friend with an older version. */
    public synchronized int plainUnread(String conv) {
        ConversationInfo c = convs.get(conv);
        return c == null ? 0 : c.unread;
    }

    public void markRead(String conv) {
        long id;
        synchronized (this) {
            ConversationInfo c = convs.get(conv);
            List<ChatMessage> list = messages.get(conv);
            long newest = list != null && !list.isEmpty() ? list.get(list.size() - 1).id : c != null && c.last != null ? c.last.id : 0;
            if (c == null || newest <= c.lastRead && c.unread == 0) {
                return;
            }
            id = newest;
            convs.put(conv, c.read(id));
            groupList = null;
        }
        if (status() == Status.ONLINE) {
            sendRaw(Js.op("msg.read").put("conv", conv).put("id", id).toString());
        }
        fire(new SocialEvent(SocialEvent.Kind.CONVERSATION, conv, null, null));
    }

    // ------------------------------------------------------------------ state

    private void setStatus(Status s, SocialText text) {
        synchronized (this) {
            if (status == s && statusText.equals(text)) {
                return;
            }
            status = s;
            statusText = text;
        }
        fire(SocialEvent.of(SocialEvent.Kind.STATUS));
    }

    private void fire(SocialEvent e) {
        synchronized (this) {
            revision++;
        }
        for (Consumer<SocialEvent> l : listeners) {
            try {
                l.accept(e);
            } catch (RuntimeException ex) {
                // a broken listener must not stop the client
            }
        }
    }

    public synchronized Status status() {
        return status;
    }

    /** Why the client is offline or rejected ({@link SocialText#NONE} if there is nothing to say). */
    public synchronized SocialText statusText() {
        return statusText;
    }

    /** The own profile as confirmed by the server, else the local identity. */
    public synchronized Profile self() {
        return self != null ? self : identity.profile();
    }

    public synchronized Presence presence() {
        return presence;
    }

    /** Counts up with every change, so that a view knows without a lock whether it has to look again. */
    public long revision() {
        return revision;
    }

    /** Counts the logins: what a view asked the server before the last one may be out of date. */
    public int logins() {
        return logins;
    }

    /** Whether the server knows {@code cap} ("privacy", "friend.meta", "status", "report"). */
    public synchronized boolean can(String cap) {
        return serverCaps.contains(cap);
    }

    /** Your levels and rules, or null as long as the server has not told them (an older one never does). */
    public synchronized Privacy privacy() {
        return privacy;
    }

    /** What you wrote for your profile, or null as long as the server has not told it (an older one never does). */
    public synchronized ProfileInfo profile() {
        return profile;
    }

    /** What happened, newest first; the same unchangeable list until something changes. */
    public synchronized List<Notice> notices() {
        return notices;
    }

    /** What you share and who follows whom, or null as long as the server has not told it (an older one never does). */
    public synchronized Discover discover() {
        return discover;
    }

    /** How you sorted your friends. */
    public synchronized FriendMetas metas() {
        return metas;
    }

    /** What you wrote about yourself, or null. */
    public synchronized StatusText ownStatusText() {
        return ownStatusText;
    }

    /** Friends: online first (in game before launcher), then by name. The same unchangeable list until something changes. */
    public synchronized List<Friend> friends() {
        if (friendList == null) {
            List<Friend> l = new ArrayList<>(friends.values());
            l.sort(Comparator.<Friend>comparingInt(f -> -f.presence.state.rank())
                    .thenComparing(f -> f.profile.name, String.CASE_INSENSITIVE_ORDER));
            friendList = java.util.Collections.unmodifiableList(l);
        }
        return friendList;
    }

    public synchronized Friend friend(String uuid) {
        return friends.get(uuid);
    }

    public synchronized List<FriendRequest> requests() {
        return requests;
    }

    /** Your party, or null. */
    public synchronized Party party() {
        return party;
    }

    /** Open invitations into other parties, newest first. */
    public synchronized List<PartyInvite> partyInvites() {
        return partyInvites;
    }

    /** Groups, most recent activity first; the same unchangeable list until something changes. */
    public synchronized List<Group> groups() {
        if (groupList != null) {
            return groupList;
        }
        List<Group> l = new ArrayList<>(groups.values());
        l.sort(Comparator.<Group>comparingLong(g -> {
            ConversationInfo c = convs.get(g.conv());
            return -(c != null && c.last != null ? c.last.at : g.created);
        }).thenComparing(g -> g.name.toLowerCase(Locale.ROOT)));
        groupList = java.util.Collections.unmodifiableList(l);
        return groupList;
    }

    public synchronized Group group(String id) {
        return groups.get(id);
    }

    public synchronized ConversationInfo conversation(String conv) {
        return convs.get(conv);
    }

    public synchronized List<ChatMessage> messages(String conv) {
        List<ChatMessage> l = messages.get(conv);
        return l == null ? List.of() : List.copyOf(l);
    }

    public synchronized boolean historyComplete(String conv) {
        return historyComplete.contains(conv);
    }

    public synchronized boolean historyLoaded(String conv) {
        return messages.containsKey(conv);
    }

    public synchronized List<Pending> pending(String conv) {
        List<Pending> l = new ArrayList<>();
        for (Pending p : pending.values()) {
            if (p.conv.equals(conv)) {
                l.add(p);
            }
        }
        return l;
    }

    /** Unread messages of all conversations that are not muted. */
    public synchronized int unreadTotal() {
        int n = 0;
        for (ConversationInfo c : convs.values()) {
            if (!c.muted) {
                n += c.unread;
            }
        }
        if (keys != null) {
            for (Chats.Chat c : keys.chats().all()) {
                ConversationInfo info = c.unread() == 0 ? null : convs.get(c.group() ? Conv.group(c.uuid()) : Conv.dm(identity.profile().uuid, c.uuid()));
                if (info == null || !info.muted) {
                    n += c.unread();
                }
            }
        }
        return n;
    }

    public synchronized int unread(String conv) {
        ConversationInfo c = convs.get(conv);
        String chat = keys == null ? null : chatOf(conv);
        int encrypted = chat == null ? 0 : keys.chats().unread(chat);
        return encrypted + (c == null ? 0 : c.unread);
    }

    public synchronized int incomingRequests() {
        int n = 0;
        for (FriendRequest r : requests) {
            if (r.incoming) {
                n++;
            }
        }
        return n;
    }

    /** Name of a player known from friends, requests, groups or the own profile; else a short UUID. */
    public synchronized String nameOf(String uuid) {
        Profile me = self();
        if (me != null && me.uuid.equals(uuid)) {
            return me.name;
        }
        Friend f = friends.get(uuid);
        if (f != null) {
            return f.profile.name;
        }
        for (FriendRequest r : requests) {
            if (r.profile.uuid.equals(uuid)) {
                return r.profile.name;
            }
        }
        for (Group g : groups.values()) {
            Member m = g.member(uuid);
            if (m != null) {
                return m.profile.name;
            }
        }
        for (Circle c : circles.values()) {
            Profile p = c.member(uuid);
            if (p != null) {
                return p.name;
            }
            for (Circle.Invited i : c.invites()) {
                if (i.profile().uuid.equals(uuid)) {
                    return i.profile().name;
                }
            }
        }
        for (GroupInvite i : groupInvites) {
            if (i.from() != null && i.from().uuid.equals(uuid)) {
                return i.from().name;
            }
        }
        return uuid == null ? "?" : uuid.substring(0, Math.min(8, uuid.length()));
    }

    public synchronized String requestPolicy() {
        return requestPolicy;
    }

    public synchronized boolean showBadge() {
        return showBadge;
    }

    public synchronized String presenceMode() {
        return presenceMode;
    }

    public synchronized List<Profile> blocked() {
        return blocked;
    }

    public synchronized boolean isBlocked(String uuid) {
        return blocked.stream().anyMatch(p -> p.uuid.equals(uuid));
    }

    /** What the server allows; those of {@link Rules} until it says something else. */
    public synchronized Limits limits() {
        return limits;
    }

    /** Until when this account may not write (epoch milliseconds): 0 if it may, -1 for good. */
    public synchronized long mutedUntil() {
        return mutedUntil;
    }

    /** When this account will be deleted because its owner asked for it (epoch milliseconds), 0 if not. */
    public synchronized long deletionDue() {
        return deletionDue;
    }

    /** Presence of a friend, or OFFLINE for anyone else (presence is only shared between friends). */
    public synchronized Presence presenceOf(String uuid) {
        Profile me = self();
        if (me != null && me.uuid.equals(uuid)) {
            return presence;
        }
        Friend f = friends.get(uuid);
        return f == null ? Presence.OFFLINE : f.presence;
    }

    /** The limits of the server the player meets while typing or in a list. */
    public record Limits(int message, int groupName, int groupDescription, int groups, int groupMembers, int friends, int fileSize,
            int worldGuests) {
        static final Limits STANDARD = new Limits(Rules.MESSAGE_MAX, Rules.GROUP_NAME_MAX, Rules.GROUP_DESCRIPTION_MAX,
                Rules.GROUPS_PER_USER_MAX, Rules.GROUP_MEMBERS_MAX, Rules.FRIENDS_MAX,
                ChatFiles.MEGABYTES_MAX, Rules.WORLD_GUESTS);

        /** What is missing or makes no sense is the standard. */
        static Limits read(JsonObject o) {
            return new Limits(number(o, "message", STANDARD.message), number(o, "groupName", STANDARD.groupName),
                    number(o, "groupDescription", STANDARD.groupDescription), number(o, "groups", STANDARD.groups),
                    number(o, "groupMembers", STANDARD.groupMembers), number(o, "friends", STANDARD.friends),
                    number(o, "fileSize", STANDARD.fileSize), number(o, "worldGuests", STANDARD.worldGuests));
        }

        private static int number(JsonObject o, String key, int standard) {
            long v = Js.num(o, key, standard);
            return v < 0 || v > 1_000_000 ? standard : (int) v;
        }
    }

    /** Failure reported to the UI, which shows {@link #text}; the message is only the plain text of the server. */
    public static final class SocialException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public final transient SocialText text;
        /** So many milliseconds the server wants to be left alone, 0 if it did not say. */
        private final long retryAfter;

        public SocialException(SocialText text) {
            this(text, 0);
        }

        SocialException(SocialText text, long retryAfter) {
            super(text.fallback, null, false, false);
            this.text = text;
            this.retryAfter = Math.max(0, retryAfter);
        }

        /** How long to wait before trying the failed call again, 0 if the server did not say. */
        public static long retryAfter(Throwable e) {
            Throwable c = e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e;
            return c instanceof SocialException s ? s.retryAfter : 0;
        }

        /** What a failed call of this client has to say, or null if it failed for another reason (e.g. a timeout). */
        public static SocialText textOf(Throwable e) {
            Throwable c = (e instanceof java.util.concurrent.CompletionException || e instanceof java.util.concurrent.ExecutionException)
                    && e.getCause() != null ? e.getCause() : e;
            return c instanceof SocialException s ? s.text : null;
        }
    }
}
