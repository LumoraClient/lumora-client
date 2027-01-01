package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.ChatMessage;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The hub with a check at "Mojang" and a store the test controls. */
class HubTest {
    private static final Profile MAX = SocialServerTest.MAX;
    private static final Profile TOBY = SocialServerTest.TOBY;

    /** Keeps nothing; can be told to fail. */
    private static final class Memory implements Persistence {
        volatile boolean broken;
        final List<ChatMessage> stored = new CopyOnWriteArrayList<>();
        private final List<ChatMessage> queued = new CopyOnWriteArrayList<>();

        @Override
        public State load() {
            return new State();
        }

        @Override
        public Write prepare(State s) {
            return prepareMessages(s.nextMessageId);
        }

        @Override
        public Write prepareMessages(long nextMessageId) {
            return () -> {
                if (broken) {
                    throw new IOException("no database");
                }
                stored.addAll(queued);
                queued.clear();
                return Set.of();
            };
        }

        @Override
        public void append(ChatMessage m, String nonce) {
            queued.add(m);
        }

        @Override
        public void update(ChatMessage m, Collection<ChatMessage> conversation) {
        }

        @Override
        public void deleteConversation(String conv) {
        }
    }

    private final Memory store = new Memory();
    private final State state = new State();
    private Hub hub;
    private WsServer server;

    @BeforeAll
    static void quiet() {
        Log.quiet = true;
    }

