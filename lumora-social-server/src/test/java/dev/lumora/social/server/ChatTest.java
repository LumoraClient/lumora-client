package dev.lumora.social.server;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Encrypted direct chats as the server sees them: what is in them are only bytes here. */
@Timeout(240)
class ChatTest extends DeviceFixture {
    private static final long KEEP = ChatService.keepMs;
    private static final int WAITING = ChatService.waitingMax;

    /** A device in a chat, connected or not. */
    final class Device {
        final Profile player;
        final Profile other;
        final TestPc pc;
        final int kind;
        final String id;
        TestPlayer on;
        /** What it was given and did not have yet, in this order. */
        final List<JsonObject> entries = new ArrayList<>();
        private int pushed;

        Device(Profile player, Profile other, TestPc pc, int kind) {
            this.player = player;
            this.other = other;
            this.pc = pc;
            this.kind = kind;
            id = pc.device(kind);
        }

        /** A fresh connection that proved the device, but did not ask for anything. */
        Device connected() throws IOException {
            on = pc.hello(connect(player, TestPc.kind(kind)), kind);
            pushed = 0;
            return this;
        }

        Device synced() throws IOException {
            connected();
            sync();
            return this;
        }

        /** Asks until nothing more waits; how many pages that were. */
        int sync() throws IOException {
            for (int pages = 1; ; pages++) {
                JsonObject page = page();
                if (!page.getAsJsonArray("entries").isEmpty()) {
                    ack(Js.num(entries.get(entries.size() - 1), "n", 0));
                }
                if (!Js.bool(page, "more", true)) {
                    return pages;
                }
            }
        }

        JsonObject page() throws IOException {
            JsonObject page = on.ok("{'op':'mls.sync'}");
            entries.addAll(Js.list(page, "entries", x -> x));
            return page;
        }

        void ack(long n) throws IOException {
            on.ok("{'op':'mls.ack','n':" + n + "}");
        }

        /** With what was sent to it by itself since. */
        List<JsonObject> read() throws IOException {
            on.wire.sync();
            List<JsonObject> all = on.all("mls.entry");
            entries.addAll(all.subList(pushed, all.size()));
            pushed = all.size();
            return entries;
        }

        /** What it can read, in the order of the server. */
        List<String> texts() throws IOException {
            return read().stream().filter(e -> "message".equals(Js.str(e, "kind", ""))).map(e -> e.has("data") ? text(e) : "own").toList();
        }

        Js.Obj request(String op) {
            return Js.op(op).put("uuid", other.uuid).put("id", E2ee.b64(E2ee.random(16)));
        }

        String create(byte[] group, byte[] replaces, Device... members) throws IOException {
            return TestPc.code(on, request("mls.create").put("group", E2ee.b64(group))
                    .put("replaces", replaces == null ? JsonNull.INSTANCE : Js.prim(E2ee.b64(replaces)))
                    .put("welcome", E2ee.b64(bytes("welcome"))).put("members", ids(members)).json());
        }

        JsonObject message(byte[] group, long epoch, String text) {
            return request("mls.send").put("group", E2ee.b64(group)).put("epoch", epoch).put("data", E2ee.b64(bytes(text)))
                    .put("proof", E2ee.b64(E2ee.random(32))).json();
        }

        /** What a client does: beside the message goes what fixes its content. Gives what the others get as the proof. */
        JsonObject say(byte[] group, long epoch, byte[] content, Device to) throws IOException {
            TestPc.ok(on, request("mls.send").put("group", E2ee.b64(group)).put("epoch", epoch).put("data", E2ee.b64(E2ee.random(40)))
                    .put("proof", E2ee.b64(Franking.value(content))).json());
            JsonObject entry = to.read().get(to.entries.size() - 1);
            assertEquals(Js.str(entry, "proof", "-"), Js.str(read().get(entries.size() - 1), "proof", ""), "the same for the sender");
            byte[] proof = E2ee.b64(Js.str(entry, "proof", ""));
            assertArrayEquals(Franking.value(content), Arrays.copyOf(proof, 32));
            return Js.obj().put("content", E2ee.b64(content)).put("at", Js.num(entry, "at", 0))
                    .put("stamp", E2ee.b64(Arrays.copyOfRange(proof, 32, 64))).json();
        }

        String send(byte[] group, long epoch, String text) throws IOException {
            return TestPc.code(on, message(group, epoch, text));
        }

        String commit(byte[] group, long epoch, List<Device> add, List<Device> remove) throws IOException {
            return commit(group, epoch, bytes("commit"), add, remove);
        }

        String commit(byte[] group, long epoch, byte[] commit, List<Device> add, List<Device> remove) throws IOException {
            Js.Obj o = request("mls.commit").put("group", E2ee.b64(group)).put("epoch", epoch).put("commit", E2ee.b64(commit))
                    .put("add", ids(add.toArray(Device[]::new))).put("remove", ids(remove.toArray(Device[]::new)));
            return TestPc.code(on, (add.isEmpty() ? o : o.put("welcome", E2ee.b64(bytes("welcome")))).json());
        }

