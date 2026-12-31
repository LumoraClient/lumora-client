package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Privacy.Key;
import dev.lumora.social.server.LimitService.Limit;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/**
 * Identities, devices and key packages of the accounts. The server passes on what an identity signed and refuses what does not
 * fit, but the clients check everything again: nothing here has to be trusted for a chat to be secret.
 *
 * <p>Signatures and the store take too long for the hub's lock. So what an account asks for runs on a few threads of its own,
 * one thing after the other for each account, and a change is stored before it counts and before anybody hears of it.
 */
final class DeviceService {
    static final String CAP = "e2ee.keys";
    static final long DAY = 24L * 3600 * 1000;
    /** How long an account can refuse a new identity (this and the others are changed by tests). */
    static long resetMs = DAY;
    /** Whoever was here in this time is asked before that. */
    static long activeMs = 30 * DAY;
    static long pendingMs = 10L * 60 * 1000;
    /**
     * How long packages are given out. They are valid for 30 days from the beginning of the day they were made, which must not
     * tell more of the player than that day: so one made late in the evening ends after little more than 29.
     */
    static long packageMs = 29 * DAY;

    /** While a player does not want to be seen, the last resort of a device stays for this time. It ends after {@link #packageMs}. */
    static long lastResortMs = 21 * DAY;

    static final int NAME_MAX = 32;
    static final int PACKAGE_MAX = 4096;
    /** With fewer packages a device is asked for new ones. */
    static final int PACKAGES_LOW = 25;
    private static final int RECOVERY = 1 + 16 + 24 + 48;
    private static final int THREADS = 4;
    /** Devices of a group one request can ask packages of. */
    private static final int CLAIM_MAX = 100;
    /** What an account may have waiting. */
    private static final int LANE_MAX = 32;

    /** Something that takes longer; never called under the lock. */
    interface Work {
        void run() throws IOException;
    }

    private final Hub hub;
    // all of this is guarded by the hub's lock
    private final Map<String, Keyring> rings = new HashMap<>();
    /** Every device there ever was, to its account. */
    private final Map<String, String> owners = new HashMap<>();
    /** What waits until an account's work before it is done; an account without work has none. */
    private final Map<String, Deque<Runnable>> lanes = new HashMap<>();
    /** The store failed, so it may know something else than {@link #rings}. */
    private final Set<String> unsure = new HashSet<>();
    /** Accounts with something that ends by itself. */
    private final Set<String> watched = new HashSet<>();
    /** The PC that asked last and is not waiting any more, for a refusal that says what is the matter. */
    private final Map<String, Keyring.Waiting> over = new HashMap<>();
    /** Player to the friends who were not told of a change, because that would tell that the player is there. */
    private final Map<String, Set<String>> untold = new HashMap<>();
    private int runs;
    private boolean storeFailed;

    private final ExecutorService pool = Executors.newFixedThreadPool(THREADS, r -> {
        Thread t = new Thread(r, "social-keys");
        t.setDaemon(true);
        return t;
    });

    DeviceService(Hub hub) {
        this.hub = hub;
        hub.onFor("device.hello", CAP, Limit.RATE_DEVICES_QUERIES, this::hello);
        hub.onFor("device.all", CAP, Limit.RATE_DEVICES_QUERIES, r -> r.ok().put("pcs", pcs(r.me())));
        hub.onFor("device.register", CAP, Limit.RATE_DEVICES_REGISTER, r -> later(r, () -> register(r)));
        hub.onFor("device.list", CAP, Limit.RATE_DEVICES, r -> later(r, () -> list(r)));
        hub.onFor("device.reject", CAP, Limit.RATE_DEVICES, r -> later(r, () -> reject(r)));
        hub.onFor("device.revoke", CAP, Limit.RATE_DEVICES, r -> later(r, () -> revoke(r.me(), pcArg(r.body()), answer(r))));
        hub.onFor("device.rename", CAP, Limit.RATE_DEVICES, r -> later(r, () -> rename(r)));
        hub.onFor("identity.create", CAP, Limit.RATE_DEVICES_NEW, r -> later(r, () -> create(r)));
        hub.onFor("identity.get", CAP, Limit.RATE_IDENTITIES, r -> r.ok().put("identity", identity(seen(r.me(), Hub.uuidArg(r.body())))));
        hub.onFor("identity.reset", CAP, Limit.RATE_DEVICES_NEW, r -> later(r, () -> reset(r)));
        // without a limit: who only has a login could use it up, and then nobody could refuse that one's new identity
        hub.onFor("identity.reset.cancel", CAP, null, this::cancelReset);
        hub.onFor("recovery.put", CAP, Limit.RATE_DEVICES, r -> later(r, () -> putRecovery(r)));
        hub.onFor("recovery.get", CAP, Limit.RATE_RECOVERY, r -> r.ok().put("data", orNull(ring(r.me()).recovery())));
        hub.onFor("keys.publish", CAP, Limit.RATE_KEYS, r -> later(r, () -> publish(r)));
        hub.onFor("keys.claim", CAP, Limit.RATE_CLAIMS, this::claim);
    }

    /** Once, before anybody can sign in. */
    void load() throws IOException {
        rings.putAll(hub.store.keyrings());
        rings.forEach((uuid, k) -> {
            k.devices().keySet().forEach(id -> owners.put(id, uuid));
            watch(uuid, k);
        });
    }

