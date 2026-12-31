package dev.lumora.social.e2ee;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Carrying messages between the library and the server, and what views see; the library itself is tested in Rust. */
class ChatsTest {
    private static final String ME = "9".repeat(32);
    private static final String ALEX = "1".repeat(32);
    private static final String DEVICE = "d".repeat(32);
    private static final String GROUP = "a5".repeat(16);

    private record Call(JsonObject body, CompletableFuture<JsonObject> answer) {
    }

    /** Stands for the library: remembers the commands and answers with what the test put into {@link #out}. */
    private final class Library {
        final List<JsonObject> commands = new CopyOnWriteArrayList<>();
        /** What the next command with this name brings out. */
        final java.util.Map<String, JsonObject> out = new java.util.concurrent.ConcurrentHashMap<>();
        volatile int messages;
        volatile int unread;

        JsonObject answer(JsonObject command) {
            commands.add(command);
            String what = Js.str(command, "do", "");
            return switch (what) {
                case "chats" -> result(Js.array(messages == 0 ? List.of() : List.of(Js.obj().put("uuid", ALEX).put("last", line(messages))
                        .put("unread", unread).put("held", 0).json()), x -> x));
                case "history" -> {
                    long before = Js.num(command, "before", 0);
                    int end = before == 0 ? messages : (int) before - 1;
                    List<JsonObject> l = new ArrayList<>();
                    for (int n = Math.max(1, end - Chats.PAGE + 1); n <= end; n++) {
                        l.add(line(n));
                    }
                    yield result(Js.array(l, x -> x));
                }
                case "pins", "search" -> result(new JsonArray());
                default -> {
                    if (what.equals("read")) {
                        unread = 0;
                    }
                    JsonObject o = out.remove(what);
                    Js.Obj answer = Js.obj().put("out", o == null ? new JsonObject() : o);
                    if (what.equals("found") || what.equals("edit")) {
                        answer.put("result", Js.obj().put("uuid", GROUP).put("wish", 5).json());
                    }
                    yield answer.json();
                }
            };
        }

        private JsonObject result(JsonArray a) {
            return Js.obj().put("result", a).json();
        }

        private JsonObject line(int n) {
            return Js.obj().put("n", n).put("id", String.format("%032x", n)).put("uuid", ALEX).put("mine", false).put("at", 1000L + n)
                    .put("kind", "text").put("state", "sent").put("text", "Nachricht " + n).json();
        }

        List<JsonObject> named(String what) {
            return commands.stream().filter(c -> Js.str(c, "do", "").equals(what)).toList();
        }
    }

    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final List<JsonObject> sent = new CopyOnWriteArrayList<>();
    private final List<String> events = new CopyOnWriteArrayList<>();
    private final FakeStore store = new FakeStore(ME);
    private final Library library = new Library();
    private final DeviceKeys keys = new DeviceKeys(() -> store);
    private final Chats chats = keys.chats();

    @BeforeEach
    void open() throws Exception {
        store.chat = library::answer;
        keys.attach(new DeviceKeys.Link() {
            @Override
            public CompletableFuture<JsonObject> call(Js.Obj body) {
                return CompletableFuture.completedFuture(new JsonObject());
            }

            @Override
            public void changed() {
            }

            @Override
            public void warn(String uuid, DeviceKeys.Trust what) {
            }

            @Override
            public void resetRequested(long due) {
            }
        });
        chats.attach(new Chats.Link() {
            @Override
            public CompletableFuture<JsonObject> call(JsonObject body) {
                Call c = new Call(body, new CompletableFuture<>());
                calls.add(c);
                return c.answer;
            }

            @Override
            public void send(JsonObject body) {
                sent.add(body);
            }

            @Override
            public void changed(String uuid) {
            }

            @Override
            public void message(Chats.Line m, boolean mentioned) {
                events.add((mentioned ? "mentioned " : "message ") + m.text());
            }

            @Override
            public void failed(String uuid, SocialText why) {
                events.add("failed " + why.code);
            }

            @Override
            public List<String> groups() {
                return List.of(GROUP);
            }

            @Override
            public boolean tellsRead(String uuid) {
                return false;
            }
        });
        keys.start();
        assertTrue(keys.ready(ME, 10_000));
    }

    @AfterEach
    void close() {
        assertEquals(List.of(), store.strangers, "the library is called on its own thread only");
        keys.close();
    }