        JsonObject state() throws IOException {
            return on.ok("{'op':'mls.state','uuid':'" + other.uuid + "'}");
        }

        Set<String> members() throws IOException {
            return named("members");
        }

        /** Whom it could let in. */
        Set<String> missing() throws IOException {
            return named("missing");
        }

        private Set<String> named(String field) throws IOException {
            Set<String> all = new TreeSet<>();
            state().getAsJsonArray(field).forEach(e -> all.add(e.getAsString()));
            return all;
        }

        /** Confirms everything it was given. */
        void confirm() throws IOException {
            ack(Js.num(read().get(entries.size() - 1), "n", 0));
        }
    }

    static com.google.gson.JsonArray ids(Device... devices) {
        return Js.array(Stream.of(devices).map(d -> d.id).toList(), Js::prim);
    }

    static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static String text(JsonObject entry) {
        return new String(E2ee.b64(Js.str(entry, "data", "")), StandardCharsets.UTF_8);
    }

    private static List<String> kinds(List<JsonObject> entries) {
        return entries.stream().map(e -> Js.str(e, "kind", "")).toList();
    }

    private static List<Long> numbers(List<JsonObject> entries) {
        return entries.stream().map(e -> Js.num(e, "n", 0)).toList();
    }

    private ChatService chat() {
        return ((SocialAdmin) api).hub.chat;
    }

    // Max plays and has the launcher open, Toby plays
    final byte[] group = E2ee.random(32);
    TestPc maxPc;
    TestPc tobyPc;
    Device game;
    Device launcher;
    Device toby;

    void players() throws Exception {
        start();
        friends(MAX, TOBY);
        maxPc = computer(MAX, "A");
        tobyPc = computer(TOBY, "B");
        game = new Device(MAX, TOBY, maxPc, E2ee.GAME);
        launcher = new Device(MAX, TOBY, maxPc, E2ee.LAUNCHER);
        toby = new Device(TOBY, MAX, tobyPc, E2ee.GAME);
    }

    /** All three in one group and connected. */
    void talking() throws Exception {
        players();
        for (Device d : List.of(game, launcher, toby)) {
            d.synced();
        }
        assertEquals("ok", game.create(group, null, game, launcher, toby));
    }

    @AfterEach
    void standardChat() {
        ChatService.keepMs = KEEP;
        ChatService.waitingMax = WAITING;
    }

    // ------------------------------------------------------------------ one order for everybody

    @Test
    void everybodyGetsTheSameInTheSameOrder() throws Exception {
        talking();
        JsonObject sent = TestPc.ok(game.on, game.message(group, 1, "m1"));
        // it knows its own entry before the answer
        JsonObject own = game.on.all("mls.entry").get(1);
        assertEquals(Js.num(sent, "n", -1), Js.num(own, "n", -2));
        assertFalse(own.has("data"), own.toString());
        assertEquals("ok", toby.send(group, 1, "t1"));
        assertEquals("ok", launcher.send(group, 1, "m2"));
        assertEquals("ok", toby.send(group, 1, "t2"));
        assertEquals(List.of("own", "t1", "m2", "t2"), game.texts());
        assertEquals(List.of("m1", "t1", "own", "t2"), launcher.texts());
        assertEquals(List.of("m1", "own", "m2", "own"), toby.texts());
        assertEquals(numbers(game.entries), numbers(toby.entries));
        assertEquals(numbers(game.entries), numbers(launcher.entries));
        assertEquals(numbers(game.entries).stream().sorted().distinct().toList(), numbers(game.entries));
        assertEquals("welcome", Js.str(toby.entries.get(0), "kind", ""));
        assertEquals("welcome", text(toby.entries.get(0)));

        JsonObject e = toby.entries.get(1);
        assertEquals(MAX.uuid, Js.str(e, "uuid", ""));
        assertEquals(TOBY.uuid, Js.str(game.entries.get(1), "uuid", ""));
        assertEquals(E2ee.b64(group), Js.str(e, "group", ""));
        assertEquals(1, Js.num(e, "epoch", 0));
        assertTrue(Math.abs(Js.num(e, "at", 0) - System.currentTimeMillis()) < 200_000);
        assertEquals(16, E2ee.b64(Js.str(e, "id", "")).length);
        JsonObject state = toby.state();
        assertEquals(E2ee.b64(group), Js.str(state, "group", ""));
        assertEquals(new TreeSet<>(List.of(game.id, launcher.id, toby.id)), toby.members());
    }

