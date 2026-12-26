package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.ChatMessage;
import dev.lumora.social.model.ConversationInfo;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendRequest;
import dev.lumora.social.model.Group;
import dev.lumora.social.model.Member;
import dev.lumora.social.model.Party;
import dev.lumora.social.model.PartyInvite;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.Rank;
import dev.lumora.social.model.Role;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * The server logic. One lock ({@code this}) guards all state; sending only queues frames, so holding the lock while
 * broadcasting never blocks on a slow client. Login: {@code hello} (claimed profile) → {@code challenge} (random server
 * id) → client joins at Mojang → {@code login} → {@link Verifier} asks Mojang → {@code welcome}. Every request is checked
 * against the verified profile; replies carry the request id ({@code rid}) as {@code ok} or {@code error}. A request that
 * changed something is confirmed once the change is stored ({@link #persist}), a message is delivered only then.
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

        Refusal(String code, String... args) {
            super(code, null, false, false);
            this.args = args;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9_-]{1,40}");
    private static final int SESSIONS_PER_USER = 6;
    /** Messages per user in 10 seconds (raised by tests that page through history). */
    static int messageBurst = 12;

    private final Persistence store;
    private final State state;
    private final Verifier verifier;
    private final boolean dev;
    private final Map<String, List<Client>> online = new HashMap<>();
    /** Cosmetics: game sessions that watch a player (player UUID to sessions), told when the player's loadout changes. */
    private final Map<String, Set<Client>> cosmeticWatchers = new HashMap<>();
    private final Map<String, ArrayDeque<Long>> rate = new HashMap<>();
    private final ExecutorService verifyPool = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "social-timer");
        t.setDaemon(true);
        return t;
    });
    /** Writes to the store, one after the other and never under the lock. */
    private final ExecutorService saver = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "social-store");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean saverWoken = new AtomicBoolean();
    /** Something of the state is not written yet. */
    private boolean dirty;
    /** The next write takes the whole state and not only the messages. */
    private boolean writeAll;
    /** Counts changes of the state: tells whether a request made one. */
    private long changes;
    private boolean saveFailed;

    /** Answers held back until what they confirm is stored; {@code refused} if the store did not take the message. */
    private record Waiting(long message, Runnable stored, Runnable refused) {
    }

    private List<Waiting> waiting = new ArrayList<>();
    /** Accounts locked out by the administrator; read from the store by {@link #refreshAccounts}. */
    private Set<String> banned = Set.of();
    /**
     * Read marks others still see of a player who is reading while invisible (uuid to conversation to message id): the
     * real ones would tell that the player is there.
     */
    private final Map<String, Map<String, Long>> shownReads = new HashMap<>();
    /** Invisible players who came with a new name; told to friends once they are visible. */
    private final Set<String> hiddenRenames = new HashSet<>();
    /** uuid -> Lumora rank, only those above a normal user; read from the store by {@link #refreshAccounts}. */
    private Map<String, Rank> ranks = Map.of();
    private boolean accountsFailed;
    /** How often ranks and bans are read again, in seconds (lowered by tests). */
    static int rankRefreshSeconds = 30;

    Hub(Persistence store, State state, Verifier verifier, boolean dev) {
        this.store = store;
        this.state = state;
        this.verifier = verifier;
        this.dev = dev;
        refreshAccounts();
        timer.scheduleWithFixedDelay(this::refreshAccounts, rankRefreshSeconds, rankRefreshSeconds, TimeUnit.SECONDS);
        timer.scheduleWithFixedDelay(this::saveChanges, 1, 1, TimeUnit.SECONDS);
        timer.scheduleWithFixedDelay(this::pruneRates, 10, 10, TimeUnit.MINUTES);
        timer.scheduleWithFixedDelay(this::pruneInvites, 30, 30, TimeUnit.SECONDS);
    }

    /** Rate-limit windows are at most 10 minutes long: older entries (and empty keys) are dropped. */
    synchronized void pruneRates() {
        long now = System.currentTimeMillis();
        rate.values().removeIf(q -> {
            while (!q.isEmpty() && now - q.peekFirst() > 600_000) {
                q.removeFirst();
            }
            return q.isEmpty();
        });
    }

    /**
     * Reads ranks and bans from the store, tells everybody who sees a changed rank and ends the connections of banned
     * accounts. A failure keeps what is known. Must not throw: the timer would never call it again.
     */
    void refreshAccounts() {
        Map<String, Rank> next = new HashMap<>();
        Set<String> nextBanned;
        try {
            Persistence.Accounts accounts = store.accounts();
            nextBanned = Set.copyOf(accounts.banned());
            for (Map.Entry<String, String> e : accounts.ranks().entrySet()) {
                Rank r = Rank.of(e.getValue());
                if (r.shown()) {
                    next.put(e.getKey(), r);
                }
            }
            accountsFailed = false;
        } catch (IOException | RuntimeException e) {
            if (!accountsFailed) {
                Log.warn("Reading ranks and bans failed: " + e);
            }
            accountsFailed = true;
            return;
        }
        synchronized (this) {
            banned = nextBanned;
            for (String u : nextBanned) {
                for (Client c : online.getOrDefault(u, List.of())) {
                    c.reject(false, "account.banned");
                }
            }
            Map<String, Rank> before = ranks;
            ranks = next;
            Set<String> changed = new HashSet<>(before.keySet());
            changed.addAll(next.keySet());
            changed.removeIf(u -> before.get(u) == next.get(u));
            for (String u : changed) {
                rankChanged(u);
            }
        }
    }

    private void rankChanged(String uuid) {
        if (!state.users.containsKey(uuid)) {
            return;
        }
        sendTo(uuid, Js.op("self").put("self", ranked(uuid).json()).toString());
        for (String f : friendsOf(uuid)) {
            sendFriends(f);
        }
        for (State.GroupRec g : groupsOf(uuid)) {
            sendGroup(g);
        }
        badgeChanged(uuid);
    }

    /** The state changed: written at the latest after a second. The caller holds the lock. */
    private void changed() {
        dirty = true;
        changes++;
    }

    /** Runs {@code then} once everything changed so far is stored. The caller holds the lock. */
    private void whenStored(Runnable then) {
        writeAll = true;
        whenStored(0, then, then);
    }

    /** The same for a message only, which is much less to write. */
    private void whenStored(long message, Runnable stored, Runnable refused) {
        waiting.add(new Waiting(message, stored, refused));
        wakeSaver();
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
    private synchronized void saveChanges() {
        if (dirty) {
            writeAll = true;
        }
        if (dirty || !waiting.isEmpty()) {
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
                write = all ? store.prepare(state) : store.prepareMessages(state.nextMessageId);
                done = waiting;
                waiting = new ArrayList<>();
                if (all) {
                    dirty = false;
                    writeAll = false;
                }
            }
            try {
                refused = write.run();
            } catch (IOException | RuntimeException e) {
                synchronized (this) {
                    done.addAll(waiting);
                    waiting = done;
                    dirty |= all;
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
                    Log.warn("Answer after saving failed: " + e);
                }
            }
        }
    }

    void shutdown() {
        timer.shutdownNow();
        verifyPool.shutdownNow();
        saver.shutdown();
        try {
            saver.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (this) {
            writeAll |= dirty;
        }
        persist();
        store.close();
    }

    synchronized int onlineUsers() {
        return online.size();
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
        /** Shared status lines of this session by key (addon id): text and scope; gone with the connection. */
        final Map<String, String[]> statuses = new HashMap<>();
        /** Worn cosmetics (cleaned loadout) and who sees them; null if none. Gone with the connection. */
        JsonArray cosmetics;
        String cosmeticsScope = "all";
        /** Players whose cosmetics this session watches (the players near it in the game). */
        Set<String> watching = new LinkedHashSet<>();
        boolean verifying;
        /** The connection is gone (guarded by the hub's lock): a login that is still being checked must not count. */
        boolean closed;

        Client(WsServer.Conn conn) {
            this.conn = conn;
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
                    handle(this, op, o, rid);
                }
            } catch (Refusal r) {
                conn.send(error(rid, r.getMessage(), r.args));
            } catch (RuntimeException e) {
                Log.warn("Request " + op + " of " + profile.name + " failed: " + e);
                conn.send(error(rid, "server.internal"));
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
                // 64 characters: longer than the hash an online-mode Minecraft server uses (at most 41), so that a proof
                // for a Lumora server can never be one for a Minecraft server
                byte[] b = new byte[32];
                RANDOM.nextBytes(b);
                serverId = hex(b);
                conn.send(Js.op("challenge").put("serverId", serverId).put("dev", dev).toString());
            } else if (op.equals("login") && serverId != null && !verifying) {
                verifying = true;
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
                Log.warn("Mojang check for " + claimed.name + " failed: " + e.getMessage());
                reject(true, "login.mojang_unreachable");
                return;
            }
            if (p == null || !p.uuid.equals(claimed.uuid)) {
                reject(false, "account.not_verified", claimed.name);
                return;
            }
            synchronized (Hub.this) {
                if (closed) {
                    return;
                }
                if (banned.contains(p.uuid)) {
                    reject(false, "account.banned");
                    return;
                }
                if (online.getOrDefault(p.uuid, List.of()).size() >= SESSIONS_PER_USER) {
                    reject(false, "account.too_many_connections");
                    return;
                }
                login(this, p);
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
                closed = true;
                if (profile != null) {
                    logout(this);
                }
            }
        }
    }

    private static String error(long rid, String code, String... args) {
        return Js.op("error").put("rid", rid).put("code", code).put("args", args(args)).put("message", Texts.text(code, args)).toString();
    }

    private static JsonArray args(String... args) {
        return Js.array(List.of(args), Js::prim);
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) {
            s.append(String.format(Locale.ROOT, "%02x", x));
        }
        return s.toString();
    }

    private static String randomId(int len) {
        String chars = "abcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < len; i++) {
            s.append(chars.charAt(RANDOM.nextInt(chars.length())));
        }
        return s.toString();
    }

    // ------------------------------------------------------------------ sessions and presence

    private void login(Client c, Profile p) {
        long now = System.currentTimeMillis();
        State.User u = state.users.get(p.uuid);
        boolean renamed = false;
        if (u == null) {
            u = new State.User(p.uuid, p.name);
            u.firstSeen = now;
            state.users.put(p.uuid, u);
            writeAll = true; // messages refer to the account
        } else if (!u.name.equals(p.name)) {
            u.name = p.name;
            renamed = true;
        }
        u.lastSeen = now;
        changed();
        Presence before = presence(p.uuid);
        c.presence = new Presence(c.kind.equals("launcher") ? Presence.State.LAUNCHER : Presence.State.MENU, "", "");
        c.profile = p;
        online.computeIfAbsent(p.uuid, k -> new ArrayList<>()).add(c);
        Log.info("Login " + p.name + " (" + c.kind + ")");
        audit(p.uuid, "login", c.kind, renamed ? "renamed to " + p.name : null);
        c.conn.send(welcome(p.uuid).toString());
        if (renamed && invisible(p.uuid)) {
            hiddenRenames.add(p.uuid);
        } else if (renamed) {
            nameChanged(p.uuid);
        }
        presenceChanged(p.uuid, before);
        if (c.kind.equals("game") && !invisible(p.uuid)) {
            badgeChanged(p.uuid);
        }
    }

    private void nameChanged(String uuid) {
        for (String f : friendsOf(uuid)) {
            sendFriends(f);
        }
        for (State.GroupRec g : groupsOf(uuid)) {
            sendGroup(g);
        }
        for (String other : requestPeers(uuid)) {
            sendRequests(other);
        }
    }

    private void logout(Client c) {
        String uuid = c.profile.uuid;
        Presence before = presence(uuid);
        for (String w : c.watching) {
            Set<Client> set = cosmeticWatchers.get(w);
            if (set != null) {
                set.remove(c);
                if (set.isEmpty()) {
                    cosmeticWatchers.remove(w);
                }
            }
        }
        c.watching.clear();
        boolean hadCosmetics = c.cosmetics != null;
        c.cosmetics = null;
        List<Client> list = online.get(uuid);
        if (list != null) {
            list.remove(c);
            if (list.isEmpty()) {
                online.remove(uuid);
                leaveParty(uuid);
                dropInvites(uuid);
            }
        }
        State.User u = state.users.get(uuid);
        if (u != null) {
            u.lastSeen = System.currentTimeMillis();
            changed();
        }
        presenceChanged(uuid, before);
        if (hadCosmetics && !invisible(uuid)) {
            cosmeticsChanged(uuid);
        }
        if (c.kind.equals("game") && !invisible(uuid)) {
            badgeChanged(uuid);
        }
    }

    // ------------------------------------------------------------------ cosmetics and emotes

    /** Whether the player chose to be seen offline. Nothing may reach others then that tells of a connection. */
    private boolean invisible(String uuid) {
        return state.settingsOf(uuid).presenceMode.equals("invisible");
    }

    /** Whether {@code player} looks offline to {@code viewer} whatever is really the case. */
    private boolean hidden(String viewer, String player) {
        return !viewer.equals(player) && (state.blocked(viewer, player) || invisible(player));
    }

    /** The loadout {@code viewer} may see of {@code player} (its game session), null if none. */
    private JsonArray visibleCosmetics(String viewer, String player) {
        if (hidden(viewer, player)) {
            return null;
        }
        for (Client s : online.getOrDefault(player, List.of())) {
            if (s.cosmetics != null && mayShow(s.cosmeticsScope, viewer, player)) {
                return s.cosmetics;
            }
        }
        return null;
    }

    private boolean mayShow(String scope, String viewer, String player) {
        return scope.equals("all") || viewer.equals(player) || scope.equals("friends") && friends(viewer, player);
    }

    /** Tells every session watching {@code player} what it now sees of the player's cosmetics. */
    private void cosmeticsChanged(String player) {
        for (Client w : List.copyOf(cosmeticWatchers.getOrDefault(player, Set.of()))) {
            if (w.profile == null) {
                continue;
            }
            JsonArray l = visibleCosmetics(w.profile.uuid, player);
            w.conn.send(Js.op("cosmetics").put("uuid", player).put("loadout", l == null ? new JsonArray() : l).toString());
        }
    }

    /**
     * Whether {@code viewer} sees the Lumora badge at {@code player}: the player is in the game with Lumora right now,
     * shows the badge, is not invisible and neither blocked the other. Only the yes/no and the Lumora rank leave the
     * server.
     */
    private boolean recognized(String viewer, String player) {
        if (viewer.equals(player) || !state.settingsOf(player).showBadge || hidden(viewer, player)) {
            return false;
        }
        for (Client s : online.getOrDefault(player, List.of())) {
            if (s.kind.equals("game")) {
                return true;
            }
        }
        return false;
    }

    /** Tells every session watching {@code player} whether it now sees the player's Lumora badge. */
    private void badgeChanged(String player) {
        for (Client w : List.copyOf(cosmeticWatchers.getOrDefault(player, Set.of()))) {
            if (w.profile != null) {
                boolean lumora = recognized(w.profile.uuid, player);
                w.conn.send(Js.op("recognized").put("uuid", player).put("lumora", lumora)
                        .put("rank", lumora ? rankId(player) : null).toString());
            }
        }
    }

    /** Sends to the game sessions of a player only (the launcher has no use for cosmetics). */
    private void sendToGame(String uuid, String msg) {
        for (Client c : online.getOrDefault(uuid, List.of())) {
            if (c.kind.equals("game")) {
                c.conn.send(msg);
            }
        }
    }

    private static Set<String> uuidList(JsonObject o, String key, int max) {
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

    /** Highest presence of all sessions of a player. */
    private Presence rawPresence(String uuid) {
        Presence best = Presence.OFFLINE;
        for (Client c : online.getOrDefault(uuid, List.of())) {
            if (c.presence.state.rank() > best.state.rank()) {
                best = c.presence;
            }
        }
        return best;
    }

    /**
     * What others see of a player: the activity with the chosen status (busy, away), or OFFLINE while the player is
     * invisible. Invisibility is applied here on the server, so the real state never reaches anybody.
     */
    private Presence presence(String uuid) {
        Presence raw = rawPresence(uuid);
        if (!raw.online()) {
            return raw;
        }
        String mode = state.settingsOf(uuid).presenceMode;
        if (mode.equals("invisible")) {
            return Presence.OFFLINE;
        }
        return mode.equals("online") ? raw : raw.withMode(mode);
    }

    /** Records a security-relevant action (written with the next save). */
    private void audit(String actor, String action, String target, String detail) {
        store.audit(actor, action, target, detail);
        changed();
    }

    private JsonObject settingsJson(String uuid) {
        State.Settings s = state.settingsOf(uuid);
        return Js.obj().put("requestPolicy", s.requestPolicy).put("presenceMode", s.presenceMode).put("showBadge", s.showBadge).json();
    }

    private JsonArray blockedJson(String uuid) {
        List<Profile> l = new ArrayList<>();
        for (String b : state.blocks.getOrDefault(uuid, Map.of()).keySet()) {
            l.add(profile(b));
        }
        l.sort(Comparator.comparing(p -> p.name.toLowerCase(java.util.Locale.ROOT)));
        return Js.array(l, Profile::json);
    }

    private void sendSettings(String uuid) {
        sendTo(uuid, Js.op("settings").put("settings", settingsJson(uuid)).put("blocked", blockedJson(uuid)).toString());
    }

    /** Whether {@code a} and {@code b} have friends in common (for "friends of friends" requests). */
    private boolean commonFriend(String a, String b) {
        Set<String> fa = friendsOf(a);
        for (String f : friendsOf(b)) {
            if (fa.contains(f)) {
                return true;
            }
        }
        return false;
    }

    /** A message of a conversation (in the kept history), changed by {@code change}; refused if not found. */
    private ChatMessage changeMessage(String me, String conv, long id, java.util.function.UnaryOperator<ChatMessage> change) {
        ArrayDeque<ChatMessage> q = state.messages.get(conv);
        if (q == null) {
            throw new Refusal("msg.not_found");
        }
        List<ChatMessage> l = new ArrayList<>(q);
        for (int i = 0; i < l.size(); i++) {
            if (l.get(i).id == id && l.get(i).at >= readableSince(me, conv)) {
                ChatMessage m = change.apply(l.get(i));
                l.set(i, m);
                q.clear();
                q.addAll(l);
                try {
                    store.update(m, q);
                } catch (IOException e) {
                    Log.warn("Writing message change failed: " + e);
                }
                changed();
                return m;
            }
        }
        throw new Refusal("msg.not_found");
    }

    private void presenceChanged(String uuid, Presence before) {
        Presence now = presence(uuid);
        if (now.equals(before)) {
            return;
        }
        String msg = Js.op("presence").put("uuid", uuid).put("presence", now.json()).toString();
        for (String f : friendsOf(uuid)) {
            sendTo(f, msg);
        }
    }

    private void sendTo(String uuid, String msg) {
        for (Client c : online.getOrDefault(uuid, List.of())) {
            c.conn.send(msg);
        }
    }

    // ------------------------------------------------------------------ views

    private Profile profile(String uuid) {
        State.User u = state.users.get(uuid);
        return new Profile(uuid, u == null ? "?" : u.name);
    }

    /** The profile with the Lumora rank, for the player, friends and members of a shared group. */
    private Profile ranked(String uuid) {
        Profile p = profile(uuid);
        return new Profile(p.uuid, p.name, ranks.getOrDefault(uuid, Rank.USER));
    }

    /** The rank as sent, null for a normal user. */
    private String rankId(String uuid) {
        Rank r = ranks.get(uuid);
        return r == null ? null : r.id;
    }

    /** The ranks of the players in a badge answer (only those who have one). */
    private JsonObject ranksOf(JsonArray lumora) {
        Js.Obj o = Js.obj();
        for (JsonElement e : lumora) {
            o.put(e.getAsString(), rankId(e.getAsString()));
        }
        return o.json();
    }

    private Set<String> friendsOf(String uuid) {
        return state.friends.getOrDefault(uuid, Map.of()).keySet();
    }

    private boolean friends(String a, String b) {
        return state.friends.getOrDefault(a, Map.of()).containsKey(b);
    }

    private Set<String> requestPeers(String uuid) {
        Set<String> s = new HashSet<>(state.requests.getOrDefault(uuid, Map.of()).keySet());
        for (Map.Entry<String, Map<String, Long>> e : state.requests.entrySet()) {
            if (e.getValue().containsKey(uuid)) {
                s.add(e.getKey());
            }
        }
        return s;
    }

    private List<State.GroupRec> groupsOf(String uuid) {
        List<State.GroupRec> l = new ArrayList<>();
        for (State.GroupRec g : state.groups.values()) {
            if (g.members.containsKey(uuid)) {
                l.add(g);
            }
        }
        return l;
    }

    private JsonArray friendsJson(String uuid) {
        List<Friend> l = new ArrayList<>();
        for (Map.Entry<String, Long> e : state.friends.getOrDefault(uuid, Map.of()).entrySet()) {
            l.add(new Friend(ranked(e.getKey()), presence(e.getKey()), e.getValue()));
        }
        return Js.array(l, Friend::json);
    }

    private JsonArray requestsJson(String uuid) {
        List<FriendRequest> l = new ArrayList<>();
        for (Map.Entry<String, Long> e : state.requests.getOrDefault(uuid, Map.of()).entrySet()) {
            l.add(new FriendRequest(profile(e.getKey()), false, e.getValue()));
        }
        for (Map.Entry<String, Map<String, Long>> e : state.requests.entrySet()) {
            Long at = e.getValue().get(uuid);
            if (at != null) {
                l.add(new FriendRequest(profile(e.getKey()), true, at));
            }
        }
        l.sort(Comparator.comparingLong(r -> -r.at));
        return Js.array(l, FriendRequest::json);
    }

    private Group group(State.GroupRec g) {
        List<Member> members = new ArrayList<>();
        for (Map.Entry<String, State.MemberRec> m : g.members.entrySet()) {
            members.add(new Member(ranked(m.getKey()), m.getValue().role, m.getValue().joined));
        }
        return new Group(g.id, g.name, g.description, g.icon, g.color, g.owner, new ArrayList<>(g.roles.values()), members, g.created);
    }

    private List<String> participants(String conv) {
        if (Conv.isDm(conv)) {
            return List.of(conv.substring(3, 35), conv.substring(36));
        }
        State.GroupRec g = state.groups.get(Conv.groupId(conv));
        return g == null ? List.of() : new ArrayList<>(g.members.keySet());
    }

    private boolean canRead(String uuid, String conv) {
        if (Conv.isDm(conv)) {
            return Conv.involves(conv, uuid);
        }
        State.GroupRec g = state.groups.get(Conv.groupId(conv));
        return g != null && g.members.containsKey(uuid);
    }

    /** Members of a group read what was written since they joined; {@code canRead} is checked before. */
    private long readableSince(String uuid, String conv) {
        State.GroupRec g = state.groups.get(Conv.groupId(conv));
        State.MemberRec m = g == null ? null : g.members.get(uuid);
        return m == null ? 0 : m.joined;
    }

    /** A conversation the player may use now: a group of theirs, or a direct one with a friend or with messages. */
    private String convArg(JsonObject o, String me) {
        String conv = Js.str(o, "conv", "");
        if (!canRead(me, conv) || Conv.isDm(conv) && !state.messages.containsKey(conv) && !friends(me, Conv.other(conv, me))) {
            throw new Refusal("conv.not_found");
        }
        return conv;
    }

    private ConversationInfo info(String uuid, String conv) {
        ArrayDeque<ChatMessage> q = state.messages.get(conv);
        long lastRead = state.reads.getOrDefault(uuid, Map.of()).getOrDefault(conv, 0L);
        int unread = 0;
        ChatMessage last = null;
        if (q != null) {
            long since = readableSince(uuid, conv);
            for (Iterator<ChatMessage> it = q.descendingIterator(); it.hasNext(); ) {
                ChatMessage m = it.next();
                if (m.at < since || last != null && m.id <= lastRead) {
                    break;
                }
                if (last == null) {
                    last = m;
                }
                if (m.id > lastRead && !m.sender.equals(uuid)) {
                    unread++;
                }
            }
        }
        long others = 0;
        for (String p : participants(conv)) {
            if (!p.equals(uuid)) {
                Long shown = shownReads.getOrDefault(p, Map.of()).get(conv);
                others = Math.max(others, shown != null ? shown : state.reads.getOrDefault(p, Map.of()).getOrDefault(conv, 0L));
            }
        }
        boolean muted = state.muted.getOrDefault(uuid, Set.of()).contains(conv);
        return new ConversationInfo(conv, unread, lastRead, others, last, muted);
    }

    private JsonObject welcome(String uuid) {
        JsonArray groups = new JsonArray();
        List<ConversationInfo> convs = new ArrayList<>();
        for (State.GroupRec g : groupsOf(uuid)) {
            groups.add(group(g).json());
            convs.add(info(uuid, Conv.group(g.id)));
        }
        for (String conv : state.messages.keySet()) {
            if (Conv.isDm(conv) && Conv.involves(conv, uuid)) {
                convs.add(info(uuid, conv));
            }
        }
        for (String f : friendsOf(uuid)) {
            String conv = Conv.dm(uuid, f);
            if (!state.messages.containsKey(conv)) {
                convs.add(info(uuid, conv));
            }
        }
        return Js.op("welcome").put("self", ranked(uuid).json()).put("friends", friendsJson(uuid))
                .put("requests", requestsJson(uuid)).put("groups", groups)
                .put("conversations", Js.array(convs, ConversationInfo::json))
                .put("party", partyJson(uuid)).put("partyInvites", invitesJson(uuid))
                .put("settings", settingsJson(uuid)).put("blocked", blockedJson(uuid)).json();
    }

    private void sendFriends(String uuid) {
        sendTo(uuid, Js.op("friends").put("friends", friendsJson(uuid)).toString());
    }

    private void sendRequests(String uuid) {
        sendTo(uuid, Js.op("requests").put("requests", requestsJson(uuid)).toString());
    }

    private void sendGroup(State.GroupRec g) {
        String msg = Js.op("group").put("group", group(g).json()).toString();
        for (String m : g.members.keySet()) {
            sendTo(m, msg);
        }
    }

    private void sendConv(String uuid, String conv) {
        sendTo(uuid, Js.op("conv").put("info", info(uuid, conv).json()).toString());
    }

    private void notice(String uuid, String code, String... args) {
        sendTo(uuid, Js.op("notice").put("code", code).put("args", args(args)).put("text", Texts.text(code, args)).toString());
    }

    // ------------------------------------------------------------------ requests

    private void limit(String key, int max, long windowMs, String code, String... args) {
        long now = System.currentTimeMillis();
        ArrayDeque<Long> q = rate.computeIfAbsent(key, k -> new ArrayDeque<>());
        while (!q.isEmpty() && now - q.peekFirst() > windowMs) {
            q.removeFirst();
        }
        if (q.size() >= max) {
            throw new Refusal(code, args);
        }
        q.addLast(now);
    }

    private static String statusKeyArg(JsonObject o) {
        String k = Rules.statusKey(Js.str(o, "key", null));
        if (k == null) {
            throw new Refusal("status.invalid");
        }
        return k;
    }

    /** The status line {@code viewer} may see of {@code player} (any of the player's sessions), null if none. */
    private String visibleStatus(String viewer, String player, String key) {
        if (hidden(viewer, player)) {
            return null;
        }
        for (Client s : online.getOrDefault(player, List.of())) {
            String[] st = s.statuses.get(key);
            if (st != null && (st[1].equals("all") || player.equals(viewer) || st[1].equals("friends") && friends(viewer, player))) {
                return st[0];
            }
        }
        return null;
    }

    private static String uuidArg(JsonObject o) {
        String u = Rules.uuid(Js.str(o, "uuid", null));
        if (u == null) {
            throw new Refusal("player.invalid");
        }
        return u;
    }

    private State.GroupRec groupArg(JsonObject o, String actor) {
        State.GroupRec g = state.groups.get(Js.str(o, "id", ""));
        if (g == null || !g.members.containsKey(actor)) {
            throw new Refusal("group.not_found");
        }
        return g;
    }

    private boolean manages(State.GroupRec g, String uuid) {
        State.MemberRec m = g.members.get(uuid);
        if (m == null) {
            return false;
        }
        Role r = g.roles.get(m.role);
        return uuid.equals(g.owner) || (r != null && r.manage);
    }

    private void handle(Client c, String op, JsonObject o, long rid) {
        String me = c.profile.uuid;
        long changesBefore = changes;
        JsonObject reply = null;
        switch (op) {
            case "presence" -> {
                Presence before = presence(me);
                Presence p = Presence.read(Js.obj(o, "presence"));
                if (p.state == Presence.State.OFFLINE) {
                    p = new Presence(c.kind.equals("launcher") ? Presence.State.LAUNCHER : Presence.State.MENU, "", "");
                }
                c.presence = p;
                presenceChanged(me, before);
                return;
            }
            case "status.set" -> {
                // a short line an addon shows at the player's name (e.g. the song), only kept while connected
                limit(me + ":status", 30, 60_000, "rate.changes");
                String key = statusKeyArg(o);
                String text = Rules.clean(Js.str(o, "text", ""), Rules.STATUS_MAX, false);
                String scope = Rules.statusScope(Js.str(o, "scope", ""));
                if (text.isEmpty() || scope.equals("none")) {
                    c.statuses.remove(key);
                } else {
                    c.statuses.put(key, new String[]{text, scope});
                }
            }
            case "status.get" -> {
                // the lines of players the asker sees in the game: scope "all" for everyone, "friends" for friends
                limit(me + ":statusget", 120, 60_000, "rate.queries");
                String key = statusKeyArg(o);
                JsonObject found = new JsonObject();
                JsonElement asked = o.get("uuids");
                if (asked != null && asked.isJsonArray()) {
                    int n = 0;
                    for (JsonElement e : asked.getAsJsonArray()) {
                        if (n++ >= Rules.STATUS_LOOKUP_MAX) {
                            break;
                        }
                        String other = e.isJsonPrimitive() ? Rules.uuid(e.getAsString()) : null;
                        String text = other == null ? null : visibleStatus(me, other, key);
                        if (text != null) {
                            found.addProperty(other, text);
                        }
                    }
                }
                reply = Js.op("ok").put("rid", rid).put("statuses", found).json();
            }
            case "cosmetics.set" -> {
                // the cosmetics this game session wears; only kept while connected
                limit(me + ":cosmetics", 30, 60_000, "rate.changes");
                JsonArray loadout = Rules.cosmetics(o.get("loadout"));
                String scope = Rules.statusScope(Js.str(o, "scope", "all"));
                JsonArray before = c.cosmetics;
                String beforeScope = c.cosmeticsScope;
                c.cosmeticsScope = scope;
                c.cosmetics = loadout.size() == 0 || scope.equals("none") ? null : loadout;
                if (!invisible(me) && (!java.util.Objects.equals(before, c.cosmetics) || !beforeScope.equals(scope))) {
                    cosmeticsChanged(me);
                }
            }
            case "cosmetics.watch" -> {
                // the players near this session in the game: their loadouts now, changes later as "cosmetics"
                limit(me + ":cosmeticswatch", 60, 60_000, "rate.queries");
                Set<String> next = uuidList(o, "uuids", Rules.COSMETICS_WATCH_MAX);
                next.remove(me);
                for (String old : c.watching) {
                    if (!next.contains(old)) {
                        Set<Client> set = cosmeticWatchers.get(old);
                        if (set != null) {
                            set.remove(c);
                            if (set.isEmpty()) {
                                cosmeticWatchers.remove(old);
                            }
                        }
                    }
                }
                JsonObject found = new JsonObject();
                JsonArray lumora = new JsonArray();
                for (String u : next) {
                    cosmeticWatchers.computeIfAbsent(u, k -> new HashSet<>()).add(c);
                    JsonArray l = visibleCosmetics(me, u);
                    if (l != null) {
                        found.add(u, l);
                    }
                    if (recognized(me, u)) {
                        lumora.add(u);
                    }
                }
                c.watching = next;
                reply = Js.op("ok").put("rid", rid).put("loadouts", found).put("lumora", lumora)
                        .put("ranks", ranksOf(lumora)).json();
            }
            case "lumora.who" -> {
                // which of these players (the tab list) play with Lumora and show the badge; one-shot, no updates
                limit(me + ":lumorawho", 20, 60_000, "rate.queries");
                JsonArray lumora = new JsonArray();
                for (String u : uuidList(o, "uuids", Rules.LUMORA_LOOKUP_MAX)) {
                    if (recognized(me, u)) {
                        lumora.add(u);
                    }
                }
                reply = Js.op("ok").put("rid", rid).put("lumora", lumora).put("ranks", ranksOf(lumora)).json();
            }
            case "emote.play", "emote.stop" -> {
                // an emote to the players near the sender (who may see it), no echo, nothing stored
                limit(me + ":emote", 40, 60_000, "rate.emotes");
                String id = op.equals("emote.stop") ? "" : Rules.cosmeticId(Js.str(o, "id", null));
                if (id == null) {
                    throw new Refusal("emote.invalid");
                }
                if (!c.cosmeticsScope.equals("none") && !invisible(me)) {
                    String msg = Js.op("emote").put("uuid", me).put("id", id).toString();
                    for (String t : uuidList(o, "targets", Rules.EMOTE_TARGETS_MAX)) {
                        if (!t.equals(me) && mayShow(c.cosmeticsScope, t, me) && !state.blocked(t, me)) {
                            sendToGame(t, msg);
                        }
                    }
                }
            }
            case "friend.request" -> {
                limit(me + ":friend", 10, 60_000, "rate.friend_requests");
                String name = Js.str(o, "name", "");
                State.User target = null;
                for (State.User u : state.users.values()) {
                    if (u.name.equalsIgnoreCase(name) && (target == null || u.lastSeen > target.lastSeen)) {
                        target = u;
                    }
                }
                if (target == null) {
                    throw new Refusal("friend.unknown_player", Rules.clean(name, 32, false));
                }
                if (target.uuid.equals(me)) {
                    throw new Refusal("friend.self");
                }
                if (friends(me, target.uuid)) {
                    throw new Refusal("friend.already", target.name);
                }
                if (state.blocks.getOrDefault(me, Map.of()).containsKey(target.uuid)) {
                    throw new Refusal("friend.blocked_by_you", target.name);
                }
                // blocked by the target looks exactly like "accepts no requests" (the block stays private)
                String policy = state.settingsOf(target.uuid).requestPolicy;
                boolean theyAsked = state.requests.getOrDefault(target.uuid, Map.of()).containsKey(me);
                if (!theyAsked && (state.blocked(me, target.uuid) || policy.equals("nobody"))) {
                    throw new Refusal("friend.not_accepting", target.name);
                }
                if (!theyAsked && policy.equals("friends_of_friends") && !commonFriend(me, target.uuid)) {
                    throw new Refusal("friend.only_friends_of_friends", target.name);
                }
                if (theyAsked) {
                    befriend(me, target.uuid); // they asked first: accept
                } else {
                    if (friendsOf(me).size() >= Rules.FRIENDS_MAX) {
                        throw new Refusal("friend.list_full", String.valueOf(Rules.FRIENDS_MAX));
                    }
                    Map<String, Long> out = state.requests.computeIfAbsent(me, k -> new HashMap<>());
                    if (out.size() >= 50 && !out.containsKey(target.uuid)) {
                        throw new Refusal("friend.too_many_requests");
                    }
                    out.put(target.uuid, System.currentTimeMillis());
                    changed();
                    sendRequests(me);
                    sendRequests(target.uuid);
                }
            }
            case "friend.accept" -> {
                limit(me + ":change", 60, 60_000, "rate.changes");
                String other = uuidArg(o);
                if (!state.requests.getOrDefault(other, Map.of()).containsKey(me)) {
                    throw new Refusal("friend.no_request");
                }
                befriend(me, other);
            }
            case "friend.decline" -> {
                limit(me + ":change", 60, 60_000, "rate.changes");
                String other = uuidArg(o);
                boolean a = state.requests.getOrDefault(other, new HashMap<>()).remove(me) != null;
                boolean b = state.requests.getOrDefault(me, new HashMap<>()).remove(other) != null;
                if (a || b) {
                    changed();
                    sendRequests(me);
                    sendRequests(other);
                }
            }
            case "party.invite" -> {
                limit(me + ":party", 20, 60_000, "rate.party");
                String other = uuidArg(o);
                if (other.equals(me)) {
                    throw new Refusal("party.self");
                }
                State.User u = state.users.get(other);
                if (u == null) {
                    throw new Refusal("player.unknown");
                }
                PartyRec p = parties.get(partyOf.getOrDefault(me, ""));
                if (p != null && !p.leader.equals(me)) {
                    throw new Refusal("party.leader_invites");
                }
                if (p != null && p.members.contains(other)) {
                    throw new Refusal("party.already_member", u.name);
                }
                // offline, invisible and blocked get the same answer: it must not tell which of them it is
                if (!online.containsKey(other) || hidden(me, other)) {
                    throw new Refusal("party.unavailable", u.name);
                }
                if (p == null) {
                    p = new PartyRec(randomId(12), me);
                    parties.put(p.id, p);
                    partyOf.put(me, p.id);
                }
                if (!p.invited.containsKey(other) && p.members.size() + p.invited.size() >= Rules.PARTY_MAX) {
                    throw new Refusal("party.full", String.valueOf(Rules.PARTY_MAX));
                }
                p.invited.put(other, System.currentTimeMillis());
                sendParty(p);
                sendInvites(other);
            }
            case "party.accept" -> {
                PartyRec p = parties.get(Js.str(o, "id", ""));
                if (p == null || !p.invited.containsKey(me)) {
                    throw new Refusal("party.invite_gone");
                }
                if (p.members.size() >= Rules.PARTY_MAX) {
                    throw new Refusal("party.full", String.valueOf(Rules.PARTY_MAX));
                }
                leaveParty(me);
                p.invited.remove(me);
                p.members.add(me);
                partyOf.put(me, p.id);
                sendParty(p);
                sendInvites(me);
            }
            case "party.decline" -> {
                PartyRec p = parties.get(Js.str(o, "id", ""));
                if (p != null && p.invited.remove(me) != null) {
                    sendInvites(me);
                    if (!dissolveIfAlone(p)) {
                        sendParty(p);
                    }
                }
            }
            case "party.leave" -> {
                if (!leaveParty(me)) {
                    throw new Refusal("party.none");
                }
            }
            case "party.kick" -> {
                String other = uuidArg(o);
                PartyRec p = parties.get(partyOf.getOrDefault(me, ""));
                if (p == null || !p.leader.equals(me)) {
                    throw new Refusal("party.leader_kicks");
                }
                if (other.equals(me)) {
                    throw new Refusal("party.leave_instead");
                }
                if (p.invited.remove(other) != null) {
                    sendInvites(other);
                    if (!dissolveIfAlone(p)) {
                        sendParty(p);
                    }
                } else if (p.members.contains(other)) {
                    leaveParty(other);
                } else {
                    throw new Refusal("party.not_member");
                }
            }
            case "player.card" -> {
                limit(me + ":card", 60, 60_000, "rate.queries");
                String other = uuidArg(o);
                State.User u = state.users.get(other);
                Js.Obj card = Js.obj().put("uuid", other).put("lumora", u != null);
                if (u != null) {
                    card.put("name", u.name);
                }
                Long since = state.friends.getOrDefault(me, Map.of()).get(other);
                card.put("friend", since != null).put("friendSince", since == null ? 0 : since);
                if (since != null || state.settingsOf(other).showBadge && !state.blocked(me, other)) {
                    card.put("rank", rankId(other));
                }
                card.put("request", state.requests.getOrDefault(other, Map.of()).containsKey(me) ? "in"
                        : state.requests.getOrDefault(me, Map.of()).containsKey(other) ? "out" : "");
                if (since != null) {
                    card.put("presence", presence(other).json()); // online state only for friends
                }
                JsonArray shared = new JsonArray();
                for (State.GroupRec g : groupsOf(me)) {
                    if (g.members.containsKey(other)) {
                        shared.add(g.name);
                    }
                }
                card.put("groups", shared);
                PartyRec mine = parties.get(partyOf.getOrDefault(me, ""));
                PartyRec theirs = parties.get(partyOf.getOrDefault(other, ""));
                card.put("blocked", state.blocks.getOrDefault(me, Map.of()).containsKey(other));
                card.put("sameParty", mine != null && mine == theirs);
                card.put("invited", mine != null && mine.invited.containsKey(other));
                if (theirs != null && theirs.invited.containsKey(me)) {
                    card.put("partyInvite", theirs.id);
                }
                reply = Js.op("ok").put("rid", rid).put("card", card.json()).json();
            }
            case "friend.remove" -> {
                limit(me + ":change", 60, 60_000, "rate.changes");
                String other = uuidArg(o);
                Map<String, Long> mine = state.friends.get(me);
                if (mine == null || mine.remove(other) == null) {
                    throw new Refusal("friend.not_friend");
                }
                Map<String, Long> theirs = state.friends.get(other);
                if (theirs != null) {
                    theirs.remove(me);
                }
                changed();
                sendFriends(me);
                sendFriends(other);
            }
            case "group.create" -> {
                limit(me + ":group", 5, 600_000, "rate.groups");
                if (groupsOf(me).size() >= Rules.GROUPS_PER_USER_MAX) {
                    throw new Refusal("group.too_many", String.valueOf(Rules.GROUPS_PER_USER_MAX));
                }
                String name = Rules.clean(Js.str(o, "name", ""), Rules.GROUP_NAME_MAX, false);
                if (name.isEmpty()) {
                    throw new Refusal("group.name_missing");
                }
                State.GroupRec g = new State.GroupRec(randomId(12));
                g.name = name;
                g.description = Rules.clean(Js.str(o, "description", ""), Rules.GROUP_DESCRIPTION_MAX, true);
                g.icon = Rules.icon(Js.str(o, "icon", "circle"));
                g.color = Rules.color(Js.num(o, "color", 0));
                g.owner = me;
                g.created = System.currentTimeMillis();
                g.roles.put(Role.OWNER, new Role(Role.OWNER, "Owner", "crown", 0xF5B342, true));
                g.roles.put(Role.MEMBER, new Role(Role.MEMBER, "Mitglied", "circle", 0x98A1AD, false));
                g.members.put(me, new State.MemberRec(Role.OWNER, g.created));
                state.groups.put(g.id, g);
                markJoined(me, g);
                changed();
                sendGroup(g);
                sendConv(me, Conv.group(g.id));
                reply = Js.op("ok").put("rid", rid).put("id", g.id).json();
            }
            case "group.update" -> {
                limit(me + ":groupedit", 60, 60_000, "rate.changes");
                State.GroupRec g = groupArg(o, me);
                if (!manages(g, me)) {
                    throw new Refusal("group.manage_edit");
                }
                String name = Rules.clean(Js.str(o, "name", g.name), Rules.GROUP_NAME_MAX, false);
                if (!name.isEmpty()) {
                    g.name = name;
                }
                g.description = Rules.clean(Js.str(o, "description", g.description), Rules.GROUP_DESCRIPTION_MAX, true);
                g.icon = Rules.icon(Js.str(o, "icon", g.icon));
                g.color = Rules.color(Js.num(o, "color", g.color));
                changed();
                sendGroup(g);
            }
            case "group.delete" -> {
                limit(me + ":groupedit", 60, 60_000, "rate.changes");
                State.GroupRec g = groupArg(o, me);
                if (!g.owner.equals(me)) {
                    throw new Refusal("group.owner_delete");
                }
                deleteGroup(g);
            }
            case "group.add" -> {
                limit(me + ":groupedit", 60, 60_000, "rate.changes");
                State.GroupRec g = groupArg(o, me);
                String target = uuidArg(o);
                if (!manages(g, me)) {
                    throw new Refusal("group.manage_add");
                }
                if (!friends(me, target)) {
                    throw new Refusal("group.friends_only");
                }
                if (g.members.containsKey(target)) {
                    throw new Refusal("group.already_member", profile(target).name);
                }
                if (g.members.size() >= Rules.GROUP_MEMBERS_MAX) {
                    throw new Refusal("group.full", String.valueOf(Rules.GROUP_MEMBERS_MAX));
                }
                if (groupsOf(target).size() >= Rules.GROUPS_PER_USER_MAX) {
                    throw new Refusal("group.player_in_too_many", profile(target).name);
                }
                g.members.put(target, new State.MemberRec(Role.MEMBER, System.currentTimeMillis()));
                markJoined(target, g);
                changed();
                sendGroup(g);
                sendConv(target, Conv.group(g.id));
                notice(target, "group.notice.added", c.profile.name, g.name);
            }
            case "group.kick" -> {
                limit(me + ":groupedit", 60, 60_000, "rate.changes");
                State.GroupRec g = groupArg(o, me);
                String target = uuidArg(o);
                if (!manages(g, me)) {
                    throw new Refusal("group.manage_kick");
                }
                if (!g.members.containsKey(target) || target.equals(me)) {
                    throw new Refusal("group.not_possible");
                }
                if (target.equals(g.owner) || (manages(g, target) && !me.equals(g.owner))) {
                    throw new Refusal("group.owner_kicks_managers");
                }
                removeMember(g, target);
                notice(target, "group.notice.kicked", g.name);
            }
            case "group.leave" -> {
                limit(me + ":groupedit", 60, 60_000, "rate.changes");
                State.GroupRec g = groupArg(o, me);
                removeMember(g, me);
            }
            case "group.role.save" -> {
                limit(me + ":groupedit", 60, 60_000, "rate.changes");
                State.GroupRec g = groupArg(o, me);
                if (!g.owner.equals(me)) {
                    throw new Refusal("group.role_edit");
                }
                JsonObject r = Js.obj(o, "role");
                String name = Rules.clean(Js.str(r, "name", ""), Rules.ROLE_NAME_MAX, false);
                if (name.isEmpty()) {
                    throw new Refusal("group.role_name_missing");
                }
                String id = Js.str(r, "id", null);
                if (id == null) {
                    if (g.roles.size() >= Rules.ROLES_MAX) {
                        throw new Refusal("group.too_many_roles", String.valueOf(Rules.ROLES_MAX));
                    }
                    id = randomId(8);
                } else if (!g.roles.containsKey(id)) {
                    throw new Refusal("group.role_not_found");
                }
                boolean manage = id.equals(Role.OWNER) || Js.bool(r, "manage", false);
                g.roles.put(id, new Role(id, name, Rules.icon(Js.str(r, "icon", "circle")), Rules.color(Js.num(r, "color", 0)), manage));
                changed();
                sendGroup(g);
                reply = Js.op("ok").put("rid", rid).put("id", id).json();
            }
            case "group.role.delete" -> {
                limit(me + ":groupedit", 60, 60_000, "rate.changes");
                State.GroupRec g = groupArg(o, me);
                String id = Js.str(o, "roleId", "");
                if (!g.owner.equals(me)) {
                    throw new Refusal("group.role_delete");
                }
                if (id.equals(Role.OWNER) || id.equals(Role.MEMBER) || g.roles.remove(id) == null) {
                    throw new Refusal("group.role_fixed");
                }
                for (State.MemberRec m : g.members.values()) {
                    if (m.role.equals(id)) {
                        m.role = Role.MEMBER;
                    }
                }
                changed();
                sendGroup(g);
            }
            case "group.member.role" -> {
                limit(me + ":groupedit", 60, 60_000, "rate.changes");
                State.GroupRec g = groupArg(o, me);
                String target = uuidArg(o);
                String roleId = Js.str(o, "roleId", "");
                State.MemberRec m = g.members.get(target);
                Role role = g.roles.get(roleId);
                if (m == null || role == null) {
                    throw new Refusal("group.role_missing");
                }
                if (roleId.equals(Role.OWNER)) {
                    if (!g.owner.equals(me) || target.equals(me)) {
                        throw new Refusal("group.owner_transfer");
                    }
                    g.members.get(me).role = Role.MEMBER;
                    m.role = Role.OWNER;
                    g.owner = target;
                } else {
                    if (target.equals(g.owner)) {
                        throw new Refusal("group.owner_keeps_role");
                    }
                    boolean owner = g.owner.equals(me);
                    if (!owner && (!manages(g, me) || role.manage || manages(g, target))) {
                        throw new Refusal("group.role_owner_only");
                    }
                    m.role = roleId;
                }
                changed();
                sendGroup(g);
            }
            case "conv.mute" -> {
                limit(me + ":change", 60, 60_000, "rate.changes");
                String conv = convArg(o, me);
                Set<String> set = state.muted.computeIfAbsent(me, k -> new HashSet<>());
                if (Js.bool(o, "muted", false)) {
                    set.add(conv);
                } else {
                    set.remove(conv);
                }
                changed();
                sendConv(me, conv);
            }
            case "block" -> {
                limit(me + ":block", 30, 60_000, "rate.changes");
                String other = uuidArg(o);
                State.User u = state.users.get(other);
                if (u == null) {
                    throw new Refusal("player.unknown");
                }
                if (other.equals(me)) {
                    throw new Refusal("block.self");
                }
                state.blocks.computeIfAbsent(me, k -> new HashMap<>()).putIfAbsent(other, System.currentTimeMillis());
                // a block ends the friendship and every open request in both directions
                boolean wereFriends = state.friends.getOrDefault(me, new HashMap<>()).remove(other) != null;
                state.friends.getOrDefault(other, new HashMap<>()).remove(me);
                boolean requests = state.requests.getOrDefault(me, new HashMap<>()).remove(other) != null;
                requests |= state.requests.getOrDefault(other, new HashMap<>()).remove(me) != null;
                endPartyWith(me, other);
                changed();
                audit(me, "block", other, null);
                if (wereFriends) {
                    sendFriends(me);
                    sendFriends(other);
                }
                if (requests) {
                    sendRequests(me);
                    sendRequests(other);
                }
                sendSettings(me);
                cosmeticsChanged(me);
                cosmeticsChanged(other);
                badgeChanged(me);
                badgeChanged(other);
            }
            case "unblock" -> {
                String other = uuidArg(o);
                if (state.blocks.getOrDefault(me, new HashMap<>()).remove(other) == null) {
                    throw new Refusal("block.not_blocked");
                }
                changed();
                audit(me, "unblock", other, null);
                sendSettings(me);
                cosmeticsChanged(me);
                cosmeticsChanged(other);
                badgeChanged(me);
                badgeChanged(other);
            }
            case "settings.set" -> {
                limit(me + ":settings", 30, 60_000, "rate.changes");
                String policy = Js.str(o, "requestPolicy", null);
                String mode = Js.str(o, "presenceMode", null);
                if (o.has("requestPolicy") && (policy == null || !State.REQUEST_POLICIES.contains(policy))
                        || o.has("presenceMode") && (mode == null || !State.PRESENCE_MODES.contains(mode))) {
                    throw new Refusal("settings.invalid"); // never guess a setting that protects somebody
                }
                Presence before = presence(me);
                boolean hiddenBefore = invisible(me);
                State.Settings s = state.editSettings(me);
                if (policy != null) {
                    s.requestPolicy = policy;
                }
                if (mode != null) {
                    s.presenceMode = mode;
                }
                boolean badgeBefore = s.showBadge;
                if (o.has("showBadge")) {
                    s.showBadge = Js.bool(o, "showBadge", true);
                }
                s.updated = System.currentTimeMillis();
                changed();
                audit(me, "settings", null, "requests=" + s.requestPolicy + " status=" + s.presenceMode + " badge=" + s.showBadge);
                presenceChanged(me, before);
                if (hiddenBefore != invisible(me)) {
                    visibilityChanged(me);
                } else if (badgeBefore != s.showBadge && !invisible(me)) {
                    badgeChanged(me);
                }
                sendSettings(me);
            }
            case "msg.edit" -> {
                limit(me + ":msgedit", 20, 60_000, "rate.changes");
                String conv = convArg(o, me);
                if (Conv.isDm(conv) && !friends(me, Conv.other(conv, me))) {
                    throw new Refusal("msg.friends_only"); // a new text is as good as a new message
                }
                String text = Rules.clean(Js.str(o, "text", ""), Rules.MESSAGE_MAX, true);
                if (text.isEmpty()) {
                    throw new Refusal("msg.empty");
                }
                ChatMessage m = changeMessage(me, conv, Js.num(o, "id", -1), old -> {
                    if (!old.sender.equals(me) || old.deleted) {
                        throw new Refusal("msg.edit_own_only");
                    }
                    return old.edited(text, System.currentTimeMillis());
                });
                confirmUpdate(c, m, rid);
                return;
            }
            case "msg.delete" -> {
                limit(me + ":msgedit", 20, 60_000, "rate.changes");
                String conv = convArg(o, me);
                ChatMessage m = changeMessage(me, conv, Js.num(o, "id", -1), old -> {
                    if (!old.sender.equals(me)) {
                        throw new Refusal("msg.delete_own_only");
                    }
                    return old.deleted ? old : old.removed(System.currentTimeMillis());
                });
                confirmUpdate(c, m, rid);
                return;
            }
            case "msg.search" -> {
                limit(me + ":msgsearch", 30, 60_000, "rate.queries");
                String q = Rules.clean(Js.str(o, "q", ""), 64, false).toLowerCase(java.util.Locale.ROOT);
                if (q.length() < 2) {
                    throw new Refusal("msg.search_short");
                }
                String only = Js.str(o, "conv", "");
                List<ChatMessage> hits = new ArrayList<>();
                for (Map.Entry<String, ArrayDeque<ChatMessage>> e : state.messages.entrySet()) {
                    if ((!only.isEmpty() && !only.equals(e.getKey())) || !canRead(me, e.getKey())) {
                        continue;
                    }
                    long since = readableSince(me, e.getKey());
                    for (ChatMessage m : e.getValue()) {
                        if (!m.deleted && m.at >= since && m.text.toLowerCase(java.util.Locale.ROOT).contains(q)) {
                            hits.add(m);
                        }
                    }
                }
                hits.sort(Comparator.comparingLong((ChatMessage m) -> m.id).reversed());
                reply = Js.op("ok").put("rid", rid).put("messages", Js.array(hits.subList(0, Math.min(50, hits.size())), ChatMessage::json)).json();
            }
            case "msg.send" -> {
                sendMessage(c, o, rid);
                return;
            }
            case "msg.history" -> {
                limit(me + ":msghistory", 240, 60_000, "rate.queries");
                String conv = convArg(o, me);
                long since = readableSince(me, conv);
                long before = Js.num(o, "before", 0);
                int max = (int) Math.max(1, Math.min(100, Js.num(o, "limit", Rules.HISTORY_PAGE)));
                ArrayDeque<ChatMessage> q = state.messages.getOrDefault(conv, new ArrayDeque<>());
                ArrayDeque<ChatMessage> page = new ArrayDeque<>();
                Iterator<ChatMessage> it = q.descendingIterator();
                boolean more = false;
                while (it.hasNext()) {
                    ChatMessage m = it.next();
                    if (before > 0 && m.id >= before) {
                        continue;
                    }
                    if (m.at < since) {
                        break;
                    }
                    if (page.size() >= max) {
                        more = true;
                        break;
                    }
                    page.addFirst(m);
                }
                c.conn.send(Js.op("history").put("conv", conv).put("messages", Js.array(new ArrayList<>(page), ChatMessage::json))
                        .put("complete", !more).toString());
            }
            case "msg.read" -> {
                String conv = Js.str(o, "conv", "");
                if (!canRead(me, conv)) {
                    return;
                }
                ArrayDeque<ChatMessage> q = state.messages.get(conv);
                long newest = q == null || q.isEmpty() ? 0 : q.peekLast().id;
                long id = Math.min(Js.num(o, "id", 0), newest);
                Map<String, Long> mine = state.reads.computeIfAbsent(me, k -> new HashMap<>());
                if (id <= mine.getOrDefault(conv, 0L)) {
                    sendConv(me, conv);
                    return;
                }
                if (invisible(me)) {
                    // others see the mark once the player is visible again
                    shownReads.computeIfAbsent(me, k -> new HashMap<>()).putIfAbsent(conv, mine.getOrDefault(conv, 0L));
                }
                mine.put(conv, id);
                changed();
                for (String p : invisible(me) ? List.of(me) : participants(conv)) {
                    sendConv(p, conv);
                }
                return;
            }
            default -> throw new Refusal("request.unknown", Rules.clean(op, 32, false));
        }
        if (rid >= 0) {
            String msg = reply != null ? reply.toString() : Js.op("ok").put("rid", rid).toString();
            if (changes != changesBefore) {
                whenStored(() -> c.conn.send(msg));
            } else {
                c.conn.send(msg);
            }
        }
    }

    private static void ok(Client c, long rid) {
        if (rid >= 0) {
            c.conn.send(Js.op("ok").put("rid", rid).toString());
        }
    }

    /** Once it is stored: tells everybody who sees the message that it was edited or deleted, and confirms it. */
    private void confirmUpdate(Client c, ChatMessage m, long rid) {
        Runnable then = () -> {
            String msg = Js.op("msg.update").put("message", m.json()).toString();
            for (String p : participants(m.conv)) {
                if (m.at >= readableSince(p, m.conv)) {
                    sendTo(p, msg);
                }
            }
            ok(c, rid);
        };
        whenStored(0, then, then);
    }

    /** Ends what {@code me} and {@code other} share in parties: invitations in both directions and a common party. */
    private void endPartyWith(String me, String other) {
        for (PartyRec p : List.copyOf(parties.values())) {
            String invited = p.leader.equals(me) ? other : p.leader.equals(other) ? me : null;
            if (invited != null && p.invited.remove(invited) != null) {
                sendInvites(invited);
                if (!dissolveIfAlone(p)) {
                    sendParty(p);
                }
            }
        }
        PartyRec shared = parties.get(partyOf.getOrDefault(me, ""));
        if (shared != null && shared.members.contains(other)) {
            leaveParty(shared.leader.equals(me) ? other : me);
        }
    }

    /** The player became invisible (others see what they would see if the player went offline) or visible again. */
    private void visibilityChanged(String uuid) {
        badgeChanged(uuid);
        cosmeticsChanged(uuid);
        if (invisible(uuid)) {
            dropInvites(uuid);
            sendInvites(uuid);
            return;
        }
        if (hiddenRenames.remove(uuid)) {
            nameChanged(uuid);
        }
        Map<String, Long> shown = shownReads.remove(uuid);
        if (shown != null) {
            for (String conv : shown.keySet()) {
                for (String p : participants(conv)) {
                    if (!p.equals(uuid)) {
                        sendConv(p, conv);
                    }
                }
            }
        }
    }

    private void sendMessage(Client c, JsonObject o, long rid) {
        String me = c.profile.uuid;
        String conv = Js.str(o, "conv", "");
        String nonce = Js.str(o, "nonce", "");
        if (!NONCE.matcher(nonce).matches()) {
            nonce = "";
        }
        if (Conv.isDm(conv)) {
            String other = Conv.other(conv, me);
            if (other == null) {
                throw new Refusal("conv.not_found");
            }
            if (!friends(me, other)) {
                throw new Refusal("msg.friends_only");
            }
        } else if (!canRead(me, conv)) {
            throw new Refusal("conv.not_found");
        }
        String own = nonce;
        Long dup = nonce.isEmpty() ? null : state.nonces.getOrDefault(me, new LinkedHashMap<>()).get(nonce);
        if (dup != null) {
            // repeated after a reconnect: confirm the stored message again
            whenStored(dup, () -> {
                for (ChatMessage m : state.messages.getOrDefault(conv, new ArrayDeque<>())) {
                    if (m.id == dup) {
                        c.conn.send(Js.op("msg").put("message", m.json()).put("nonce", own).toString());
                    }
                }
                ok(c, rid);
            }, () -> c.conn.send(error(rid, "server.internal")));
            return;
        }
        limit(me + ":msg", messageBurst, 10_000, "rate.messages", String.valueOf(messageBurst));
        String text = Rules.clean(Js.str(o, "text", ""), Rules.MESSAGE_MAX, true);
        if (text.isEmpty()) {
            throw new Refusal("msg.empty");
        }
        ChatMessage m = new ChatMessage(state.nextMessageId++, conv, me, text, System.currentTimeMillis());
        ArrayDeque<ChatMessage> q = state.messages.computeIfAbsent(conv, k -> new ArrayDeque<>());
        q.addLast(m);
        while (q.size() > Rules.HISTORY_KEPT) {
            q.removeFirst();
        }
        try {
            store.append(m, nonce.isEmpty() ? null : nonce);
        } catch (IOException e) {
            q.remove(m);
            throw new UncheckedIOException(e); // nothing was sent, the client may try again
        }
        if (!nonce.isEmpty()) {
            state.nonce(me, nonce, m.id);
        }
        state.reads.computeIfAbsent(me, k -> new HashMap<>()).put(conv, m.id);
        Map<String, Long> shown = shownReads.get(me);
        if (shown != null) {
            shown.remove(conv); // whoever writes shows that they read
        }
        changed();
        whenStored(m.id, () -> {
            deliver(m, own);
            ok(c, rid);
        }, () -> {
            ArrayDeque<ChatMessage> all = state.messages.get(conv);
            if (all != null) {
                all.remove(m);
            }
            if (!own.isEmpty()) {
                state.nonces.getOrDefault(me, new LinkedHashMap<>()).remove(own);
            }
            c.conn.send(error(rid, "server.internal"));
        });
    }

    /** A stored message to everybody in the conversation. */
    private void deliver(ChatMessage m, String nonce) {
        String conv = m.conv;
        String me = m.sender;
        String withNonce = Js.op("msg").put("message", m.json()).put("nonce", nonce.isEmpty() ? null : nonce).toString();
        String plain = Js.op("msg").put("message", m.json()).toString();
        for (String p : participants(conv)) {
            sendTo(p, p.equals(me) ? withNonce : plain);
            sendConv(p, conv);
        }
    }

    // ------------------------------------------------------------------ parties (in memory only)

    /** A party; ends when its last member leaves or the leader is left alone without open invitations. */
    private static final class PartyRec {
        final String id;
        String leader;
        final LinkedHashSet<String> members = new LinkedHashSet<>();
        final LinkedHashMap<String, Long> invited = new LinkedHashMap<>();

        PartyRec(String id, String leader) {
            this.id = id;
            this.leader = leader;
            members.add(leader);
        }
    }

    /** How long a party invitation stays open (shortened by tests). */
    static long partyInviteMs = 300_000;
    private final Map<String, PartyRec> parties = new HashMap<>();
    private final Map<String, String> partyOf = new HashMap<>();

    private JsonObject partyJson(String uuid) {
        PartyRec p = parties.get(partyOf.getOrDefault(uuid, ""));
        return p == null ? null : party(p).json();
    }

    private Party party(PartyRec p) {
        List<Profile> members = new ArrayList<>();
        for (String m : p.members) {
            members.add(profile(m));
        }
        List<Profile> invited = new ArrayList<>();
        for (String m : p.invited.keySet()) {
            invited.add(profile(m));
        }
        return new Party(p.id, p.leader, members, invited);
    }

    private JsonArray invitesJson(String uuid) {
        List<PartyInvite> l = new ArrayList<>();
        for (PartyRec p : parties.values()) {
            Long at = p.invited.get(uuid);
            if (at != null) {
                l.add(new PartyInvite(p.id, profile(p.leader), p.members.size(), at));
            }
        }
        l.sort(Comparator.comparingLong(i -> -i.at));
        return Js.array(l, PartyInvite::json);
    }

    private void sendParty(PartyRec p) {
        String msg = Js.op("party").put("party", party(p).json()).toString();
        for (String m : p.members) {
            sendTo(m, msg);
        }
    }

    private void sendInvites(String uuid) {
        sendTo(uuid, Js.op("party.invites").put("invites", invitesJson(uuid)).toString());
    }

    /** Takes {@code uuid} out of its party; the next member leads if the leader left. False if not in a party. */
    private boolean leaveParty(String uuid) {
        PartyRec p = parties.get(partyOf.getOrDefault(uuid, ""));
        if (p == null) {
            return false;
        }
        partyOf.remove(uuid);
        p.members.remove(uuid);
        sendTo(uuid, Js.op("party").toString());
        if (p.members.isEmpty()) {
            dissolve(p);
            return true;
        }
        if (p.leader.equals(uuid)) {
            p.leader = p.members.iterator().next();
        }
        if (!dissolveIfAlone(p)) {
            sendParty(p);
        }
        return true;
    }

    /** A leader alone without open invitations: the party ends. */
    private boolean dissolveIfAlone(PartyRec p) {
        if (p.members.size() > 1 || !p.invited.isEmpty()) {
            return false;
        }
        for (String m : p.members) {
            partyOf.remove(m);
            sendTo(m, Js.op("party").toString());
        }
        dissolve(p);
        return true;
    }

    private void dissolve(PartyRec p) {
        parties.remove(p.id);
        List<String> invited = new ArrayList<>(p.invited.keySet());
        p.invited.clear();
        for (String i : invited) {
            sendInvites(i);
        }
    }

    /** A player went offline: invitations to them end. */
    private void dropInvites(String uuid) {
        for (PartyRec p : new ArrayList<>(parties.values())) {
            if (p.invited.remove(uuid) != null && !dissolveIfAlone(p)) {
                sendParty(p);
            }
        }
    }

    synchronized void pruneInvites() {
        long now = System.currentTimeMillis();
        for (PartyRec p : new ArrayList<>(parties.values())) {
            List<String> expired = new ArrayList<>();
            p.invited.forEach((u, at) -> {
                if (now - at > partyInviteMs) {
                    expired.add(u);
                }
            });
            if (expired.isEmpty()) {
                continue;
            }
            expired.forEach(p.invited::remove);
            expired.forEach(this::sendInvites);
            if (!dissolveIfAlone(p)) {
                sendParty(p);
            }
        }
    }

    /** {@code a} accepts the request of {@code b}. */
    private void befriend(String a, String b) {
        if (friendsOf(a).size() >= Rules.FRIENDS_MAX) {
            throw new Refusal("friend.list_full", String.valueOf(Rules.FRIENDS_MAX));
        }
        if (friendsOf(b).size() >= Rules.FRIENDS_MAX) {
            throw new Refusal("friend.their_list_full", profile(b).name);
        }
        long now = System.currentTimeMillis();
        Map<String, Long> ra = state.requests.get(a);
        if (ra != null) {
            ra.remove(b);
        }
        Map<String, Long> rb = state.requests.get(b);
        if (rb != null) {
            rb.remove(a);
        }
        state.friends.computeIfAbsent(a, k -> new HashMap<>()).put(b, now);
        state.friends.computeIfAbsent(b, k -> new HashMap<>()).put(a, now);
        changed();
        for (String x : List.of(a, b)) {
            sendFriends(x);
            sendRequests(x);
            sendConv(x, Conv.dm(a, b));
        }
    }

    /** New members only count messages after joining as unread. */
    private void markJoined(String uuid, State.GroupRec g) {
        ArrayDeque<ChatMessage> q = state.messages.get(Conv.group(g.id));
        long last = q == null || q.isEmpty() ? 0 : q.peekLast().id;
        state.reads.computeIfAbsent(uuid, k -> new HashMap<>()).put(Conv.group(g.id), last);
    }

    private void removeMember(State.GroupRec g, String uuid) {
        g.members.remove(uuid);
        String conv = Conv.group(g.id);
        Map<String, Long> r = state.reads.get(uuid);
        if (r != null) {
            r.remove(conv);
        }
        Set<String> mu = state.muted.get(uuid);
        if (mu != null) {
            mu.remove(conv);
        }
        sendTo(uuid, Js.op("group.removed").put("id", g.id).toString());
        if (g.members.isEmpty()) {
            deleteGroup(g);
            return;
        }
        if (uuid.equals(g.owner)) {
            // hand over to the longest-serving managing member, else the longest-serving member
            String next = null;
            for (Map.Entry<String, State.MemberRec> m : g.members.entrySet()) {
                Role role = g.roles.get(m.getValue().role);
                if (role != null && role.manage) {
                    next = m.getKey();
                    break;
                }
            }
            if (next == null) {
                next = g.members.keySet().iterator().next();
            }
            g.owner = next;
            g.members.get(next).role = Role.OWNER;
            notice(next, "group.notice.owner", g.name);
        }
        changed();
        sendGroup(g);
    }

    private void deleteGroup(State.GroupRec g) {
        String conv = Conv.group(g.id);
        state.groups.remove(g.id);
        state.messages.remove(conv);
        for (Map<String, Long> r : state.reads.values()) {
            r.remove(conv);
        }
        for (Set<String> m : state.muted.values()) {
            m.remove(conv);
        }
        try {
            store.deleteConversation(conv);
        } catch (IOException e) {
            Log.warn("Deleting messages of group failed: " + e);
        }
        changed();
        String msg = Js.op("group.removed").put("id", g.id).toString();
        for (String m : g.members.keySet()) {
            sendTo(m, msg);
        }
    }
}