    private static void until(BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "nothing happened");
            Thread.sleep(5);
        }
    }

    /** Signed in, with {@code request} as what the library wants to know first. */
    private void connect(boolean known) throws InterruptedException {
        library.out.put("connected", request(7, "mls.sync"));
        byte[] sig = new byte[64];
        java.util.Arrays.fill(sig, (byte) 1);
        JsonObject identity = Js.obj().put("list", Base64.getEncoder().encodeToString(FakeStore.list("me 1", "a".repeat(32), DEVICE)))
                .put("sig", Base64.getEncoder().encodeToString(sig)).put("blocked", new JsonArray()).json();
        keys.connected(Js.obj().put("challenge", Base64.getEncoder().encodeToString(new byte[32])).put("identity", identity).json(), ME,
                List.of(), known);
        until(() -> keys.status().state() == DeviceKeys.State.READY);
    }

    private static JsonObject request(long id, String op) {
        JsonArray a = new JsonArray();
        a.add(Js.obj().put("id", id).put("body", Js.op(op).json()).json());
        return Js.obj().put("requests", a).json();
    }

    @Test
    void requestsGoOutAndAnswersComeBack() throws Exception {
        connect(true);
        until(() -> calls.size() == 1);
        assertEquals("mls.sync", Js.str(calls.get(0).body, "op", ""));
        library.out.put("answered", request(0, "mls.ack"));
        calls.get(0).answer.complete(Js.obj().put("more", false).json());
        until(() -> sent.size() == 1);
        assertEquals("mls.ack", Js.str(sent.get(0), "op", ""));
        JsonObject answered = library.named("answered").get(0);
        assertEquals(7, Js.num(answered, "id", 0));
        assertFalse(Js.bool(Js.obj(answered, "answer"), "more", true));
    }

    @Test
    void aRefusalHasItsCodeAndAMissingAnswerHasNone() throws Exception {
        connect(true);
        until(() -> calls.size() == 1);
        library.out.put("answered", request(8, "mls.sync"));
        calls.get(0).answer.completeExceptionally(new SocialClient.SocialException(new SocialText("chat.sync_first", List.of(), "")));
        until(() -> calls.size() == 2);
        assertEquals("chat.sync_first", Js.str(library.named("answered").get(0), "code", null));
        calls.get(1).answer.completeExceptionally(new java.util.concurrent.TimeoutException());
        until(() -> library.named("answered").size() == 2);
        assertEquals("", Js.str(library.named("answered").get(1), "code", null));
    }

    @Test
    void anAnswerOfAnOlderConnectionCountsForNothing() throws Exception {
        connect(true);
        until(() -> calls.size() == 1);
        keys.disconnected();
        until(() -> library.named("disconnected").size() == 1);
        calls.get(0).answer.complete(new JsonObject());
        connect(true);
        until(() -> calls.size() == 2);
        assertEquals(List.of(), library.named("answered"));
    }

    @Test
    void anOlderServerIsAskedNothing() throws Exception {
        connect(false);
        chats.pushed(Js.op("mls.changed").put("uuid", ALEX).json());
        chats.say(ALEX, "Hallo", null, false).get(10, TimeUnit.SECONDS); // waits in the library
        assertEquals(List.of(), library.named("connected"));
        assertEquals(List.of(), library.named("pushed"));
        assertEquals(List.of(), calls);
    }

    @Test
    void pushesKeepTheirOrder() throws Exception {
        connect(true);
        for (int i = 0; i < 200; i++) {
            chats.pushed(Js.op("mls.entry").put("n", i).json());
        }
        List<Long> got = new ArrayList<>();
        until(() -> {
            got.clear();
            library.named("pushed").forEach(c -> Js.list(c, "messages", x -> x).forEach(m -> got.add(Js.num(m, "n", -1))));
            return got.size() == 200;
        });
        for (int i = 0; i < 200; i++) {
            assertEquals(i, got.get(i));
        }
    }

    @Test
    void aHistoryIsReadInPartsAndOnlyWhatIsSeenCountsAsRead() throws Exception {
        library.messages = 120;
        library.unread = 3;
        chats.visible(false);
        library.out.put("write", Js.obj().put("chats", Js.array(List.of(ALEX), Js::prim)).json());
        chats.say(ALEX, "Hallo", null, false).get(10, TimeUnit.SECONDS);
        until(() -> chats.unread(ALEX) == 3);
        chats.focus(ALEX);
        until(() -> chats.history(ALEX) != null);
        assertEquals(50, chats.history(ALEX).lines().size());
        assertEquals(71, chats.history(ALEX).lines().get(0).n());
        assertFalse(chats.history(ALEX).complete());
        assertNull(chats.history(ME));
        assertEquals(List.of(), library.named("read"), "nobody is looking");

        chats.older();
        until(() -> chats.history(ALEX).lines().size() == 100);
        chats.older();
        until(() -> chats.history(ALEX).complete());
        assertEquals(120, chats.history(ALEX).lines().size());
        assertEquals("Nachricht 1", chats.history(ALEX).lines().get(0).text());

        library.out.put("read", Js.obj().put("chats", Js.array(List.of(ALEX), Js::prim)).json());
        chats.visible(true);
        until(() -> chats.unread(ALEX) == 0);
        assertFalse(Js.bool(library.named("read").get(0), "tell", true));
        assertEquals(1, library.named("read").size());
    }

    @Test
    void newMessagesAndRefusalsAreTold() throws Exception {
        connect(true);
        library.messages = 1;
        library.out.put("pushed", Js.obj().put("new", Js.array(List.of(library.line(1)), x -> x))
                .put("failed", Js.obj().put(ALEX, "chat.muted").json()).json());
        chats.pushed(Js.op("mls.entry").json());
        until(() -> events.size() == 2);
        assertEquals(List.of("message Nachricht 1", "failed chat.muted"), events);
    }

    /** However much came while the player was away, each chat is told once. */
    @Test
    void newMessagesOfOneChatAreToldTogether() throws Exception {
        connect(true);
        JsonObject first = Js.obj().putAll(library.line(1)).put("mentioned", true).json();
        library.out.put("pushed", Js.obj().put("new", Js.array(List.of(first, library.line(2)), x -> x)).json());
        chats.pushed(Js.op("mls.entry").json());
        until(() -> events.size() == 1);
        assertEquals(List.of("mentioned Nachricht 2"), events);
    }

    private static JsonObject done(String error) {
        Js.Obj d = Js.obj().put("wish", 5);
        return Js.obj().put("done", Js.array(List.of((error == null ? d : d.put("error", error)).json()), x -> x)).json();
    }

    private static String code(CompletableFuture<?> f) {
        CompletionException e = assertThrows(CompletionException.class, () -> f.orTimeout(10, TimeUnit.SECONDS).join());
        return SocialClient.SocialException.textOf(e).code;
    }

    @Test
    void theLibraryHearsWhichGroupsThereAre() throws Exception {
        connect(true);
        until(() -> library.named("groups").size() == 1);
        assertEquals(GROUP, library.named("groups").get(0).getAsJsonArray("chats").get(0).getAsString());
        List<String> order = library.commands.stream().map(c -> Js.str(c, "do", "")).toList();
        assertTrue(order.indexOf("connected") < order.indexOf("groups"));
    }

    @Test
    void aChangeOfAGroupEndsWhenItIsMade() throws Exception {
        connect(true);
        CompletableFuture<String> made = chats.found(" Squad ", "", "flag", 0x4F7CFF);
        until(() -> library.named("found").size() == 1);
        assertEquals("Squad", Js.str(library.named("found").get(0), "name", ""));
        assertFalse(made.isDone(), "the server has not agreed yet");
        library.out.put("pushed", done(null));
        chats.pushed(Js.op("group").json());
        assertEquals(GROUP, made.get(10, TimeUnit.SECONDS));
    }

    @Test
    void aChangeOfAGroupSaysWhyItCannotBe() throws Exception {
        connect(true);
        until(() -> calls.size() == 1);
        // the library knows why
        library.out.put("edit", done("chat.outside"));
        assertEquals("client.group_outside", code(chats.invite(GROUP, ALEX)));

        // the server knows why, with everything it said about it
        library.out.put("edit", request(9, "mls.commit"));
        CompletableFuture<Void> link = chats.link(GROUP, 1, 1_000);
        until(() -> calls.size() == 2);
        library.out.put("answered", done("group.too_many_links"));
        calls.get(1).answer.completeExceptionally(new SocialClient.SocialException(new SocialText("group.too_many_links", List.of("10"), "")));
        CompletionException e = assertThrows(CompletionException.class, () -> link.orTimeout(10, TimeUnit.SECONDS).join());
        assertEquals(List.of("10"), SocialClient.SocialException.textOf(e).args);
    }

    @Test
    void withoutAConnectionNoGroupChanges() throws Exception {
        assertEquals("client.not_connected", code(chats.assign(GROUP, ALEX, Chats.ADMIN)));
        connect(true);
        CompletableFuture<Void> waiting = chats.assign(GROUP, ALEX, Chats.ADMIN);
        until(() -> library.named("edit").size() == 1);
        keys.disconnected();
        assertEquals("client.disconnected", code(waiting));
    }

    @Test
    void theLibraryIsAskedAgainWhenItWants() throws Exception {
        connect(true);
        library.out.put("pushed", Js.obj().put("now", 5_000).put("wake", 5_060).json());
        chats.pushed(Js.op("mls.changed").json());
        until(() -> library.named("step").size() == 1);
    }

    @Test
    void whatCannotBeWrittenIsSaid() throws Exception {
        store.broken = true;
        CompletionException e = assertThrows(CompletionException.class, () -> chats.say(ALEX, "Hallo", null, false).join());
        assertEquals("client.chat_failed", SocialClient.SocialException.textOf(e).code);
        store.broken = false;
    }
}