    @Test
    void whatIsNotConfirmedComesAgain() throws Exception {
        players();
        game.synced();
        launcher.synced();
        assertEquals("ok", game.create(group, null, game, launcher, toby));
        for (int i = 0; i < 5; i++) {
            assertEquals("ok", game.send(group, 1, "m" + i));
        }
        crash(); // everything confirmed is stored
        List<Long> first = null;
        for (int i = 0; i < 2; i++) {
            toby.entries.clear();
            toby.connected();
            assertFalse(Js.bool(toby.page(), "more", true));
            assertEquals(List.of("m0", "m1", "m2", "m3", "m4"), toby.texts());
            assertTrue(first == null || first.equals(numbers(toby.entries)));
            first = numbers(toby.entries);
        }
        toby.ack(first.get(2)); // the welcome and two messages
        restart();
        toby.entries.clear();
        toby.connected();
        toby.page();
        assertEquals(List.of("m2", "m3", "m4"), toby.texts());
        // never more than it was given
        toby.ack(Long.MAX_VALUE);
        game.synced();
        assertEquals("ok", game.send(group, 1, "later"));
        restart();
        toby.entries.clear();
        toby.synced();
        assertEquals(List.of("later"), toby.texts());
        // the numbers go on
        assertTrue(Js.num(toby.entries.get(0), "n", 0) > first.get(5));
    }

    @Test
    void aLotComesInPages() throws Exception {
        talking();
        toby.on.close();
        Device third = new Device(TOBY, MAX, tobyPc, E2ee.LAUNCHER).synced();
        assertEquals("ok", game.commit(group, 1, List.of(third), List.of()));
        int each = 70;
        for (int i = 0; i < each; i++) {
            for (Device d : List.of(game, launcher, third)) {
                assertEquals("ok", d.send(group, 2, "x" + i));
            }
        }
        toby.connected();
        JsonObject page = toby.page();
        assertEquals(200, page.getAsJsonArray("entries").size());
        assertTrue(Js.bool(page, "more", false));
        // as long as there is more, what is new comes with the pages and not in between
        assertEquals("ok", game.send(group, 2, "last"));
        toby.on.wire.sync();
        assertEquals(List.of(), toby.on.all("mls.entry"));
        toby.ack(Js.num(toby.entries.get(199), "n", 0));
        assertEquals(1, toby.sync());
        assertEquals(3 * each + 1, toby.texts().size());
        assertEquals("last", text(toby.entries.get(toby.entries.size() - 1)));
        assertEquals("ok", game.send(group, 2, "now"));
        toby.read();
        assertEquals("now", text(toby.entries.get(toby.entries.size() - 1)));
        assertEquals(toby.entries.size(), numbers(toby.entries).stream().distinct().count());
    }

    @Test
    void aPageIsNeverTooLarge() throws Exception {
        talking();
        toby.on.close();
        byte[] large = E2ee.random(ChatService.HANDSHAKE_MAX);
        for (int i = 1; i <= 9; i++) {
            assertEquals("ok", game.commit(group, i, large, List.of(), List.of()));
        }
        toby.entries.clear();
        toby.connected();
        assertTrue(toby.page().toString().length() < 400_000);
        toby.ack(Js.num(toby.entries.get(toby.entries.size() - 1), "n", 0));
        toby.sync();
        assertEquals(9, kinds(toby.entries).stream().filter("commit"::equals).count());
        assertTrue(Arrays.equals(large, E2ee.b64(Js.str(toby.entries.get(toby.entries.size() - 1), "data", ""))));
    }

    /** Two connections of one device: only the one that asked last gets and sends something. */
    @Test
    void onlyOneConnectionOfADeviceCounts() throws Exception {
        talking();
        TestPlayer old = game.on;
        game.connected();
        assertEquals("chat.sync_first", game.send(group, 1, "too early"));
        assertEquals("ok", TestPc.code(old, game.message(group, 1, "still")));
        game.sync();
        int before = old.all("mls.entry").size();
        assertEquals("chat.sync_first", TestPc.code(old, game.message(group, 1, "over")));
        assertEquals("ok", game.send(group, 1, "new"));
        old.wire.sync();
        assertEquals(before, old.all("mls.entry").size());
        assertEquals(List.of("still", "new"), toby.texts());

        TestPlayer without = connect(MAX);
        for (String op : List.of("mls.sync", "mls.state", "mls.send", "mls.create", "mls.commit", "mls.lost")) {
            assertEquals("device.not_signed_in", without.code("{'op':'" + op + "','uuid':'" + TOBY.uuid + "'}"), op);
        }
    }

    // ------------------------------------------------------------------ who changes the group