    /** What is not done by now never happened. */
    void close() {
        pool.shutdown();
        try {
            if (!pool.awaitTermination(10, TimeUnit.SECONDS)) {
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ one thing after the other

    /** The caller holds the lock. */
    private void enqueue(String uuid, Runnable job) {
        Deque<Runnable> lane = lanes.get(uuid);
        if (lane == null) {
            lanes.put(uuid, new ArrayDeque<>());
            start(uuid, job);
        } else if (lane.size() < LANE_MAX) {
            lane.add(job);
        } else {
            throw new Hub.Refusal("rate.changes").retryAfter(1000);
        }
    }

    private void start(String uuid, Runnable job) {
        try {
            pool.execute(() -> {
                try {
                    job.run();
                } catch (RuntimeException e) {
                    Log.warn("Work on devices failed: " + Log.where(e));
                } finally {
                    synchronized (hub) {
                        Runnable next = lanes.get(uuid).poll();
                        if (next == null) {
                            lanes.remove(uuid);
                        } else {
                            start(uuid, next);
                        }
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            lanes.remove(uuid); // shutting down
        }
    }

    /** The work answers the request itself, or refuses it. */
    Js.Obj later(Hub.Request r, Work work) {
        enqueue(r.me(), () -> {
            synchronized (hub) {
                if (r.client().closed) {
                    return; // also after a ban: nothing it still wanted happens
                }
            }
            Hub.Refusal refusal;
            try {
                settle(r.me());
                work.run();
                return;
            } catch (Hub.Refusal e) {
                refusal = e;
            } catch (IOException e) {
                failed(e);
                refusal = new Hub.Refusal("server.internal").retryAfter(1000);
            } catch (RuntimeException e) {
                Log.warn("Request about devices failed: " + Log.where(e));
                refusal = new Hub.Refusal("server.internal");
            }
            r.client().conn.send(Hub.error(r.rid(), refusal));
        });
        return Hub.ANSWERED;
    }

    /** Work nobody waits for. The caller holds the lock. */
    private void quietly(String uuid, Work work) {
        enqueue(uuid, () -> {
            try {
                settle(uuid);
                work.run();
            } catch (IOException e) {
                failed(e);
            }
        });
    }

    /** For the REST service: gives back once it is done. Not under the lock. */
    private void now(String uuid, Work work) throws IOException {
        CompletableFuture<Void> done = new CompletableFuture<>();
        synchronized (hub) {
            enqueue(uuid, () -> {
                try {
                    settle(uuid);
                    work.run();
                    done.complete(null);
                } catch (IOException | RuntimeException e) {
                    done.completeExceptionally(e);
                }
            });
        }
        try {
            done.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Hub.Refusal r) {
                throw r;
            }
            throw new IOException("Devices cannot be changed: " + e.getCause().getClass().getName(), e.getCause());
        } catch (TimeoutException e) {
            throw new IOException("Saving takes too long");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    private void failed(IOException e) {
        synchronized (hub) {
            if (!storeFailed) {
                Log.warn("Keys and devices cannot be stored: " + e);
            }
            storeFailed = true;
        }
    }

    private static Runnable answer(Hub.Request r) {
        return () -> answer(r, r.ok());
    }

    private static void answer(Hub.Request r, Js.Obj reply) {
        if (r.rid() >= 0) {
            r.client().conn.send(reply.toString());
        }
    }

    // ------------------------------------------------------------------ changes

    /** The caller holds the lock. */
    private Keyring ring(String uuid) {
        return rings.getOrDefault(uuid, Keyring.NONE);
    }

    private Keyring read(String uuid) {
        synchronized (hub) {
            return ring(uuid);
        }
    }

    /** A write failed, but it may have been done all the same: what counts is what the store says. */
    private void settle(String uuid) throws IOException {
        synchronized (hub) {
            if (!unsure.contains(uuid)) {
                return;
            }
        }
        Keyring stored = hub.store.keyring(uuid);
        synchronized (hub) {
            unsure.remove(uuid);
            if (hub.state.users.containsKey(uuid)) {
                take(uuid, ring(uuid), stored);
            }
        }
    }

    /**
     * Stores a change, answers and tells whom it concerns.
     *
     * @param before what the change was made from; only the deletion of the account can have come between
     * @param action for the protocol, or null
     */
    private void change(String uuid, Keyring before, Keyring after, String action, Runnable answer) throws IOException {
        try {
            hub.store.saveKeyring(uuid, before, after);
        } catch (IOException | RuntimeException e) {
            synchronized (hub) {
                unsure.add(uuid);
            }
            throw e;
        }
        synchronized (hub) {
            storeFailed = false;
            if (!hub.state.users.containsKey(uuid)) {
                return;
            }
            if (ring(uuid) != before) {
                unsure.add(uuid);
                return;
            }
            if (action != null) {
                hub.audit(uuid, action, null, null);
            }
            answer.run(); // before the connection that asked is ended, if it is one of a device that goes
            take(uuid, before, after);
        }
    }

    /** From now on this counts. The caller holds the lock. */
    private void take(String uuid, Keyring before, Keyring after) {
        rings.put(uuid, after);
        after.devices().keySet().forEach(id -> owners.put(id, uuid));
        watch(uuid, after);
        JsonElement identity = identity(after);
        boolean changed = !identity.equals(identity(before));
        if (changed || !names(before).equals(names(after))) {
            hub.sendTo(uuid, CAP, Js.op("device.changed").put("identity", identity).toString());
        }
        if (before.waiting() != after.waiting()) {
            hub.sendTo(uuid, CAP, Js.op("device.pending").put("pending", pending(after)).toString());
        }
        if (before.reset() != after.reset()) {
            hub.sendTo(uuid, CAP, reset(Js.op("identity.reset"), after.reset()).toString());
        }
        List<String> gone = before.devices().keySet().stream().filter(id -> before.active(id) && !after.active(id)).toList();
        hub.chat.revoked(uuid, gone);
        for (Hub.Client c : List.copyOf(hub.sessions(uuid))) {
            if (c.device != null && !after.active(c.device)) {
                hub.end(c, true, "device.unknown"); // the account may come back, but no more as this device
            }
        }
        if (changed) {
            Set<String> friends = untold.computeIfAbsent(uuid, k -> new HashSet<>());
            hub.friends.of(uuid).stream().filter(hub::online).forEach(friends::add);
            tell(uuid);
            hub.chat.changed(uuid);
        }
    }

    private static Map<String, String> names(Keyring k) {
        return k.devices().values().stream().filter(k::listed).collect(Collectors.toMap(Keyring.Device::id, Keyring.Device::name));
    }

    private void watch(String uuid, Keyring k) {
        if (k.waiting() != null || k.reset() != null) {
            watched.add(uuid);
        } else {
            watched.remove(uuid);
        }
    }

    /**
     * Tells friends who may write to the player that the identity is another one now. Like the read marks not before they may see
     * that the player is there: a change tells of somebody who makes it. Whoever connects meanwhile asks for it anyway.
     */
    void tell(String uuid) {
        Set<String> friends = untold.get(uuid);
        if (friends == null) {
            return;
        }
        String msg = Js.op("identity.changed").put("uuid", uuid).put("identity", identity(ring(uuid))).toString();
        friends.removeIf(f -> {
            if (!hub.online(f) || !hub.privacy.friends(f, uuid)) {
                return true;
            }
            if (!hub.privacy.may(f, uuid, Key.ONLINE) || !hub.privacy.may(f, uuid, Key.MESSAGES)) {
                return false;
            }
            hub.sendTo(f, CAP, msg);
            return true;
        });
        if (friends.isEmpty()) {
            untold.remove(uuid);
        }
    }

    void forgetAccount(String uuid) {
        ring(uuid).devices().keySet().forEach(owners::remove);
        rings.remove(uuid);
        watched.remove(uuid);
        unsure.remove(uuid);
        over.remove(uuid);
        untold.remove(uuid);
        untold.values().forEach(s -> s.remove(uuid));
    }

    /** Every second: what ends by itself, and from time to time what the store did not answer. */
    void run() {
        long now = System.currentTimeMillis();
        for (String uuid : List.copyOf(watched)) {
            Keyring k = ring(uuid);
            boolean over = k.waiting() != null && k.waiting().expires() <= now || k.reset() != null && k.reset().due() <= now;
            if (over && !lanes.containsKey(uuid)) {
                quietly(uuid, () -> endWaits(uuid));
            }
        }
        if (++runs % 10 == 0) {
            for (String uuid : List.copyOf(unsure)) {
                if (!lanes.containsKey(uuid)) {
                    quietly(uuid, () -> { // settles it first
                    });
                }
            }
        }
    }

    private void endWaits(String uuid) throws IOException {
        long now = System.currentTimeMillis();
        Keyring before = read(uuid);
        Keyring after = before;
        String action = null;
        if (before.waiting() != null && before.waiting().expires() <= now) {
            after = withoutWaiting(uuid, after);
        }
        Keyring.Reset r = before.reset();
        if (r != null && r.due() <= now) {
            boolean banned;
            synchronized (hub) {
                banned = hub.accounts.banned(uuid);
            }
            // while the account is locked nobody could refuse it
            Keyring renewed = banned ? null : renewed(after, r, now);
            action = renewed == null ? "identity_reset_dropped" : "identity_reset";
            after = renewed == null ? after.withReset(null) : renewed;
        }
        if (after != before) {
            change(uuid, before, after, action, () -> {
            });
        }
    }

    // ------------------------------------------------------------------ what clients see

    /** The keys of a player as far as this one may see them. Not allowed looks exactly like not there. */
    private Keyring seen(String me, String player) {
        return hub.privacy.may(me, player, Key.MESSAGES) || hub.circles.together(me, player) ? ring(player) : Keyring.NONE;
    }

    private static JsonElement identity(Keyring k) {
        if (k.identity() == null) {
            return JsonNull.INSTANCE;
        }
        List<String> blocked = k.identity().list().entries().stream().map(DeviceList.Entry::id).filter(id -> !k.active(id)).toList();
        return Js.obj().put("list", KeyFormat.text(k.identity().signed())).put("sig", KeyFormat.text(k.identity().signature()))
                .put("blocked", Js.array(blocked, Js::prim)).json();
    }

    /** The clients make the code for the player from exactly these values. A PC only waits for the identity that counts now. */
    private static JsonElement pending(Keyring k) {
        Keyring.Waiting w = k.waiting();
        if (w == null) {
            return JsonNull.INSTANCE;
        }
        return Js.obj().put("pc", w.pc()).put("name", w.name()).put("identity", KeyFormat.text(k.identity().list().identity()))
                .put("devices", Js.array(List.of(false, true), game ->
                        Js.obj().put("key", KeyFormat.text(w.key(game))).put("kind", Keyring.kindOf(game)).json()))
                .put("nonce", KeyFormat.text(w.nonce())).put("expires", w.expires()).json();
    }

    private static JsonElement orNull(byte[] b) {
        return b == null ? JsonNull.INSTANCE : Js.prim(KeyFormat.text(b));
    }

    /** What waits, with the identity: only so can the player tell the own request from one of somebody else. */
    private static Js.Obj reset(Js.Obj o, Keyring.Reset r) {
        return r == null ? o : o.put("due", r.due()).put("identity", KeyFormat.text(r.list().identity()));
    }

    /**
     * The identity of an account if a login proves with this signature that it has it, else null. Not under the lock.
     *
     * @param challenge of that connection
     */
    byte[] identityOf(String uuid, byte[] challenge, String signature) {
        Keyring k = read(uuid);
        byte[] sig = KeyFormat.bytes(signature, KeyFormat.SIGNATURE, KeyFormat.SIGNATURE);
        if (k.identity() == null || sig == null) {
            return null;
        }
        byte[] identity = k.identity().list().identity();
        byte[] proof = new KeyFormat.Bytes().id(uuid).add(identity).add(challenge).get();
        return KeyFormat.signed(identity, "Login", proof, sig) ? identity : null;
    }

    /** Whether a connection showed more than a login: as a device, or with the identity that counts now. */
    boolean proven(String uuid, Hub.Client c) {
        Keyring k = ring(uuid);
        return c.device != null || c.identity != null && k.identity() != null
                && Arrays.equals(c.identity, k.identity().list().identity());
    }

    /** The devices of a player that count now. The caller holds the lock. */
    List<String> valid(String uuid) {
        return active(ring(uuid));
    }

    boolean valid(String uuid, String device) {
        Keyring k = ring(uuid);
        return k.active(device) && k.listed(k.devices().get(device));
    }

    /** The account of a device, also of one that does not count any more; null if there never was one. */
    String owner(String device) {
        return owners.get(device);
    }

    /** The newest list of an account, or null. The caller holds the lock. */
    DeviceList list(String uuid) {
        Keyring k = ring(uuid);
        return k.identity() == null ? null : k.identity().list();
    }

    /** Also one that does not count any more. */
    boolean owns(String uuid, String device) {
        return uuid.equals(owners.get(device));
    }

    /** What a client learns when it signs in. */
    JsonObject welcome(Hub.Client c) {
        Keyring k = ring(c.profile.uuid);
        JsonElement reset = k.reset() == null ? JsonNull.INSTANCE : reset(Js.obj(), k.reset()).json();
        return Js.obj().put("challenge", KeyFormat.text(c.challenge)).put("session", c.id).put("identity", identity(k))
                .put("pending", pending(k)).put("reset", reset).put("recovery", k.recovery() != null).json();
    }

    /** The PCs of an account, for itself only. */
    JsonArray pcs(String uuid) {
        Keyring k = ring(uuid);
        Map<String, List<Keyring.Device>> pcs = new TreeMap<>();
        k.devices().values().stream().filter(k::listed).forEach(d -> pcs.computeIfAbsent(d.pc(), p -> new ArrayList<>()).add(d));
        JsonArray a = new JsonArray();
        pcs.forEach((pc, devices) -> {
            boolean active = devices.stream().anyMatch(Keyring.Device::active);
            devices.sort((x, y) -> Boolean.compare(x.game(), y.game()));
            a.add(Js.obj().put("pc", pc).put("name", devices.get(0).name()).put("state", active ? "active" : "blocked")
                    .put("devices", Js.array(devices, d -> Js.obj().put("id", d.id()).put("kind", d.kind())
                            .put("lastActive", d.lastActive()).json()))
                    .put("since", devices.stream().mapToLong(Keyring.Device::since).min().orElse(0)).json());
        });
        Keyring.Waiting w = k.waiting();
        if (w != null) {
            a.add(Js.obj().put("pc", w.pc()).put("name", w.name()).put("state", "pending").put("devices", Js.array(List.of(false, true),
                    game -> Js.obj().put("id", KeyFormat.deviceId(w.key(game))).put("kind", Keyring.kindOf(game)).put("lastActive", 0)
                            .json())).put("since", w.expires() - pendingMs).json());
        }
        return a;
    }

    /** Everything about the keys of an account for its export. {@code packages}: how many each device has. */
    JsonObject export(String uuid, Map<String, Integer> packages) {
        Keyring k = ring(uuid);
        Js.Obj o = Js.obj().put("identity", identity(k)).put("devices", Js.array(List.copyOf(k.devices().values()), d -> Js.obj()
                .put("id", d.id()).put("pc", d.pc()).put("name", d.name()).put("kind", d.kind()).put("publicKey", KeyFormat.text(d.key()))
                .put("since", d.since()).put("lastActive", d.lastActive()).put("revoked", d.revoked())
                .put("packages", packages.getOrDefault(d.id(), 0)).json()))
                .put("pending", pending(k)).put("recovery", orNull(k.recovery()));
        if (k.identity() != null) {
            DeviceList l = k.identity().list();
            o.put("publicKey", KeyFormat.text(l.identity())).put("generation", l.generation()).put("number", l.number())
                    .put("since", k.identity().since());
        }
        Keyring.Reset r = k.reset();
        return o.put("reset", r == null ? JsonNull.INSTANCE
                : Js.obj().put("requested", r.requested()).put("due", r.due()).put("name", r.name())
                .put("list", KeyFormat.text(r.signed())).put("sig", KeyFormat.text(r.signature())).json()).json();
    }

    // ------------------------------------------------------------------ arguments

    private static Hub.Refusal invalid() {
        return new Hub.Refusal("device.invalid");
    }

    private static byte[] bytesArg(JsonObject o, String key, int min, int max) {
        byte[] b = KeyFormat.bytes(Js.str(o, key, null), min, max);
        if (b == null) {
            throw invalid();
        }
        return b;
    }

    private static byte[] signatureArg(JsonObject o) {
        return bytesArg(o, "sig", KeyFormat.SIGNATURE, KeyFormat.SIGNATURE);
    }

    private static String pcArg(JsonObject o) {
        String pc = Js.str(o, "pc", null);
        if (!KeyFormat.isId(pc)) {
            throw invalid();
        }
        return pc;
    }

    private static String nameArg(JsonObject o) {
        String name = Rules.clean(Js.str(o, "name", ""), NAME_MAX + 2, false); // a longer one is noticed and not cut
        if (name.isEmpty() || name.codePointCount(0, name.length()) > NAME_MAX) {
            throw invalid();
        }
        return name;
    }

    private static DeviceList listArg(Hub.Request r, byte[] signed) {
        DeviceList l = DeviceList.parse(signed);
        if (l == null || !l.account().equals(r.me())) {
            throw invalid();
        }
        return l;
    }

    /**
     * The keys of the launcher and of the game of a new PC. Each proves with the challenge of this connection that it is there: a
     * key somebody has only seen cannot be registered.
     */
    private static byte[][] provenArg(Hub.Request r, String pc) {
        JsonElement a = r.body().get("devices");
        if (a == null || !a.isJsonArray() || a.getAsJsonArray().size() != 2) {
            throw invalid();
        }
        byte[][] keys = new byte[2][];
        for (JsonObject o : Js.list(r.body(), "devices", x -> x)) {
            String kind = Js.str(o, "kind", "");
            int game = kind.equals("game") ? 1 : 0;
            byte[] key = bytesArg(o, "key", KeyFormat.KEY, KeyFormat.KEY);
            byte[] proof = new KeyFormat.Bytes().id(r.me()).id(pc).u8(game + 1).add(key).add(r.client().challenge).get();
            if (!kind.equals(Keyring.kindOf(game == 1)) || keys[game] != null
                    || !KeyFormat.signed(key, "DeviceRegister", proof, signatureArg(o))) {
                throw invalid();
            }
            keys[game] = key;
        }
        if (keys[0] == null || keys[1] == null || Arrays.equals(keys[0], keys[1])) {
            throw invalid();
        }
        return keys;
    }

    /** The first list of an identity: one PC with both devices, which prove that they are there. */
    private static DeviceList firstArg(Hub.Request r, byte[] signed, byte[] sig, long generation) {
        DeviceList l = listArg(r, signed);
        if (l.generation() != generation || l.number() != 1 || l.entries().size() != 2 || l.pcs().size() != 1
                || !KeyFormat.signed(l.identity(), "DeviceList", signed, sig)) {
            throw invalid();
        }
        byte[][] keys = provenArg(r, l.entries().get(0).pc());
        if (l.entries().stream().anyMatch(e -> !Arrays.equals(e.key(), keys[e.game() ? 1 : 0]))) {
            throw invalid();
        }
        return l;
    }

    /** Wrong signatures of the identity are counted apart: nobody makes one by accident. */
    private void checkSigned(Hub.Request r, byte[] key, String label, byte[] content, byte[] sig) {
        synchronized (hub) {
            hub.limits.check(r.me(), Limit.RATE_SIGNATURES);
        }
        if (!KeyFormat.signed(key, label, content, sig)) {
            throw wrongSignature(r);
        }
    }

    private Hub.Refusal wrongSignature(Hub.Request r) {
        synchronized (hub) {
            hub.limits.take(r.me(), Limit.RATE_SIGNATURES);
        }
        return invalid();
    }

    private boolean unknown(String device) {
        synchronized (hub) {
            return !owners.containsKey(device);
        }
    }

    private static Keyring needed(Keyring k) {
        if (k.identity() == null) {
            throw new Hub.Refusal("identity.missing");
        }
        return k;
    }

    private static long today(long now) {
        return now - now % DAY;
    }

    private static Keyring.Device device(DeviceList.Entry e, String name, long now) {
        return new Keyring.Device(e.id(), e.pc(), name, e.game(), e.key(), now, today(now), 0);
    }

    // ------------------------------------------------------------------ identities

    private void create(Hub.Request r) throws IOException {
        byte[] signed = bytesArg(r.body(), "list", 1, DeviceList.MAX_BYTES);
        byte[] sig = signatureArg(r.body());
        String name = nameArg(r.body());
        Keyring before = read(r.me());
        if (before.identity() != null) {
            throw new Hub.Refusal("identity.exists");
        }
        DeviceList l = firstArg(r, signed, sig, 1);
        if (!l.entries().stream().allMatch(e -> unknown(e.id()))) {
            throw invalid();
        }
        hub.flush(); // the identity refers to the stored account
        long now = System.currentTimeMillis();
        Map<String, Keyring.Device> devices = new HashMap<>();
        l.entries().forEach(e -> devices.put(e.id(), device(e, name, now)));
        change(r.me(), before, new Keyring(new Keyring.Identity(l, signed, sig, now), Map.copyOf(devices), null, null, null),
                "identity_created", answer(r));
    }

    /**
     * A new identity in place of the one that is lost. It only takes a login, so it waits if a device of the old one was there
     * lately, blocked or not: also blocking them takes no more than a login.
     */
    private void reset(Hub.Request r) throws IOException {
        byte[] signed = bytesArg(r.body(), "list", 1, DeviceList.MAX_BYTES);
        byte[] sig = signatureArg(r.body());
        String name = nameArg(r.body());
        Keyring before = needed(read(r.me()));
        DeviceList old = before.identity().list();
        DeviceList l = firstArg(r, signed, sig, old.generation() + 1);
        long now = System.currentTimeMillis();
        boolean others = old.entries().stream().filter(e -> l.entry(e.id()) == null)
                .anyMatch(e -> before.devices().get(e.id()).lastActive() > now - activeMs);
        Keyring.Reset reset = new Keyring.Reset(l, signed, sig, name, now, others ? now + resetMs : now);
        Keyring renewed = renewed(before, reset, now);
        if (renewed == null || Arrays.equals(l.identity(), old.identity())) {
            throw invalid();
        }
        if (others) {
            change(r.me(), before, before.withReset(reset), "identity_reset_requested", () -> answer(r, r.ok().put("due", reset.due())));
        } else {
            change(r.me(), before, renewed, "identity_reset", answer(r));
        }
    }

    /** The new identity counts: its devices stay or are new, all others are gone for good. Null if one of them cannot be used. */
    private Keyring renewed(Keyring k, Keyring.Reset r, long now) {
        Map<String, Keyring.Device> devices = new HashMap<>(k.devices());
        devices.replaceAll((id, d) -> r.list().entry(id) == null ? d.revoked(now) : d);
        for (DeviceList.Entry e : r.list().entries()) {
            Keyring.Device d = devices.get(e.id());
            if (d == null ? !unknown(e.id()) : !d.active() || !d.pc().equals(e.pc()) || d.game() != e.game()) {
                return null;
            }
            devices.put(e.id(), d == null ? device(e, r.name(), now) : d.named(r.name()));
        }
        return new Keyring(new Keyring.Identity(r.list(), r.signed(), r.signature(), now), Map.copyOf(devices), null, null, null);
    }

    /**
     * By a device, or by whoever has the identity that counts now: that is worth more than a login, which is all it takes to
     * block every PC. So the right signature also counts when there were too many wrong ones.
     */
    private Js.Obj cancelReset(Hub.Request r) {
        if (!r.body().has("sig")) {
            signedIn(r); // at once: it must not take a place in the lane from somebody who has a proof
        }
        return later(r, () -> refuseReset(r));
    }

    private void refuseReset(Hub.Request r) throws IOException {
        Keyring before = read(r.me());
        if (r.body().has("sig")) {
            byte[] sig = signatureArg(r.body());
            byte[] identity = needed(before).identity().list().identity();
            byte[] proof = new KeyFormat.Bytes().id(r.me()).add(identity).add(r.client().challenge).get();
            if (!KeyFormat.signed(identity, "ResetCancel", proof, sig)) {
                throw wrongSignature(r);
            }
        }
        if (before.reset() == null) {
            answer(r, r.ok()); // refused by another device just now, or it counts already
        } else {
            change(r.me(), before, before.withReset(null), "identity_reset_cancelled", answer(r));
        }
    }

    private void putRecovery(Hub.Request r) throws IOException {
        byte[] data = bytesArg(r.body(), "data", RECOVERY, RECOVERY);
        byte[] sig = signatureArg(r.body());
        Keyring before = needed(read(r.me()));
        DeviceList l = before.identity().list();
        if (data[0] != 1) {
            throw invalid();
        }
        checkSigned(r, l.identity(), "Recovery", new KeyFormat.Bytes().id(r.me()).u32(l.generation()).add(KeyFormat.sha256(data))
                .add(r.client().challenge).get(), sig);
        change(r.me(), before, before.withRecovery(data), null, answer(r));
    }

    // ------------------------------------------------------------------ devices

    /** The device this connection proved to be. */
    private String signedIn(Hub.Request r) {
        String device;
        synchronized (hub) {
            device = r.client().device;
        }
        if (device == null) {
            throw new Hub.Refusal("device.not_signed_in");
        }
        return device;
    }

    private Js.Obj hello(Hub.Request r) {
        String id = Js.str(r.body(), "device", null);
        if (!KeyFormat.isId(id)) {
            throw invalid();
        }
        byte[] sig = signatureArg(r.body());
        return later(r, () -> {
            Keyring k = read(r.me());
            if (!k.active(id)) {
                throw new Hub.Refusal("device.unknown");
            }
            byte[] proof = new KeyFormat.Bytes().id(r.me()).id(id).add(r.client().challenge).get();
            if (!KeyFormat.signed(k.devices().get(id).key(), "DeviceHello", proof, sig)) {
                throw invalid();
            }
            synchronized (hub) {
                if (r.client().closed || ring(r.me()) != k) {
                    return; // the account is gone
                }
                r.client().device = id;
                answer(r, r.ok());
            }
            try {
                int left = hub.store.packages(List.of(id), System.currentTimeMillis() - packageMs).get(id);
                boolean invisible;
                synchronized (hub) {
                    invisible = hub.privacy.invisible(r.me());
                }
                if (left < PACKAGES_LOW && !invisible) {
                    r.client().conn.send(low(left));
                }
                active(r.me(), id);
            } catch (IOException e) {
                failed(e); // the device is signed in all the same
            }
        });
    }

    private static String low(int count) {
        return Js.op("keys.low").put("count", count).toString();
    }

    /** Notes that a device was there today; nothing more precise is kept. */
    private void active(String uuid, String device) throws IOException {
        long today = today(System.currentTimeMillis());
        Keyring k = read(uuid);
        if (k.active(device) && k.devices().get(device).lastActive() < today) {
            change(uuid, k, k.change(List.of(device), d -> d.seen(today)), null, () -> {
            });
        }
    }

    /** Regularly: a connection can stay open for more than a day. */
    void seenToday() {
        long today = today(System.currentTimeMillis());
        for (String uuid : hub.players()) {
            Keyring k = ring(uuid);
            for (Hub.Client c : hub.sessions(uuid)) {
                String device = c.device;
                if (device != null && k.active(device) && k.devices().get(device).lastActive() < today && !lanes.containsKey(uuid)) {
                    quietly(uuid, () -> active(uuid, device));
                }
            }
        }
    }

    /**
     * A new PC asks to be let in. It chooses the random number of the code itself, for the identity it was shown: a server that
     * chose it could look for keys of its own that give the same code.
     */
    private void register(Hub.Request r) throws IOException {
        String pc = pcArg(r.body());
        String name = nameArg(r.body());
        byte[] identity = bytesArg(r.body(), "identity", KeyFormat.KEY, KeyFormat.KEY);
        byte[] nonce = bytesArg(r.body(), "nonce", KeyFormat.RANDOM, KeyFormat.RANDOM);
        byte[][] keys = provenArg(r, pc);
        Keyring before = needed(read(r.me()));
        if (!Arrays.equals(identity, before.identity().list().identity())) {
            throw new Hub.Refusal("device.list_outdated");
        }
        long pcs = before.devices().values().stream().filter(d -> d.active() && !d.pc().equals(pc)).map(Keyring.Device::pc)
                .distinct().count();
        if (pcs >= DeviceList.MAX_PCS) {
            throw new Hub.Refusal("device.too_many", String.valueOf(DeviceList.MAX_PCS));
        }
        if (!unknown(KeyFormat.deviceId(keys[0])) || !unknown(KeyFormat.deviceId(keys[1]))) {
            throw invalid();
        }
        Keyring.Waiting w = new Keyring.Waiting(pc, name, keys[0], keys[1], nonce, System.currentTimeMillis() + pendingMs);
        Keyring rest = before.waiting() == null ? before : withoutWaiting(r.me(), before);
        change(r.me(), before, rest.withWaiting(w), null, () -> answer(r, r.ok().put("expires", w.expires())));
    }

    /** The PC does not wait any more. */
    private Keyring withoutWaiting(String uuid, Keyring k) {
        synchronized (hub) {
            over.put(uuid, k.waiting());
        }
        return k.withWaiting(null);
    }

    private void reject(Hub.Request r) throws IOException {
        String pc = pcArg(r.body());
        Keyring before = read(r.me());
        if (before.waiting() == null || !before.waiting().pc().equals(pc)) {
            throw new Hub.Refusal("device.unknown");
        }
        change(r.me(), before, withoutWaiting(r.me(), before), null, answer(r));
    }

    /**
     * The next list. The signature of the identity is all the proof it takes: a new PC with the recovery key lets itself in. It
     * brings nothing back and nothing in but the PC that waits; whatever it leaves out is gone for good.
     */
    private void list(Hub.Request r) throws IOException {
        byte[] signed = bytesArg(r.body(), "list", 1, DeviceList.MAX_BYTES);
        byte[] sig = signatureArg(r.body());
        DeviceList l = listArg(r, signed);
        Keyring before = needed(read(r.me()));
        DeviceList old = before.identity().list();
        if (l.generation() != old.generation() || !Arrays.equals(l.identity(), old.identity())) {
            throw invalid();
        }
        checkSigned(r, old.identity(), "DeviceList", signed, sig);
        if (l.number() != old.number() + 1) {
            throw new Hub.Refusal("device.list_outdated");
        }
        if (l.tooMany()) {
            throw new Hub.Refusal("device.too_many", String.valueOf(DeviceList.MAX_PCS));
        }
        long now = System.currentTimeMillis();
        Keyring.Waiting w = before.waiting();
        List<DeviceList.Entry> fresh = new ArrayList<>();
        for (DeviceList.Entry e : l.entries()) {
            DeviceList.Entry known = old.entry(e.id());
            if (known == null) {
                fresh.add(e);
            } else if (!known.same(e)) {
                throw invalid();
            }
        }
        if (!fresh.isEmpty()) {
            checkWaiting(r.me(), fresh, w, now);
        }
        Map<String, Keyring.Device> devices = new HashMap<>(before.devices());
        devices.replaceAll((id, d) -> l.entry(id) == null ? d.revoked(now) : d);
        fresh.forEach(e -> devices.put(e.id(), device(e, w.name(), now)));
        boolean fewer = old.entries().stream().anyMatch(e -> l.entry(e.id()) == null);
        String action = !fresh.isEmpty() ? "device_added" : fewer ? "device_removed" : null;
        change(r.me(), before, new Keyring(new Keyring.Identity(l, signed, sig, before.identity().since()), Map.copyOf(devices),
                fresh.isEmpty() ? w : null, before.reset(), before.recovery()), action, answer(r));
    }

    /** Refused unless these are the devices of the PC that waits, and its keys are still nobody's. */
    private void checkWaiting(String uuid, List<DeviceList.Entry> fresh, Keyring.Waiting w, long now) {
        synchronized (hub) {
            boolean late = w == null || w.expires() <= now;
            Keyring.Waiting last = w != null && late ? w : over.get(uuid);
            if (late || !fits(fresh, w)) {
                throw last != null && fits(fresh, last) ? new Hub.Refusal("device.pending_expired") : invalid();
            }
            if (fresh.stream().anyMatch(e -> owners.containsKey(e.id()))) {
                throw invalid();
            }
            hub.limits.take(uuid, Limit.RATE_DEVICES_NEW);
        }
    }

    private static boolean fits(List<DeviceList.Entry> fresh, Keyring.Waiting w) {
        return fresh.size() == 2 && fresh.stream().allMatch(e -> e.pc().equals(w.pc()) && Arrays.equals(e.key(), w.key(e.game())));
    }

    /** Takes effect at once and without a signature; the clients leave out what is blocked. The next list then does without it. */
    private void revoke(String uuid, String pc, Runnable answer) throws IOException {
        Keyring before = read(uuid);
        List<Keyring.Device> devices = before.ofPc(pc);
        if (devices.isEmpty()) {
            throw new Hub.Refusal("device.unknown");
        }
        long now = System.currentTimeMillis();
        List<String> ids = devices.stream().filter(Keyring.Device::active).map(Keyring.Device::id).toList();
        if (ids.isEmpty()) {
            answer.run();
        } else {
            change(uuid, before, before.change(ids, d -> d.revoked(now)), "device_revoked", answer);
        }
    }

    /** For the REST service. */
    void revoke(String uuid, String pc) throws IOException {
        if (!KeyFormat.isId(pc)) {
            throw new Hub.Refusal("device.unknown");
        }
        now(uuid, () -> revoke(uuid, pc, () -> {
        }));
    }

    private void rename(Hub.Request r) throws IOException {
        String pc = pcArg(r.body());
        String name = nameArg(r.body());
        Keyring before = read(r.me());
        List<Keyring.Device> devices = before.ofPc(pc);
        if (devices.isEmpty()) {
            throw new Hub.Refusal("device.unknown");
        }
        if (devices.stream().allMatch(d -> d.name().equals(name))) {
            answer(r, r.ok());
        } else {
            change(r.me(), before, before.change(devices.stream().map(Keyring.Device::id).toList(), d -> d.named(name)), null, answer(r));
        }
    }

    // ------------------------------------------------------------------ key packages

    private static byte[] packageArg(JsonElement e) {
        byte[] b = e.isJsonPrimitive() ? KeyFormat.bytes(e.getAsString(), 1, PACKAGE_MAX) : null;
        if (b == null) {
            throw new Hub.Refusal("keys.invalid");
        }
        return b;
    }

    /** The server does not read packages: a broken one only harms the account it comes from, and whoever gets it checks it. */
    private void publish(Hub.Request r) throws IOException {
        String device = signedIn(r);
        JsonElement a = r.body().get("packages");
        JsonElement last = r.body().get("lastResort");
        List<byte[]> packages = new ArrayList<>();
        if (a == null || !a.isJsonArray() || a.getAsJsonArray().size() > Persistence.PACKAGES) {
            throw new Hub.Refusal("keys.invalid");
        }
        a.getAsJsonArray().forEach(e -> packages.add(packageArg(e)));
        byte[] lastResort = last == null || last.isJsonNull() ? null : packageArg(last);
        if (packages.isEmpty() && lastResort == null) {
            throw new Hub.Refusal("keys.invalid");
        }
        if (!read(r.me()).active(device)) {
            throw new Hub.Refusal("device.unknown");
        }
        long now = System.currentTimeMillis();
        boolean withdrawn;
        synchronized (hub) {
            withdrawn = hub.privacy.withdrawn(r.me());
            if (hub.privacy.invisible(r.me())) {
                packages.clear(); // whoever is offline brings none, and in each is the day it was made
            }
        }
        boolean first = hub.store.supplied(List.of(device), now - packageMs).isEmpty();
        // a new last resort is given to everybody who asks and would tell that the player was there
        int count = hub.store.publish(device, packages, lastResort, withdrawn ? now - lastResortMs : Long.MAX_VALUE, now, now - packageMs);
        answer(r, r.ok().put("count", count));
        if (first) {
            synchronized (hub) {
                hub.chat.changed(r.me());
            }
        }
    }

    /**
     * One package of each device of a player, or only of those asked for. It is stored that they are gone before anybody gets
     * them. Whom the player does not show that they are there always gets the last resort: how fast the others are replaced would
     * tell. For an invisible player nothing is different from one who is offline. With {@code chat} the devices are of any
     * players of that group.
     */
    private Js.Obj claim(Hub.Request r) {
        String me = r.me();
        JsonElement only = r.body().get("devices");
        boolean all = only == null || only.isJsonNull();
        if (!all && !only.isJsonArray()) {
            throw invalid();
        }
        Set<String> players = new LinkedHashSet<>();
        if (r.body().has("chat")) {
            Circle c = hub.circles.get(hub.circles.memberArg(r, "chat"));
            if (all || only.getAsJsonArray().size() > CLAIM_MAX) {
                throw invalid();
            }
            for (JsonElement d : only.getAsJsonArray()) {
                String owner = d.isJsonPrimitive() ? owners.get(d.getAsString()) : null;
                if (owner != null && c.members().containsKey(owner)) {
                    players.add(owner);
                }
            }
        } else {
            players.add(Hub.uuidArg(r.body()));
        }
        players.forEach(p -> hub.limits.check(me + p, Limit.RATE_CLAIMS_PLAYER)); // all or none
        players.forEach(p -> hub.limits.take(me, p, Limit.RATE_CLAIMS_PLAYER));
        // whom the player does not show that they are there gets something else
        Map<Boolean, List<String>> devices = new HashMap<>();
        for (String p : players) {
            active(seen(me, p)).stream().filter(d -> all || only.getAsJsonArray().contains(Js.prim(d)))
                    .forEach(d -> devices.computeIfAbsent(hub.privacy.showsOnline(p, me), k -> new ArrayList<>()).add(d));
        }
        int perDay = hub.limits.size(Limit.PACKAGES_DAY);
        if (devices.isEmpty()) {
            return r.ok().put("packages", new JsonArray());
        }
        return later(r, () -> {
            long now = System.currentTimeMillis();
            List<Persistence.Issued> issued = new ArrayList<>();
            for (Map.Entry<Boolean, List<String>> e : devices.entrySet()) {
                issued.addAll(hub.store.claim(e.getValue(), e.getKey() ? perDay : 0, now, now - packageMs));
            }
            Map<String, JsonObject> packages = new LinkedHashMap<>();
            issued.stream().filter(i -> i.data() != null).forEach(i -> packages.put(i.device(), Js.obj().put("device", i.device())
                    .put("data", KeyFormat.text(i.data())).put("lastResort", i.lastResort()).json()));
            synchronized (hub) {
                // one may have gone meanwhile
                packages.keySet().removeIf(d -> !active(seen(me, owners.get(d))).contains(d));
                answer(r, r.ok().put("packages", Js.array(List.copyOf(packages.values()), x -> x)));
                for (Persistence.Issued i : issued) {
                    String player = owners.get(i.device());
                    if (player != null && i.left() < PACKAGES_LOW && !hub.privacy.invisible(player)) {
                        hub.sessions(player).stream().filter(c -> i.device().equals(c.device)).forEach(c -> c.conn.send(low(i.left())));
                    }
                }
            }
        });
    }

    private static List<String> active(Keyring k) {
        return k.identity() == null ? List.of()
                : k.identity().list().entries().stream().map(DeviceList.Entry::id).filter(k::active).toList();
    }

    /** Regularly, off the lock: nobody takes a package that is older. Must not throw, or the timer stops. */
    void forgetPackages() {
        try {
            hub.store.forgetPackages(System.currentTimeMillis() - packageMs);
        } catch (IOException e) {
            failed(e);
        } catch (RuntimeException e) {
            Log.warn("Removing old key packages failed: " + Log.where(e));
        }
    }

    /** How many packages each device of an account has. Off the lock. */
    Map<String, Integer> packages(String uuid) throws IOException {
        List<String> ids = active(read(uuid));
        return ids.isEmpty() ? Map.of() : hub.store.packages(ids, System.currentTimeMillis() - packageMs);
    }
}