    private void start(Hub.Verifier verifier) throws IOException {
        hub = new Hub(store, state, verifier, false);
        server = new WsServer(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), null, hub);
    }

    @AfterEach
    void stop() {
        if (server != null) { // not every test needs one
            server.close();
            hub.shutdown();
        }
    }

    @Test
    void theLoginIdCannotBeOneOfAMinecraftServer() throws Exception {
        start((name, id) -> MAX);
        try (RawClient c = RawClient.open(server.port(), MAX)) {
            assertTrue(Js.str(c.await("challenge"), "serverId", "").matches("0[0-9a-f]{39}"));
        }
    }

    @Test
    void aConnectionThatEndsDuringTheCheckIsNotLoggedIn() throws Exception {
        CountDownLatch asked = new CountDownLatch(1);
        CountDownLatch answer = new CountDownLatch(1);
        CountDownLatch answered = new CountDownLatch(1);
        start((name, id) -> {
            asked.countDown();
            try {
                answer.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            answered.countDown();
            return MAX;
        });
        RawClient c = RawClient.open(server.port(), MAX);
        c.send("{\"op\":\"login\"}");
        assertTrue(asked.await(10, TimeUnit.SECONDS));
        c.close();
        Thread.sleep(300); // the server notices the end
        answer.countDown();
        assertTrue(answered.await(10, TimeUnit.SECONDS));
        Thread.sleep(200);
        assertEquals(0, hub.onlineUsers(), "no session without a connection");
    }

    @Test
    void whenMojangCannotBeReachedTheClientMayTryAgain() throws Exception {
        start((name, id) -> {
            throw new IOException("HTTP 503");
        });
        JsonObject r = Js.object(RawClient.rejected(server.port(), MAX));
        assertTrue(Js.bool(r, "retry", false));
        assertEquals("login.mojang_unreachable", Js.str(r, "code", ""));
        assertFalse(Js.str(r, "reason", "").isEmpty(), "text for older clients");
    }

    @Test
    void anUnknownSessionIsRejectedForGood() throws Exception {
        start((name, id) -> null);
        JsonObject r = Js.object(RawClient.rejected(server.port(), MAX));
        assertFalse(Js.bool(r, "retry", true));
        assertEquals("account.not_verified", Js.str(r, "code", ""));
    }

    @Test
    void messagesAreConfirmedAndDeliveredOnlyOnceStored() throws Exception {
        friends(MAX, TOBY);
        start((name, id) -> name.equals(MAX.name) ? MAX : TOBY);
        try (RawClient max = RawClient.login(server.port(), MAX); RawClient toby = RawClient.login(server.port(), TOBY)) {
            store.broken = true;
            max.send("{\"op\":\"msg.send\",\"rid\":77,\"conv\":\"" + Conv.dm(MAX.uuid, TOBY.uuid) + "\",\"text\":\"Hi\",\"nonce\":\"n1\"}");
            Thread.sleep(500);
            assertFalse(max.received.stream().anyMatch(m -> m.contains("\"rid\":77")), "not confirmed while it could get lost");
            assertFalse(toby.received.stream().anyMatch(m -> m.contains("\"msg\"")), "nor delivered");
            store.broken = false;
            toby.await("msg");
            SocialServerTest.await(() -> max.received.stream().anyMatch(m -> m.contains("\"rid\":77")), "confirmed");
            assertEquals(1, store.stored.size());
        }
    }

    /** Its id could be given to another message after a crash. */
    @Test
    void nobodySeesAMessageBeforeItIsStored() throws Exception {
        friends(MAX, TOBY);
        start((name, id) -> name.equals(MAX.name) ? MAX : TOBY);
        String conv = Conv.dm(MAX.uuid, TOBY.uuid);
        try (RawClient max = RawClient.login(server.port(), MAX); RawClient toby = RawClient.login(server.port(), TOBY)) {
            store.broken = true;
            max.send("{\"op\":\"msg.send\",\"conv\":\"" + conv + "\",\"text\":\"Geheim\",\"nonce\":\"n1\"}");
            for (RawClient c : List.of(max, toby)) {
                c.ok("{\"op\":\"msg.history\",\"conv\":\"" + conv + "\"}");
                c.ok("{\"op\":\"msg.search\",\"q\":\"geheim\"}");
                c.send("{\"op\":\"msg.read\",\"conv\":\"" + conv + "\",\"id\":99}");
            }
            try (RawClient again = RawClient.login(server.port(), MAX)) {
                for (RawClient c : List.of(max, toby, again)) {
                    assertFalse(c.received.stream().anyMatch(m -> m.contains("Geheim")), "seen before it was stored");
                }
            }
            store.broken = false;
            toby.await("msg");
            toby.ok("{\"op\":\"msg.search\",\"q\":\"geheim\"}");
        }
    }

    @Test
    void theSameNonceInAnotherConversationIsAnotherMessage() throws Exception {
        Profile sarah = SocialServerTest.SARAH;
        friends(MAX, TOBY);
        friends(MAX, sarah);
        start((name, id) -> name.equals(MAX.name) ? MAX : name.equals(TOBY.name) ? TOBY : sarah);
        try (RawClient max = RawClient.login(server.port(), MAX); RawClient toby = RawClient.login(server.port(), TOBY);
             RawClient other = RawClient.login(server.port(), sarah)) {
            String send = "{\"op\":\"msg.send\",\"conv\":\"%s\",\"text\":\"%s\",\"nonce\":\"n1\"}";
            max.ok(send.formatted(Conv.dm(MAX.uuid, TOBY.uuid), "eins"));
            max.ok(send.formatted(Conv.dm(MAX.uuid, TOBY.uuid), "eins"));
            max.ok(send.formatted(Conv.dm(MAX.uuid, sarah.uuid), "zwei"));
            toby.await("msg");
            other.await("msg");
            assertEquals(List.of("eins", "zwei"), store.stored.stream().map(m -> m.text).toList());
        }
    }

    @Test
    void acceptingRespectsTheFriendLimitOfBoth() throws Exception {
        user(MAX);
        user(TOBY);
        for (int i = 0; i < Rules.FRIENDS_MAX; i++) {
            friends(TOBY, new Profile(String.format("%032x", 0xabc000 + i), "P" + i));
        }
        state.requests.computeIfAbsent(TOBY.uuid, k -> new HashMap<>()).put(MAX.uuid, 1L);
        state.requests.computeIfAbsent(MAX.uuid, k -> new HashMap<>()).put(TOBY.uuid, 1L);
        start((name, id) -> name.equals(MAX.name) ? MAX : TOBY);
        try (RawClient max = RawClient.login(server.port(), MAX); RawClient toby = RawClient.login(server.port(), TOBY)) {
            assertEquals("friend.their_list_full", max.refused("{\"op\":\"friend.accept\",\"uuid\":\"" + TOBY.uuid + "\"}"));
            assertEquals("friend.list_full", toby.refused("{\"op\":\"friend.accept\",\"uuid\":\"" + MAX.uuid + "\"}"));
        }
        assertEquals(Rules.FRIENDS_MAX, state.friends.get(TOBY.uuid).size());
    }

    private void user(Profile p) {
        state.users.put(p.uuid, new State.User(p.uuid, p.name));
    }

    private void friends(Profile a, Profile b) {
        user(a);
        user(b);
        state.friends.computeIfAbsent(a.uuid, k -> new HashMap<>()).put(b.uuid, 1L);
        state.friends.computeIfAbsent(b.uuid, k -> new HashMap<>()).put(a.uuid, 1L);
    }

    /** Every code in the sources has its text, and there is no text without a use. */
    @Test
    void everyCodeHasAText() throws Exception {
        StringBuilder all = new StringBuilder();
        try (Stream<Path> files = Files.list(Path.of("src/main/java/dev/lumora/social/server"))) {
            for (Path p : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                all.append(Files.readString(p));
            }
        }
        // operations of the protocol and the keys of the limits are no texts
        String source = all.toString().replaceAll("(?:SILENT = Set|CAPS = List)\\.of\\([^)]*\\)|CAP = \"[^\"]*\"", "")
                .replaceAll("(?:\\.on\\w*|\\bop|\\b[A-Z_]+)\\(\"[a-z_.]+\"", "(");
        Set<String> used = new java.util.TreeSet<>();
        Matcher m = Pattern.compile("\"((?:account|block|chat|conv|device|duration|emote|friend|group|identity|keys|limits|login|msg|party|player|privacy|rate|report|request|sanction"
                + "|server|settings|status|world)\\.[a-z_.]+)\"").matcher(source);
        while (m.find()) {
            used.add(m.group(1));
        }
        assertEquals(List.of(), used.stream().filter(c -> !Texts.has(c)).toList());
        assertTrue(used.size() > 60, "found only " + used.size());
        try (Stream<String> lines = Files.lines(Path.of("src/main/resources/lang/de_de.json"))) {
            assertEquals(List.of(), lines.map(l -> l.strip().split("\"")).filter(p -> p.length > 3 && !source.contains("\"" + p[1] + "\""))
                    .map(p -> p[1]).toList(), "texts nobody uses");
        }
        assertEquals("Toby ist schon dein Freund.", Texts.text("friend.already", "Toby"));
        for (String[] t : new String[][]{{"1", "1 Min."}, {"60000", "1 Min."}, {"60001", "2 Min."}, {"3600000", "1 Std."},
                {"86399000", "24 Std."}, {"5400000", "1 Std. 30 Min."}}) {
            assertTrue(Texts.text("friend.cooldown", t[0]).contains(" in " + t[1] + " wieder"), Texts.text("friend.cooldown", t[0]));
        }
    }
}
