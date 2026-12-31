package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Many players at once: 200 connections in the normal tests, with {@code -Dlumora.load=1000} as many as wanted. They make
 * friends, write, also encrypted, ask for status lines, badges and suggestions, all lose the connection and come back. Every
 * player keeps to the limits of the server; the server runs with the memory it has in production.
 */
@Tag("load")
class LoadTest {
    private static final int CLIENTS = Integer.getInteger("lumora.load", 200);
    /** How many players each one asks to be friends; everybody ends up with twice as many. */
    private static final int ASKED = 3;
    private static final int TICKS = CLIENTS > 200 ? 14 : 8;
    /** At most 7 messages in 10 seconds of the 12 allowed: room for the ones around the reconnect. */
    private static final long TICK = TimeUnit.MILLISECONDS.toNanos(1500);
    private static final long SLOWEST_P99_MS = 2000;

    @TempDir
    Path data;

    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final List<Player> players = new ArrayList<>();
    private final Map<String, Queue<Long>> times = new ConcurrentHashMap<>();
    private final Queue<String> problems = new ConcurrentLinkedQueue<>();
    private final AtomicInteger retries = new AtomicInteger();
    private final Set<String> claimed = ConcurrentHashMap.newKeySet();
    /** Below the 128 connections that may wait to be accepted; the system would refuse some of the others. */
    private final Semaphore connecting = new Semaphore(100);
    private int port;

    private final class Player {
        final int n;
        final Profile self;
        /** Messages written to this player that arrived while connected. */
        final Set<String> arrived = ConcurrentHashMap.newKeySet();
        final BlockingQueue<JsonObject> pages = new LinkedBlockingQueue<>();
        final List<String> confirmed = new ArrayList<>();
        /** The chat with the next player; the server cannot read it and takes any bytes. */
        final byte[] group = E2ee.random(32);
        final List<String> secrets = new ArrayList<>();
        /** Encrypted messages that arrived while connected, in this order. */
        final Queue<String> told = new ConcurrentLinkedQueue<>();
        volatile WireClient wire;
        JsonObject last;
        private JsonObject welcome;
        /** The keys of this player; clients of 0.4.6 have none. */
        private volatile TestPc pc;

        Player(int n) {
            this.n = n;
            self = new Profile(String.format("%032x", 0x10ad0000L + n), "Load" + n);
        }

        Player other(int distance) {
            return players.get(Math.floorMod(n + distance, CLIENTS));
        }

        /** A server that is busy accepting refuses or drops a connection: try again a little later, like the real clients. */
        void connect(String as) throws IOException, InterruptedException {
            long start = System.nanoTime();
            WireClient c = null;
            for (int attempt = 1; c == null; attempt++) {
                connecting.acquire();
                try {
                    c = WireClient.open(port, this::told);
                } catch (IOException e) {
                    if (attempt == 6) {
                        throw e;
                    }
                    retries.incrementAndGet();
                } finally {
                    connecting.release();
                }
                if (c == null) {
                    TimeUnit.MILLISECONDS.sleep(100L << attempt);
                }
            }
            wire = c;
            welcome = c.login(self, "game", n % 4 == 0 ? List.of() : TestPlayer.CAPS); // old and new clients
            took(as, start);
        }

        /** What every new client does when it has connected; the first time it makes its identity. */
        void keys() throws IOException {
            if (n % 4 == 0) {
                return;
            }
            byte[] challenge = E2ee.b64(Js.str(Js.obj(welcome, "e2ee"), "challenge", ""));
            if (pc == null) {
                TestPc fresh = new TestPc(self.uuid, "PC");
                ask("identity.create", fresh.creation(challenge, "identity.create", E2ee.Key.create(), 1));
                pc = fresh;
            }
            ask("device.hello", pc.greeting(challenge, E2ee.GAME));
            List<String> packages = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                packages.add(E2ee.b64(MlsPackage.create(self.uuid, pc.game, false)));
            }
            ask("keys.publish", TestPc.packages(packages, null));
        }

        /** Only new clients have keys. */
        boolean encrypts() {
            return n % 4 != 0 && other(1).n % 4 != 0;
        }

        /** A device asks what waits for it before it takes part in anything. */
        void sync() throws IOException {
            if (n % 4 != 0) {
                ask("mls.sync", Js.op("mls.sync"));
            }
        }