    @Test
    void onlyOneChangeForEachEpoch() throws Exception {
        talking();
        assertEquals("ok", game.commit(group, 1, List.of(), List.of()));
        int known = toby.on.all("mls.entry").size();
        assertEquals("chat.stale_epoch", toby.send(group, 1, "old"));
        // by then it knows why
        assertEquals("commit", Js.str(toby.read().get(toby.entries.size() - 1), "kind", ""), "had " + known);
        assertEquals("chat.stale_epoch", toby.commit(group, 1, List.of(), List.of()));
        assertEquals("chat.stale_epoch", toby.commit(group, 3, List.of(), List.of()));
        assertEquals("chat.stale_epoch", toby.commit(E2ee.random(32), 2, List.of(), List.of()));
        assertEquals("ok", toby.commit(group, 2, List.of(), List.of()));
        assertEquals("ok", game.send(group, 3, "new"));

        // the same for whole groups
        byte[] next = E2ee.random(32);
        assertEquals("chat.stale_epoch", toby.create(next, null, game, toby));
        assertEquals("chat.stale_epoch", toby.create(next, E2ee.random(32), game, toby));
        assertEquals("ok", toby.create(next, group, game, toby));
        assertEquals("chat.stale_epoch", game.create(E2ee.random(32), group, game, toby));
        assertEquals("chat.stale_epoch", game.send(group, 3, "old"));
        assertEquals("ok", game.send(next, 1, "in the new one"));
        assertEquals("chat.not_member", launcher.send(next, 1, "x"));
        assertEquals(1, launcher.texts().size(), "not in the new one: " + launcher.entries);
        crash();
        toby.synced();
        assertEquals(E2ee.b64(next), Js.str(toby.state(), "group", ""));
        assertEquals(1, Js.num(toby.state(), "epoch", 0));
        assertEquals(new TreeSet<>(List.of(game.id, toby.id)), toby.members());
    }

    @Test
    void devicesComeAndGo() throws Exception {
        talking();
        TestPc second = computer(MAX, "C", maxPc);
        Device added = new Device(MAX, TOBY, second, E2ee.GAME).synced();
        assertEquals(Set.of(), toby.missing(), "no packages, nobody can let it in");
        second.packages(added.on, E2ee.GAME, 2, true);
        assertEquals(Set.of(added.id), toby.missing());
        assertEquals("ok", game.send(group, 1, "before"));
        assertEquals("ok", toby.commit(group, 1, List.of(added), List.of()));
        assertEquals("ok", game.send(group, 2, "after"));
        assertEquals(List.of("welcome", "message"), kinds(added.read()));
        assertEquals(2, Js.num(added.entries.get(0), "epoch", 0));
        assertEquals(List.of("welcome", "message", "commit", "message"), kinds(launcher.read()));
        assertEquals(List.of("welcome", "message", "commit", "message"), kinds(toby.read()), "the welcome is for the new one only");
        assertEquals(Set.of(), toby.missing());

        assertEquals("ok", toby.commit(group, 2, List.of(), List.of(launcher)));
        assertEquals("ok", game.send(group, 3, "without it"));
        assertEquals(4, launcher.read().size(), "not even the commit");
        assertEquals("chat.not_member", launcher.send(group, 3, "x"));
        assertEquals(new TreeSet<>(List.of(game.id, added.id, toby.id)), toby.members());
        assertEquals("ok", game.commit(group, 3, List.of(launcher), List.of(added)), "both at once");
        assertEquals(new TreeSet<>(List.of(game.id, launcher.id, toby.id)), toby.members());
        assertEquals("welcome", Js.str(launcher.read().get(4), "kind", ""));

        assertEquals("chat.invalid", game.commit(group, 4, List.of(launcher), List.of()), "is in it");
        assertEquals("chat.invalid", game.commit(group, 4, List.of(), List.of(added)), "is not in it");
        assertEquals("chat.invalid", game.commit(group, 4, List.of(), List.of(game)), "itself");
    }

    /** What the group would read next must not reach a computer that was blocked. */
    @Test
    void aBlockedComputerGetsNothingMore() throws Exception {
        talking();
        TestPc second = computer(MAX, "C", maxPc);
        Device stolen = new Device(MAX, TOBY, second, E2ee.GAME);
        assertEquals("ok", game.commit(group, 1, List.of(stolen), List.of()));
        assertEquals("ok", game.send(group, 2, "for all"));
        launcher.on.ok("{'op':'device.revoke','pc':'" + second.id + "'}");
        game.on.await("mls.changed", o -> TOBY.uuid.equals(Js.str(o, "uuid", "")));
        toby.on.await("mls.changed", o -> MAX.uuid.equals(Js.str(o, "uuid", "")));
        ((SocialAdmin) api).hub.flush(); // it is out at once, what waited for it is deleted with the next write
        assertEquals(List.of(), store.entries(stolen.id, 0, 100, 1 << 20).entries());
        assertEquals("chat.rekey", toby.send(group, 2, "secret"));
        assertEquals("chat.rekey", game.send(group, 2, "secret"));
        assertFalse(toby.members().contains(stolen.id));
        assertFalse(toby.missing().contains(stolen.id));
        crash();
        for (Device d : List.of(game, launcher, toby)) {
            d.synced();
        }
        assertEquals("chat.rekey", toby.send(group, 2, "secret"));
        assertEquals("ok", toby.commit(group, 2, List.of(), List.of(stolen)));
        assertEquals("ok", toby.send(group, 3, "secret"));
        assertEquals("chat.rekey", toby.commit(group, 3, List.of(stolen), List.of()));
        assertEquals("chat.rekey", toby.create(E2ee.random(32), group, toby, game, stolen));
        assertEquals("secret", text(game.read().get(game.entries.size() - 1)));
    }

