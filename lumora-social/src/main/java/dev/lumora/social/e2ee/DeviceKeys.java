package dev.lumora.social.e2ee;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialText;

import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The keys of this device for a {@link SocialClient}: signs the device in, keeps enough key packages on the server and
 * watches whether friends still have the identity that is remembered. The encrypted chats of this device are {@link #chats()}.
 * <p>
 * The library is only called on the thread of this class. {@link #status()} and {@link #contact} are ready values for
 * views. The own identity is managed by the launcher alone: the game reports a change and never accepts it.
 */
public final class DeviceKeys implements AutoCloseable {
    /** Named by both sides that know keys. */
    public static final String CAP = "e2ee.keys";
    /** Packages the server keeps for a device, and when it wants new ones. */
    static final int PACKAGES = 50;
    /** With more private parts than this on the disk something asks without end. */
    static final int PACKAGES_KEPT = 1000;
    /** So much Base64 in one message, well below the limits of the server. */
    private static final int MESSAGE_MAX = 40_000;
    private static final long REFILL_GAP_MS = 60_000;
    /** Between two questions about friends after the login. */
    private static final long WATCH_GAP_MS = 300;
    private static final long WATCH_SLOW_MS = 60_000;
    /** Another device may have been quicker with a new list than an answer on its way. */
    private static final long AGAIN_MS = 2_000;

    public enum State {
        /** The library is being loaded. */
        LOADING,
        /** No keys in this game ({@link Status#reason}). */
        OFF,
        OFFLINE,
        /** The server knows no keys. */
        OLD_SERVER,
        /** The account has no identity yet; the launcher sets it up. */
        NO_IDENTITY,
        SIGNING_IN,
        /** This device is not (or no longer) in the list of the account. */
        NOT_APPROVED,
        /** The server shows another identity of the account than the remembered one, or none any more. */
        CHANGED,
        FAILED,
        READY
    }

    /**
     * @param reason   only with {@link State#OFF}
     * @param resetDue when somebody's request for a new identity of this account takes effect (epoch milliseconds), 0: none
     */
    public record Status(State state, Library.Reason reason, long resetDue) {
    }

    /** What the last answer of the server about a player was worth. */
    public enum Trust {
        /** The player has no keys, or this account may not know them. */
        NONE,
        /** As {@link #NONE}, but an identity of the player is remembered. */
        MISSING,
        KNOWN,
        /** Another identity than before that the player here has not accepted. */
        CHANGED,
        /** The known identity again after another one; the player has to decide which one stays. */
        BACK,
        /** Older than what is remembered; not used. */
        ROLLBACK,
        /** Not signed by the player; not used. */
        INVALID;

        /** To be told to the player. */
        public boolean warns() {
            return this == CHANGED || this == BACK || this == ROLLBACK || this == INVALID;
        }
    }

    /**
     * @param verified only while the server shows the identity that was compared
     * @param number   the safety number with the newest identity (60 digits), "" when the server shows none that counts; with
     *                 {@link Trust#BACK} it belongs to the identity in between, not to the one the server shows
     */
    public record Contact(Trust trust, boolean verified, boolean wasVerified, String number) {
    }

    /** Where the library comes from. */
    public interface Source {
        /** Slow; called once. */
        DeviceStore open() throws Library.Unavailable;
    }

    /** What this class needs of the connection. */
    public interface Link {
        CompletableFuture<JsonObject> call(Js.Obj body);

        /** A status or a contact is different now. */
        void changed();

        /** Something about the keys of {@code uuid} the player has to know ({@link Trust#warns}). */
        void warn(String uuid, Trust what);

        /** Somebody asked for a new identity of the own account that takes effect at {@code due}. */
        void resetRequested(long due);
    }

    private final Source source;
    private final Chats chats = new Chats(this);
    /** The server of this connection knows encrypted chats. */
    private boolean chatting;
    private final ScheduledThreadPoolExecutor thread;
    private final CountDownLatch loaded = new CountDownLatch(1);
    private final Map<String, Contact> contacts = new ConcurrentHashMap<>();
    private volatile Link link;
    private volatile Status status = new Status(State.LOADING, null, 0);
    /** Counts the connections; what belongs to an older one is dropped. */
    private final AtomicInteger session = new AtomicInteger();
    private volatile boolean started;
    private volatile boolean closed;
    /** Set once, before {@link #loaded}; its methods only on the thread. */
    private volatile DeviceStore store;

    // only on the thread
    private String self;
    private byte[] challenge;
    /** The connection for which packages are on their way, 0: none. */
    private int refilling;
    private long nextRefill = millis();
    /** {@code keys.low} came before the answer that this device is signed in; -1: no. */
    private long lowBefore = -1;
    private final Deque<String> watch = new ArrayDeque<>();

    public DeviceKeys(Source source) {
        this.source = source;
        this.thread = new ScheduledThreadPoolExecutor(1, r -> {
            // room for the parsers of the library: running out of stack in native code ends the game
            Thread t = new Thread(null, r, "lumora-social-keys", 4L << 20);
            t.setDaemon(true);
            return t;
        });
        thread.setRemoveOnCancelPolicy(true);
    }

    private static long millis() {
        return System.nanoTime() / 1_000_000;
    }

    // ------------------------------------------------------------------ for the client

    public void attach(Link l) {
        link = l;
    }

    public Chats chats() {
        return chats;
    }

    /** Loads the library in the background; once. */
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        later(this::load);
    }

    private void load() {
        try {
            store = source.open();
            set(State.OFFLINE);
            chats.loaded();
        } catch (Library.Unavailable e) {
            off(e.reason);
        } catch (RuntimeException | LinkageError e) {
            off(Library.Reason.FAILED);
        } finally {
            loaded.countDown();
        }
    }

    /** Whether there are keys for this account; waits at most {@code millis} for the library. Not on a thread of the game. */
    public boolean ready(String account, long millis) throws InterruptedException {
        if (!started || !loaded.await(millis, TimeUnit.MILLISECONDS) || closed) {
            return false;
        }
        DeviceStore s = store;
        if (s == null) {
            return false;
        }
        if (!s.account().equals(account)) {
            off(Library.Reason.ACCOUNT);
            return false;
        }
        return true;
    }

    /**
     * Logged in with {@link #CAP}.
     *
     * @param e2ee    what {@code welcome} says about keys, null from a server that knows none
     * @param friends whose remembered identities are looked at
     * @param chat    the server knows encrypted chats
     */
    public void connected(JsonObject e2ee, String account, List<String> friends, boolean chat) {
        int s = session.incrementAndGet();
        later(() -> {
            if (s == session.get()) {
                chatting = chat;
                welcome(e2ee, account, friends, s);
            }
        });
    }

    public void disconnected() {
        session.incrementAndGet();
        later(() -> {
            watch.clear();
            challenge = null;
            chats.disconnected();
            if (store != null && status.state != State.OFF) {
                status(new Status(State.OFFLINE, null, 0));
            }
        });
    }

    /** {@code identity.changed}: a friend has another list. */
    public void changed(String uuid, JsonElement identity) {
        int s = session.get();
        later(() -> {
            if (s == session.get() && self != null && !uuid.equals(self)) {
                received(uuid, identity, s, true);
            }
        });
    }

    /** {@code device.changed}: the own account has another list; this device may just have been approved. */
    public void ownChanged(JsonElement identity) {
        int s = session.get();
        later(() -> {
            if (s == session.get() && self != null) {
                own(identity, s);
            }
        });
    }

    /** {@code keys.low} */
    public void low(long count) {
        int s = session.get();
        later(() -> refill(count, s));
    }

    /** {@code identity.reset}; 0: no longer. */
    public void reset(long due) {
        int s = session.get();
        later(() -> {
            if (s == session.get()) {
                resetDue(due);
            }
        });
    }

    @Override
    public void close() {
        closed = true;
        session.incrementAndGet();
        later(() -> {
            DeviceStore s = store;
            if (s != null) {
                try {
                    s.close();
                } catch (RuntimeException | LinkageError e) {
                    // the game ends anyway
                }
            }
            thread.shutdownNow();
        });
    }

    // ------------------------------------------------------------------ for views, on any thread

    public Status status() {
        return status;
    }

    /** What is known about a player, null until {@link #look} got an answer. */
    public Contact contact(String uuid) {
        return contacts.get(uuid);
    }

    /** Asks the server for the identity of a player. */
    public void look(String uuid) {
        int s = session.get();
        later(() -> {
            if (s == session.get() && self != null && !uuid.equals(self)) {
                ask(uuid, s, true);
            }
        });
    }

    /**
     * Remembers that the players compared {@code number}, or that they no longer trust it. Fails when the number is another
     * one by now: only what was on the screen can have been compared.
     */
    public CompletableFuture<Void> verify(String uuid, String number, boolean verified) {
        return confirm(uuid, number, true, s -> s.verified(uuid, verified));
    }

    /** The player knows that this identity is new and goes on without comparing. */
    public CompletableFuture<Void> accept(String uuid, String number) {
        return confirm(uuid, number, true, s -> s.accept(uuid));
    }

    /** The player refuses the new identity {@code number} belongs to and stays with the one that was known. */
    public CompletableFuture<Void> keep(String uuid, String number) {
        return confirm(uuid, number, false, s -> s.keep(uuid));
    }

    private interface Decision {
        void apply(DeviceStore s) throws E2eeException;
    }

    /** @param newest whether the newest identity is the one that counts afterwards */
    private CompletableFuture<Void> confirm(String uuid, String number, boolean newest, Decision d) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        boolean queued = later(() -> {
            DeviceStore s = store;
            Contact c = contacts.get(uuid);
            if (s == null || c == null || uuid.equals(s.account())) {
                done.completeExceptionally(client("keys_failed"));
                return;
            }
            try {
                if (c.number.isEmpty() || !number.equals(s.safetyNumber(uuid))) {
                    throw new E2eeException("not_trusted");
                }
                d.apply(s);
                show(uuid, switch (c.trust) { // what the server showed last is now the right identity or a refused one
                    case CHANGED -> newest ? Trust.KNOWN : Trust.ROLLBACK;
                    case BACK -> newest ? Trust.ROLLBACK : Trust.KNOWN;
                    default -> c.trust;
                });
                chats.trusted(uuid);
                done.complete(null);
            } catch (E2eeException e) {
                boolean other = e.code.equals("not_trusted");
                if (other) {
                    show(uuid, c.trust); // the player has to look at the new number himself
                }
                done.completeExceptionally(other ? client("keys_changed") : client("keys_failed"));
            } catch (RuntimeException | LinkageError e) {
                done.completeExceptionally(client("keys_failed"));
            }
        });
        if (!queued) {
            done.completeExceptionally(client("keys_failed"));
        }
        return done;
    }

    private static SocialClient.SocialException client(String code) {
        return new SocialClient.SocialException(new SocialText("client." + code, List.of(), "client." + code));
    }

    // ------------------------------------------------------------------ on the thread

    boolean later(Runnable r) {
        return later(r, 0);
    }

    boolean later(Runnable r, long millis) {
        try {
            thread.schedule(r, millis, TimeUnit.MILLISECONDS);
            return true;
        } catch (RejectedExecutionException e) {
            return false; // closed
        }
    }

    /** Only on the thread. */
    DeviceStore store() throws E2eeException {
        DeviceStore s = store;
        if (s == null || closed) {
            throw new E2eeException("unavailable");
        }
        return s;
    }

    /** The newest list of a player is needed, on the thread. */
    void check(String uuid) {
        if (self != null && !uuid.equals(self)) {
            ask(uuid, session.get(), true);
        }
    }

    private void status(Status s) {
        if (s.equals(status)) {
            return;
        }
        status = s;
        tell();
    }

    private void set(State s) {
        status(new Status(s, null, status.resetDue));
    }

    private void off(Library.Reason reason) {
        status(new Status(State.OFF, reason, 0));
    }

    private void tell() {
        Link l = link;
        if (l != null && !closed) {
            l.changed();
        }
    }

    private void welcome(JsonObject e2ee, String account, List<String> friends, int s) {
        watch.clear();
        self = null;
        challenge = null;
        lowBefore = -1;
        chats.disconnected();
        if (store == null) {
            return;
        }
        if (!store.account().equals(account)) {
            off(Library.Reason.ACCOUNT);
            return;
        }
        byte[] c = e2ee == null ? null : IdentityData.base64(e2ee.get("challenge"), 32);
        if (c == null || c.length != 32) {
            status(new Status(State.OLD_SERVER, null, 0));
            return;
        }
        self = account;
        challenge = c;
        status(new Status(State.SIGNING_IN, null, status.resetDue));
        resetDue(Js.num(Js.obj(e2ee, "reset"), "due", 0));
        own(e2ee.get("identity"), s);
        for (String f : friends) {
            try {
                DeviceStore.Known k = store.known(f);
                if (k != null && (k.verified() || k.unaccepted())) {
                    // whoever compared a number wants to know, and an open question may be settled; for others opening is enough
                    watch.add(f);
                }
            } catch (E2eeException | RuntimeException | LinkageError e) {
                break;
            }
        }
        watch(s);
    }

    private void resetDue(long due) {
        if (due == status.resetDue) {
            return;
        }
        status(new Status(status.state, status.reason, due));
        Link l = link;
        if (due > 0 && l != null) {
            l.resetRequested(due);
        }
    }

    /** Checks the own list, then signs in unless that is done. */
    private void own(JsonElement identity, int s) {
        boolean none = identity == null || identity.isJsonNull();
        IdentityData d = none ? null : IdentityData.read(identity);
        try {
            if (none && store.known(self) == null) {
                set(State.NO_IDENTITY);
                return;
            }
            DeviceStore.Check c = d == null ? null : store.check(self, d);
            if (c == null || c == DeviceStore.Check.CHANGED || c == DeviceStore.Check.ROLLBACK || c == DeviceStore.Check.BACK) {
                set(State.CHANGED); // only the launcher may decide about it
                return;
            }
        } catch (E2eeException e) {
            set(e.code.equals("invalid") || e.code.equals("not_trusted") ? State.CHANGED : State.FAILED);
            return;
        } catch (RuntimeException | LinkageError e) {
            set(State.FAILED);
            return;
        }
        if (!d.admits(store.device())) {
            set(State.NOT_APPROVED); // removed or not approved yet; the server would refuse it
            return;
        }
        chats.trusted(self);
        if (status.state != State.READY) {
            hello(s);
        }
    }

    private void hello(int s) {
        Link l = link;
        if (l == null || challenge == null) {
            return;
        }
        set(State.SIGNING_IN);
        byte[] sig;
        try {
            sig = store.signHello(challenge);
        } catch (E2eeException | RuntimeException | LinkageError e) {
            set(State.FAILED);
            return;
        }
        l.call(Js.op("device.hello").put("device", store.device()).put("sig", base64(sig))).whenComplete((r, e) -> later(() -> {
            if (s != session.get()) {
                return;
            }
            if (e == null) {
                set(State.READY);
                emergency(l);
                if (chatting) {
                    chats.connected();
                }
                if (lowBefore >= 0) {
                    refill(lowBefore, s);
                    lowBefore = -1;
                }
                return;
            }
            String code = code(e);
            set(code.startsWith("device.") || code.startsWith("identity.") ? State.NOT_APPROVED : State.FAILED);
        }));
    }

    private static String base64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    /** Why a call failed, "" for a timeout. */
    private static String code(Throwable e) {
        SocialText t = SocialClient.SocialException.textOf(e);
        return t == null ? "" : t.code;
    }

    /** The package for when all others are used up; the same one again does no harm. */
    private void emergency(Link l) {
        try {
            l.call(Js.op("keys.publish").put("packages", new JsonArray()).put("lastResort", base64(store.lastResort())));
        } catch (E2eeException | RuntimeException | LinkageError e) {
            set(State.FAILED);
        }
    }

    /** Fills up what the server has; at most once a minute, whatever the server says. */
    private void refill(long count, int s) {
        if (s != session.get() || refilling == s) {
            return;
        }
        if (status.state != State.READY) {
            lowBefore = Math.max(0, count);
            return;
        }
        int n = PACKAGES - (int) Math.max(0, Math.min(PACKAGES, count));
        if (n == 0) {
            return;
        }
        refilling = s;
        long wait = nextRefill - millis();
        if (wait > 0) {
            later(() -> {
                refilled(s);
                refill(count, s);
            }, wait);
            return;
        }
        nextRefill = millis() + REFILL_GAP_MS;
        try {
            if (store.packageCount() + n > PACKAGES_KEPT) {
                refilled(s);
                return;
            }
            publish(new ArrayDeque<>(store.packages(n)), s);
        } catch (E2eeException | RuntimeException | LinkageError e) {
            refilled(s);
            set(State.FAILED);
        }
    }

    private void refilled(int s) {
        if (refilling == s) {
            refilling = 0;
        }
    }

    /** One message after the other; what does not arrive is made anew with the next {@code keys.low}. */
    private void publish(Deque<byte[]> packages, int s) {
        Link l = link;
        if (s != session.get() || l == null || packages.isEmpty()) {
            refilled(s);
            return;
        }
        JsonArray a = new JsonArray();
        int size = 0;
        while (!packages.isEmpty()) {
            String p = base64(packages.peek());
            if (a.size() > 0 && size + p.length() > MESSAGE_MAX) {
                break;
            }
            packages.poll();
            size += p.length();
            a.add(Js.prim(p));
        }
        l.call(Js.op("keys.publish").put("packages", a)).whenComplete((r, e) -> later(() -> {
            if (e != null) {
                refilled(s);
            } else {
                publish(packages, s);
            }
        }));
    }

    // ------------------------------------------------------------------ friends

    /** Asks for the friends in {@link #watch}, one after the other. */
    private void watch(int s) {
        String next = s == session.get() ? watch.poll() : null;
        if (next == null) {
            return;
        }
        ask(next, s, true).whenComplete((r, e) -> later(() -> {
            boolean slower = e != null && code(e).startsWith("rate.");
            if (slower && s == session.get()) {
                watch.addFirst(next);
            }
            later(() -> watch(s), slower ? WATCH_SLOW_MS : WATCH_GAP_MS);
        }));
    }

    private CompletableFuture<JsonObject> ask(String uuid, int s, boolean again) {
        Link l = link;
        if (l == null) {
            return CompletableFuture.failedFuture(new IllegalStateException());
        }
        CompletableFuture<JsonObject> f = l.call(Js.op("identity.get").put("uuid", uuid));
        f.whenComplete((r, e) -> {
            if (e == null) {
                later(() -> {
                    if (s == session.get()) {
                        received(uuid, r.get("identity"), s, again);
                    }
                });
            }
        });
        return f;
    }

    private void received(String uuid, JsonElement identity, int s, boolean again) {
        Trust t;
        if (identity == null || identity.isJsonNull()) {
            t = Trust.NONE;
        } else {
            IdentityData d = IdentityData.read(identity);
            try {
                t = d == null ? Trust.INVALID : switch (store.check(uuid, d)) {
                    case FIRST, SAME, NEW_DEVICES -> Trust.KNOWN;
                    case CHANGED -> Trust.CHANGED;
                    case BACK -> Trust.BACK;
                    case ROLLBACK -> Trust.ROLLBACK;
                };
            } catch (E2eeException e) {
                if (!e.code.equals("invalid") && !e.code.equals("not_trusted")) {
                    return; // the library has a problem, not the player
                }
                t = Trust.INVALID;
            } catch (RuntimeException | LinkageError e) {
                return;
            }
        }
        if ((t == Trust.ROLLBACK || t == Trust.BACK) && again) {
            later(() -> {
                if (s == session.get()) {
                    ask(uuid, s, false);
                }
            }, AGAIN_MS);
            return;
        }
        Contact before = contacts.get(uuid);
        show(uuid, t);
        chats.trusted(uuid);
        Link l = link;
        if (t.warns() && (before == null || before.trust != t) && l != null) {
            l.warn(uuid, t);
        }
    }

    /** Makes what views see about a player anew. */
    private void show(String uuid, Trust t) {
        DeviceStore.Known k = null;
        String number = "";
        try {
            k = store.known(uuid);
            // what is remembered says nothing about an identity that is not used
            boolean counts = t == Trust.KNOWN || t == Trust.CHANGED || t == Trust.BACK;
            number = k == null || !counts ? "" : store.safetyNumber(uuid);
        } catch (E2eeException | RuntimeException | LinkageError e) {
            // without a number nothing can be compared
        }
        Trust shown = t;
        if (k != null && t == Trust.KNOWN && k.unaccepted()) {
            shown = Trust.CHANGED;
        } else if (k != null && t == Trust.NONE) {
            shown = Trust.MISSING;
        }
        Contact c = new Contact(shown, shown == Trust.KNOWN && k != null && k.verified(), k != null && k.wasVerified(), number);
        if (!c.equals(contacts.put(uuid, c))) {
            tell();
        }
    }
}