        void startChat() throws IOException {
            if (encrypts()) {
                ask("mls.create", chat("mls.create").put("replaces", JsonNull.INSTANCE).put("welcome", E2ee.b64(E2ee.random(1000)))
                        .put("members", Js.array(List.of(pc.device(E2ee.GAME), other(1).pc.device(E2ee.GAME)), Js::prim)));
            }
        }

        private Js.Obj chat(String op) {
            return Js.op(op).put("uuid", other(1).self.uuid).put("id", E2ee.b64(E2ee.random(16))).put("group", E2ee.b64(group));
        }

        private void encrypted(int t) throws IOException {
            String text = "e-" + n + "-" + t;
            ask("mls.send", chat("mls.send").put("epoch", 1).put("data", E2ee.b64(ChatTest.bytes(text + " ".repeat(500))))
                    .put("proof", E2ee.b64(E2ee.random(32))));
            secrets.add(text);
        }

        /** Nothing was confirmed before the connection was lost: all of it waits, in the same order, and only once. */
        void checkWaiting() throws IOException {
            if (n % 4 == 0) {
                return;
            }
            List<String> all = new ArrayList<>();
            for (boolean more = true; more; ) {
                JsonObject page = ask("mls.sync", Js.op("mls.sync").json());
                List<JsonObject> entries = Js.list(page, "entries", x -> x);
                entries.stream().filter(Player.this::isSecret).forEach(e -> all.add(ChatTest.text(e).strip()));
                if (!entries.isEmpty()) {
                    wire.send(Js.op("mls.ack").put("n", Js.num(entries.get(entries.size() - 1), "n", 0)).toString()); // has no answer
                }
                more = Js.bool(page, "more", false);
            }
            List<String> expected = other(-1).secrets;
            if (!all.equals(expected) || !List.copyOf(told).equals(expected)) {
                problems.add("encrypted for " + self + ": " + expected + ", arrived " + told + ", waiting " + all);
            }
        }

        private boolean isSecret(JsonObject entry) {
            return "message".equals(Js.str(entry, "kind", "")) && entry.has("data");
        }

        void discover() throws IOException {
            if (n % 4 != 0) {
                ask("discover.list", Js.op("discover.list"));
                ask("feed.list", Js.op("feed.list"));
            }
        }

        /** The keys of friends, as before a first encrypted message. */
        void askForKeys() throws IOException {
            for (int i = 1; i <= ASKED && n % 4 != 0; i++) {
                ask("identity.get", Js.op("identity.get").put("uuid", other(i).self.uuid).json());
                List<String> packages = Js.list(ask("keys.claim", Js.op("keys.claim").put("uuid", other(i).self.uuid).json()), "packages",
                        p -> Js.str(p, "data", ""));
                if (packages.size() != (other(i).pc == null ? 0 : 1) || !claimed.addAll(packages) && !packages.isEmpty()) {
                    problems.add(packages.size() + " packages of " + other(i).self + ", or one was given out twice");
                }
            }
        }

        private void told(JsonObject o) {
            String op = Js.str(o, "op", "");
            if (op.equals("history")) {
                pages.add(o);
            } else if (op.equals("mls.entry") && isSecret(o)) {
                told.add(ChatTest.text(o).strip());
            } else if (op.equals("msg")) {
                JsonObject m = Js.obj(o, "message");
                if (!self.uuid.equals(Js.str(m, "sender", "")) && !arrived.add(Js.str(m, "text", ""))) {
                    problems.add("delivered twice: " + m);
                }
            }
        }

        void ask(String as, Js.Obj request) throws IOException {
            ask(as, request.json());
        }

        JsonObject ask(String as, JsonObject request) throws IOException {
            long start = System.nanoTime();
            JsonObject r = wire.call(request);
            took(as, start);
            if (!"ok".equals(Js.str(r, "op", ""))) {
                problems.add(as + " refused: " + r);
            }
            return r;
        }

        private Js.Obj message(int k) {
            return Js.op("msg.send").put("conv", Conv.dm(self.uuid, other(1).self.uuid)).put("text", text(k))
                    .put("nonce", "n" + n + "-" + k);
        }

        String text(int k) {
            return "l-" + n + "-" + k;
        }