    @Test
    void whoCannotReadTheGroupIsLetInAgain() throws Exception {
        talking();
        toby.on.ok(lost(E2ee.random(32)));
        assertEquals("ok", game.send(group, 1, "not this group"));
        toby.on.ok(lost(group));
        game.on.await("mls.changed", o -> TOBY.uuid.equals(Js.str(o, "uuid", "")));
        assertEquals(Set.of(game.id, launcher.id), game.members());
        assertEquals("chat.rekey", game.send(group, 1, "x"));
        assertEquals("chat.not_member", toby.send(group, 1, "x"));
        byte[] next = E2ee.random(32);
        assertEquals("ok", toby.create(next, group, toby, game, launcher));
        assertEquals("ok", game.send(next, 1, "again"));
        assertEquals("again", text(toby.read().get(toby.entries.size() - 1)));

        // that somebody is there while invisible is not told
        toby.on.ok("{'op':'settings.set','presenceMode':'invisible'}");
        toby.on.ok(lost(next));
        assertEquals(new TreeSet<>(List.of(game.id, launcher.id, toby.id)), game.members());
        assertEquals("ok", game.send(next, 1, "x"));
        toby.on.ok("{'op':'settings.set','presenceMode':'online'}");
        toby.on.ok(lost(next));
        assertEquals("chat.rekey", game.send(next, 1, "x"));
    }

    private String lost(byte[] group) {
        return "{'op':'mls.lost','uuid':'" + MAX.uuid + "','group':'" + E2ee.b64(group) + "'}";
    }

    @Test
    void whatWaitsTooLongIsGivenUp() throws Exception {
        talking();
        toby.on.close();
        for (int i = 0; i < 4; i++) {
            assertEquals("ok", game.send(group, 1, "m" + i));
        }
        confirmed();
        ChatService.waitingMax = 5; // with the welcome, which it did not confirm
        chat().forgetLate();
        assertEquals("ok", game.send(group, 1, "m4"));
        confirmed();
        ChatService.waitingMax = 3;
        chat().forgetLate();
        assertEquals("chat.rekey", game.send(group, 1, "m5"));
        assertEquals(Set.of(game.id, launcher.id), game.members());
        assertEquals(List.of(), store.entries(toby.id, 0, 100, 1 << 20).entries());
        ChatService.waitingMax = WAITING;

        byte[] next = E2ee.random(32);
        assertEquals("ok", game.create(next, group, game, launcher, toby));
        chat().forgetLate();
        assertEquals("ok", game.send(next, 1, "x"));
        confirmed();
        ChatService.keepMs = -60_000;
        chat().forgetLate();
        ChatService.keepMs = KEEP;
        assertEquals("chat.rekey", game.send(next, 1, "x"));
        crash();
        toby.entries.clear();
        toby.synced();
        assertEquals("chat.not_member", toby.send(next, 1, "x"));
        assertEquals(List.of(), toby.texts());
    }

    private void confirmed() throws IOException {
        game.confirm();
        launcher.confirm();
        ((SocialAdmin) api).hub.flush();
    }

    // ------------------------------------------------------------------ who may do it

    @Test
    void nonsenseIsRefused() throws Exception {
        talking();
        byte[] next = E2ee.random(32);
        assertEquals("chat.invalid", game.create(E2ee.random(31), group, game, toby));
        assertEquals("chat.invalid", game.create(group, group, game, toby));
        assertEquals("chat.invalid", game.create(next, group, launcher, toby), "without itself");
        assertEquals("chat.invalid", game.create(next, group, game));
        assertEquals("chat.invalid", game.create(next, group, game, toby, toby));
        assertEquals("chat.rekey", game.create(next, group, game, launcher), "nobody to talk to");
        TestPc strange = computer(SARAH, "S");
        Device sarah = new Device(SARAH, MAX, strange, E2ee.GAME).synced();
        assertEquals("chat.rekey", game.create(next, group, game, toby, sarah), "somebody else");
        assertEquals("chat.rekey", game.commit(group, 1, List.of(sarah), List.of()));
        assertEquals("ok", game.send(group, 1, "x".repeat(ChatService.MESSAGE_MAX)));
        assertEquals("chat.invalid", game.send(group, 1, "x".repeat(ChatService.MESSAGE_MAX + 1)));
        assertEquals("chat.invalid", game.send(group, 1, ""));
        for (String id : List.of("", "AAAA", "?")) {
            JsonObject o = game.message(group, 1, "x");
            o.addProperty("id", id);
            assertEquals("chat.invalid", TestPc.code(game.on, o), id);
        }
        // the group of somebody else is out of reach
        assertNotEquals("ok", sarah.send(group, 1, "x"));
        assertNotEquals("ok", sarah.commit(group, 1, List.of(sarah), List.of()));
        assertNotEquals("ok", TestPc.code(sarah.on, Js.op("mls.state").put("uuid", MAX.uuid).json()));
        TestPlayer.befriend(sarah.on, game.on);
        assertEquals("chat.stale_epoch", sarah.send(group, 1, "x"));
        assertTrue(sarah.state().get("group").isJsonNull());
        assertEquals(1 + 1, toby.read().size());
    }