        /** A while in the game: writing, and asking for the status lines and badges of the players around. */
        void play(long start) throws IOException {
            JsonArray near = new JsonArray();
            for (int i = 1; i <= 20; i++) {
                near.add(Js.prim(other(i).self.uuid));
            }
            // spread over one tick, as players are
            long next = start + TICK / CLIENTS * n;
            for (int t = 0; t < TICKS; t++) {
                for (long wait = next - System.nanoTime(); wait > 0; wait = next - System.nanoTime()) {
                    LockSupport.parkNanos(wait);
                }
                next = System.nanoTime() + TICK; // after a delay nothing is caught up, that would break the limits
                ask("msg.send", message(t));
                confirmed.add(text(t));
                if (t % 2 == 0) {
                    ask("status.set", Js.op("status.set").put("key", "spotify").put("text", "Song " + t).put("scope", "all"));
                }
                ask("status.get", Js.op("status.get").put("key", "spotify").put("uuids", near));
                if (t % 3 == 0) {
                    ask("lumora.who", Js.op("lumora.who").put("uuids", near));
                }
                if (t % 4 == 1) {
                    wire.send(Js.op("presence").put("presence", Js.obj().put("state", "MULTIPLAYER")
                            .put("detail", "mc" + t + ".example.net").put("version", "1.8.9").json()).toString());
                }
                if (t % 4 == 3) {
                    ask("cosmetics.watch", Js.op("cosmetics.watch").put("uuids", near));
                }
                if (n % 4 != 0) {
                    phase2(t);
                }
                if (encrypts()) {
                    encrypted(t);
                }
            }
        }

        /** What only new clients do; everything of it is told to friends or stored. */
        private void phase2(int t) throws IOException {
            String friend = other(1).self.uuid;
            switch (t % 4) {
                case 0 -> ask("status.text.set", Js.op("status.text.set").put("text", "Text " + t).put("emoji", "house").put("until", 0));
                case 1 -> ask("friend.meta", Js.op("friend.meta").put("uuid", friend).put("favorite", t % 8 == 1).put("position", t));
                case 2 -> ask("presence.afk", Js.op("presence.afk").put("afk", t % 8 == 2));
                default -> {
                    ask("privacy.set", Js.op("privacy.set").put("key", "server").put("level", t % 8 == 3 ? "nobody" : "friends"));
                    ask("player.card", Js.op("player.card").put("uuid", friend));
                }
            }
        }

        /** Loses the connection right after sending, before the answer. */
        void drop() {
            last = message(TICKS).json();
            wire.request(last);
            wire.close();
        }

        void sendAgain() throws IOException {
            JsonObject r = wire.call(last);
            if ("ok".equals(Js.str(r, "op", ""))) {
                confirmed.add(text(TICKS));
            } else {
                problems.add("message sent again refused: " + r);
            }
        }