    @Test
    void theRulesOfMessagesCount() throws Exception {
        talking();
        connect(MOD);
        restart();
        rank(MOD, "founder");
        restart();
        for (Device d : List.of(game, launcher, toby)) {
            d.synced();
        }
        api.sanction(MOD.uuid, MAX.uuid, "mute", "x", System.currentTimeMillis() + 3_600_000);
        String muted = game.send(group, 1, "x");
        assertTrue(muted.startsWith("account."), muted);
        assertEquals(muted, game.create(E2ee.random(32), group, game, toby));
        assertEquals(muted, game.commit(group, 1, List.of(), List.of()));
        assertEquals("ok", toby.send(group, 1, "can you read this?"));
        assertEquals("can you read this?", text(game.read().get(game.entries.size() - 1)));

        toby.on.ok("{'op':'privacy.set','key':'messages','level':'nobody'}");
        String no = launcher.on.code("{'op':'msg.send','conv':'" + Conv.dm(MAX.uuid, TOBY.uuid) + "','text':'x','nonce':'n'}");
        assertNotEquals("ok", no);
        toby.on.ok("{'op':'privacy.set','key':'messages','level':'friends'}");
        assertEquals("ok", toby.send(group, 1, "x"));
        toby.on.ok("{'op':'block','uuid':'" + MAX.uuid + "'}");
        String blocked = toby.send(group, 1, "x");
        assertNotEquals("ok", blocked);
        assertEquals(toby.on.code("{'op':'msg.send','conv':'" + Conv.dm(MAX.uuid, TOBY.uuid) + "','text':'x','nonce':'n'}"), blocked);
        toby.on.ok("{'op':'unblock','uuid':'" + MAX.uuid + "'}");
        assertEquals("msg.friends_only", toby.send(group, 1, "x"));
        assertEquals("msg.friends_only", toby.create(E2ee.random(32), group, toby, game));
    }

    @Test
    void typingReachesOnlyWhoMaySeeThePlayer() throws Exception {
        talking();
        String typing = "{'op':'typing','uuid':'" + TOBY.uuid + "'}";
        TestPlayer old = connect(TOBY, List.of("e2ee.keys"));
        game.on.ok(typing);
        toby.on.await("typing", o -> MAX.uuid.equals(Js.str(o, "uuid", "")));
        TestLimits.set(api, "rate.chat.typing", 1);
        for (int i = 0; i < 5; i++) {
            game.on.ok(typing);
        }
        toby.on.wire.sync();
        assertEquals(1, toby.on.all("typing").size(), "not more often than needed");
        TestLimits.raise(api);
        for (String hidden : List.of("{'op':'settings.set','presenceMode':'invisible'}", "{'op':'privacy.set','key':'online','level':'nobody'}")) {
            game.on.ok(hidden);
            game.on.ok(typing);
            assertEquals("ok", game.commit(group, Js.num(game.state(), "epoch", 0), List.of(), List.of()), "sending is always possible");
            game.on.ok("{'op':'settings.set','presenceMode':'online'}");
        }
        toby.on.wire.sync();
        assertEquals(1, toby.on.all("typing").size());
        old.wire.sync();
        for (String op : List.of("typing", "mls.entry", "mls.changed", "conv.archived")) {
            assertEquals(List.of(), old.all(op), "a client that does not know it");
        }
        assertFalse(old.welcome.has("archived"));
    }

    /** That a computer came or went tells that somebody is there. */
    @Test
    void changesOfAnInvisiblePlayerAreNotTold() throws Exception {
        talking();
        game.on.ok("{'op':'settings.set','presenceMode':'invisible'}");
        toby.on.wire.sync();
        int before = toby.on.all("mls.changed").size();
        TestPc second = computer(MAX, "C", maxPc);
        launcher.on.ok("{'op':'device.revoke','pc':'" + second.id + "'}");
        game.on.await("mls.changed", o -> true);
        toby.on.wire.sync();
        assertEquals(before, toby.on.all("mls.changed").size());
    }

    // ------------------------------------------------------------------ the old chat, archive, reports

    @Test
    void theOldChatCanBeSwitchedOff() throws Exception {
        talking();
        String dm = Conv.dm(MAX.uuid, TOBY.uuid);
        TestPlayer old = connect(MAX, List.of());
        old.ok("{'op':'msg.send','conv':'" + dm + "','text':'plain','nonce':'n1'}");
        JsonObject sent = Js.obj(old.await("msg", o -> true), "message");
        String g = Js.str(old.ok("{'op':'group.create','name':'Gruppe'}"), "id", "");
        TestLimits.set(api, "chat.plain.dm", 0);
        assertEquals("chat.plain_off", old.code("{'op':'msg.send','conv':'" + dm + "','text':'plain','nonce':'n2'}"));
        assertEquals("chat.plain_off", old.code("{'op':'msg.edit','conv':'" + dm + "','id':" + Js.num(sent, "id", 0) + ",'text':'x'}"));
        old.ok("{'op':'msg.send','conv':'g:" + g + "','text':'groups have a switch of their own','nonce':'n3'}");
        TestLimits.set(api, "chat.plain.group", 0);
        assertEquals("chat.plain_group_off", old.code("{'op':'msg.send','conv':'g:" + g + "','text':'plain','nonce':'n4'}"));
        assertEquals("chat.plain_group_off", old.code("{'op':'group.create','name':'Noch eine'}"));
        old.ok("{'op':'msg.history','conv':'" + dm + "','before':0,'limit':50}");
        old.ok("{'op':'msg.delete','conv':'" + dm + "','id':" + Js.num(sent, "id", 0) + "}");
        assertEquals("ok", game.send(group, 1, "encrypted"));
    }

    @Test
    void archivedChatsAreTheSameOnAllDevices() throws Exception {
        talking();
        String dm = Conv.dm(MAX.uuid, TOBY.uuid);
        assertEquals("[]", game.on.welcome.get("archived").toString());
        game.on.ok("{'op':'conv.archive','conv':'" + dm + "','on':true}");
        JsonObject told = launcher.on.await("conv.archived", o -> true);
        assertEquals(dm, Js.str(told, "conv", ""));
        assertTrue(Js.bool(told, "on", false));
        toby.on.wire.sync();
        assertEquals(List.of(), toby.on.all("conv.archived"));
        crash();
        assertEquals("[\"" + dm + "\"]", connect(MAX).welcome.get("archived").toString());
        assertEquals("[]", connect(TOBY).welcome.get("archived").toString());
        TestPlayer max = connect(MAX);
        max.ok("{'op':'conv.archive','conv':'" + dm + "','on':false}");
        assertNotEquals("ok", max.code("{'op':'conv.archive','conv':'" + Conv.dm(TOBY.uuid, SARAH.uuid) + "','on':true}"));
        assertNotEquals("ok", max.code("{'op':'conv.archive','conv':'g:abc','on':true}"));
        restart();
        assertEquals("[]", connect(MAX).welcome.get("archived").toString());
    }

    @Test
    void aReportHoldsTheMessagesThatWereChosen() throws Exception {
        talking();
        String report = "{'op':'report','uuid':'" + MAX.uuid + "','reason':'insult','text':'','messages':[%s]}";
        JsonObject bad = game.say(group, 1, content("Boeser Text"), toby);
        JsonObject own = toby.say(group, 1, content("Lass das"), game);
        JsonObject edit = game.say(group, 1, changed("Noch schlimmer"), toby);
        assertEquals("report.invalid", toby.on.code(report.formatted("'x'")));
        assertEquals("report.invalid", toby.on.code(report.formatted(String.join(",", Collections.nCopies(21, bad.toString())))));
        for (Consumer<JsonObject> forge : FORGERIES) {
            JsonObject forged = bad.deepCopy();
            forge.accept(forged);
            assertEquals("report.not_proven", toby.on.code(report.formatted(own + "," + forged)), forged::toString);
        }
        // a real one, but from another chat: nobody can use it against somebody else
        connect(SARAH).close();
        assertEquals("report.not_proven", toby.on.code(report.formatted(bad).replace(MAX.uuid, SARAH.uuid)));
        assertEquals("report.not_proven", toby.on.code(report.formatted(bad).replace("'messages'", "'chat':'" + "a".repeat(32) + "','messages'")));
        // proven, but no client shows it: then it says nothing about anybody
        byte[] odd = content("x");
        odd[1] = 77;
        assertEquals("report.not_proven", toby.on.code(report.formatted(game.say(group, 1, odd, toby))));

        restart(); // the key of the server is still the same
        toby.synced();
        toby.on.ok(report.formatted(bad + "," + own + "," + edit));
        restart();
        List<Persistence.Report> all = store.reports(true, Long.MAX_VALUE, 10);
        assertEquals(1, all.size());
        assertEquals(List.of("false Boeser Text false", "true Lass das false", "false Noch schlimmer true"),
                all.get(0).messages().stream().map(s -> s.mine() + " " + s.text() + " " + s.edited()).toList());
        assertEquals(Js.num(bad, "at", 0), all.get(0).messages().get(0).at());
    }

    /** What somebody could try with a message that is proven. */
    private static final List<Consumer<JsonObject>> FORGERIES = List.of(
            m -> m.addProperty("content", E2ee.b64(content("Etwas ganz anderes"))),
            m -> {
                byte[] c = E2ee.b64(Js.str(m, "content", ""));
                c[c.length - 1] ^= 1; // one letter
                m.addProperty("content", E2ee.b64(c));
            },
            m -> {
                byte[] c = E2ee.b64(Js.str(m, "content", ""));
                c[20] ^= 1; // its key
                m.addProperty("content", E2ee.b64(c));
            },
            m -> m.addProperty("at", Js.num(m, "at", 0) + 1),
            m -> m.addProperty("stamp", E2ee.b64(E2ee.random(32))),
            m -> m.addProperty("stamp", ""),
            m -> m.remove("stamp"),
            m -> m.addProperty("content", E2ee.b64(new byte[10])));