        /** The stored conversation holds every confirmed message once. */
        void checkHistory() throws IOException {
            wire.ok(Js.op("msg.history").put("conv", Conv.dm(self.uuid, other(1).self.uuid)).put("before", 0).put("limit", 100));
            JsonObject page = pages.poll(); // told before the ok
            List<String> stored = new ArrayList<>();
            for (JsonObject m : Js.list(page, "messages", x -> x)) {
                if (self.uuid.equals(Js.str(m, "sender", ""))) {
                    stored.add(Js.str(m, "text", ""));
                }
            }
            if (!stored.equals(confirmed)) {
                problems.add("messages of " + self + " are " + stored + ", confirmed were " + confirmed);
            }
        }
    }

    private interface Work {
        void run(Player p) throws Exception;
    }

    private void each(Work work) throws Exception {
        List<Future<?>> all = new ArrayList<>();
        for (Player p : players) {
            all.add(threads.submit(() -> {
                work.run(p);
                return null;
            }));
        }
        for (Future<?> f : all) {
            f.get(120, TimeUnit.SECONDS);
        }
    }

    private void took(String what, long start) {
        times.computeIfAbsent(what, k -> new ConcurrentLinkedQueue<>()).add(System.nanoTime() - start);
    }

    /** {@code count, p50, p95, p99} in milliseconds. */
    private static double[] percentiles(Iterable<Queue<Long>> samples) {
        List<Long> l = new ArrayList<>();
        samples.forEach(l::addAll);
        long[] sorted = l.stream().mapToLong(Long::longValue).sorted().toArray();
        double[] r = {sorted.length, 0, 0, 0};
        int[] p = {50, 95, 99};
        for (int i = 0; i < 3 && sorted.length > 0; i++) {
            r[i + 1] = sorted[Math.min(sorted.length - 1, sorted.length * p[i] / 100)] / 1e6;
        }
        return r;
    }

    private static void report(StringBuilder b, String what, double[] p) {
        b.append(String.format(Locale.ROOT, "  %-16s %7.0f  p50 %7.1f ms  p95 %7.1f ms  p99 %7.1f ms%n", what, p[0], p[1], p[2], p[3]));
    }

    @Test
    @Timeout(420)
    void manyPlayersAtOnceLoseNothing() throws Exception {
        assertTrue(CLIENTS >= 50, "-Dlumora.load has to be 50 or more");
        for (int i = 0; i < CLIENTS; i++) {
            players.add(new Player(i));
        }
        try (TestPostgres postgres = new TestPostgres();
             ServerProcess server = new ServerProcess(data.resolve("server"), postgres.create("lumora_load"), "-Xms128m", "-Xmx512m",
                     "-XX:+UseG1GC")) {
            port = server.port();
            long empty = server.memory();
            StringBuilder report = new StringBuilder("LoadTest: " + CLIENTS + " connections\n");

            long start = System.nanoTime();
            each(p -> p.connect("login"));
            report.append(String.format(Locale.ROOT, "  first logins     %.0f/s%n", CLIENTS / ((System.nanoTime() - start) / 1e9)));

            each(p -> {
                for (int i = 1; i <= ASKED; i++) {
                    p.ask("friend.request", Js.op("friend.request").put("name", p.other(i).self.name));
                }
            });
            each(p -> {
                for (int i = 1; i <= ASKED; i++) {
                    p.ask("friend.accept", Js.op("friend.accept").put("uuid", p.other(-i).self.uuid));
                }
            });
            each(Player::keys);
            each(Player::sync);
            each(Player::startChat);
            times.keySet().removeIf(k -> !k.equals("login")); // all at once and once in a lifetime: not what is measured

            Map<String, Queue<Long>> logins = Map.of("login", times.remove("login"));
            long playing = System.nanoTime();
            each(p -> p.play(playing));
            int sent = players.stream().mapToInt(p -> p.confirmed.size()).sum();
            Map<String, Queue<Long>> requests = new TreeMap<>(times);
            times.clear();
            long lost = -1;
            for (long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30); lost != 0 && System.nanoTime() < end; ) {
                lost = players.stream().mapToLong(p -> p.confirmed.stream().filter(t -> !p.other(1).arrived.contains(t)).count()).sum();
                if (lost > 0) {
                    TimeUnit.MILLISECONDS.sleep(20); // the last ones are on their way
                }
            }

            each(Player::drop);
            start = System.nanoTime();
            each(p -> p.connect("login again"));
            double again = CLIENTS / ((System.nanoTime() - start) / 1e9);
            each(Player::sendAgain);
            each(Player::keys);
            each(Player::askForKeys);
            each(Player::checkWaiting);
            each(Player::discover);
            each(Player::checkHistory);
            long used = server.memory();
            long closed = players.stream().filter(p -> p.wire.isClosed()).count();

            double[] all = percentiles(requests.values());
            logins.forEach((k, v) -> report(report, k, percentiles(List.of(v))));
            requests.forEach((k, v) -> report(report, k, percentiles(List.of(v))));
            report(report, "all requests", all);
            report.append(String.format(Locale.ROOT, "  all back at once %.0f/s, %d tries again%n", again, retries.get()));
            times.forEach((k, v) -> report(report, k, percentiles(List.of(v))));
            report.append(String.format(Locale.ROOT, "  server heap      %.1f MB, %.1f KB for each player (%.1f MB empty)%n",
                    used / 1048576.0, (used - empty) / 1024.0 / CLIENTS, empty / 1048576.0));
            report.append("  messages         ").append(sent).append(" delivered live, ").append(lost).append(" lost");
            System.out.println(report);

            assertEquals(List.of(), problems.stream().limit(20).toList());
            assertEquals(0, lost, "confirmed, but never delivered");
            assertEquals(CLIENTS * TICKS, sent);
            assertEquals(0, closed, "connections the server ended");
            assertEquals(List.of(), List.copyOf(server.trouble));
            assertTrue(all[3] < SLOWEST_P99_MS, "p99 of all requests: " + Arrays.toString(all));
        } finally {
            players.stream().map(p -> p.wire).filter(w -> w != null).forEach(WireClient::close);
            threads.shutdownNow();
        }
    }
}