    /** A text as the clients write it, see content.rs. */
    static byte[] content(String text) {
        return new KeyFormat.Bytes().u8(1).u8(1).add(E2ee.random(16 + 32)).u8(0).add(new byte[16]).u8(0).u8(0).u8(0)
                .u8(text.length() >> 8).u8(text.length()).add(bytes(text)).get();
    }

    private static byte[] changed(String text) {
        return new KeyFormat.Bytes().u8(1).u8(2).add(E2ee.random(16 + 32)).add(new byte[16]).u8(text.length() >> 8).u8(text.length())
                .add(bytes(text)).get();
    }

    @Test
    void aMessageHasToBeFixed() throws Exception {
        talking();
        JsonObject m = game.message(group, 1, "x");
        m.remove("proof");
        assertEquals("chat.invalid", TestPc.code(game.on, m));
        m.addProperty("proof", E2ee.b64(E2ee.random(31)));
        assertEquals("chat.invalid", TestPc.code(game.on, m));
    }

    // ------------------------------------------------------------------ nothing stays

    @Test
    void theExportNamesTheChatsAndADeletionTakesThem() throws Exception {
        talking();
        assertEquals("ok", game.send(group, 1, "Geheimes"));
        toby.on.close(); // did not confirm it
        String export = api.export(MAX.uuid).toString();
        assertTrue(export.contains("encryptedChats") && export.contains(game.id) && export.contains(launcher.id), export);
        assertFalse(export.contains(toby.id), "the other player's devices are theirs: " + export);
        assertFalse(export.contains(E2ee.b64(bytes("Geheimes"))), export);
        long grace = DeletionService.graceMs;
        DeletionService.graceMs = 100;
        try {
            api.requestDeletion(MAX.uuid);
            SocialServerTest.await(() -> api.me(MAX.uuid) == null, "the deletion");
        } finally {
            DeletionService.graceMs = grace;
        }
        SocialServerTest.await(() -> {
            try {
                return store.entries(toby.id, 0, 100, 1 << 20).entries().isEmpty();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }, "the end of the entries");
        restart();
        assertEquals("{}", store.chats().groups().toString());
        toby.entries.clear();
        toby.synced();
        assertEquals(List.of(), toby.entries);
    }

    /**
     * The server is given a text three times: where it belongs, next to it by a client that makes a mistake, and in what is
     * refused. Only the first one is stored, only until everybody has it, and nothing is ever in the log.
     */
    @Test
    void nothingIsKeptOrLogged() throws Exception {
        String secret = "Klartext" + Long.toHexString(System.nanoTime());
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        PrintStream out = System.out;
        PrintStream err = System.err;
        System.setOut(new PrintStream(log, true, StandardCharsets.UTF_8));
        System.setErr(System.out);
        Log.quiet = false;
        try {
            Log.info("is on");
            talking();
            JsonObject o = game.message(group, 1, secret);
            for (String field : List.of("text", "plain", "nonce", "conv", "preview")) {
                o.addProperty(field, secret);
            }
            assertEquals("ok", TestPc.code(game.on, o));
            o = game.message(group, 7, secret);
            o.addProperty("text", secret);
            assertEquals("chat.stale_epoch", TestPc.code(game.on, o));
            o.addProperty("group", secret);
            assertEquals("chat.invalid", TestPc.code(game.on, o));
            assertEquals("ok", game.send(group, 1, secret));
            launcher.on.wire.sync();
            restart();
            assertEquals(Set.of(ENTRIES), where(secret), "as the bytes that were sent, for who does not have it yet");
            for (Device d : List.of(game, launcher, toby)) {
                d.synced();
            }
            assertEquals(List.of(secret, secret), toby.texts());
            restart();
            assertEquals(Set.of(), where(secret), "everybody has it");
        } finally {
            Log.quiet = true;
            System.setOut(out);
            System.setErr(err);
        }
        String said = log.toString(StandardCharsets.UTF_8);
        assertTrue(said.contains("is on"), "the log was not on");
        assertFalse(said.contains(secret) || said.contains(E2ee.b64(bytes(secret)).substring(0, 16)), said);
    }

    static final String ENTRIES = "entries";

    /** Where the store has these bytes, in whatever form; {@link #ENTRIES} is where they may be. */
    Set<String> where(String text) throws Exception {
        String base64 = E2ee.b64(bytes(text)).replace("=", "");
        base64 = base64.substring(0, base64.length() - 1); // the last one depends on what follows
        Set<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.walk(data)) {
            for (Path f : files.filter(Files::isRegularFile).toList()) {
                String s = Files.readString(f, StandardCharsets.ISO_8859_1);
                if (s.contains(text)) {
                    found.add(f.getFileName() + " as text");
                }
                if (s.contains(base64)) {
                    found.add(f.getFileName().toString().equals("chats.json") ? ENTRIES : f.getFileName().toString());
                }
            }
        }
        return found;
    }
}
