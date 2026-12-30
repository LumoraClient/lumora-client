package dev.lumora.social.e2ee;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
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

/** Signing in with a device, filling up packages and watching friends; without the native library. */
class DeviceKeysTest {
    private static final String ME = "9".repeat(32);
    private static final String ALEX = "1".repeat(32);
    private static final String DEVICE = "d".repeat(32);
    private static final String TOBY = "2".repeat(32);

    private record Call(JsonObject body, CompletableFuture<JsonObject> answer) {
        String op() {
            return Js.str(body, "op", "");
        }
    }

    private static final class FakeLink implements DeviceKeys.Link {
        final List<Call> calls = new CopyOnWriteArrayList<>();
        final List<String> warnings = new CopyOnWriteArrayList<>();
        final List<Long> resets = new CopyOnWriteArrayList<>();

        @Override
        public CompletableFuture<JsonObject> call(Js.Obj body) {
            Call c = new Call(body.json(), new CompletableFuture<>());
            calls.add(c);
            return c.answer;
        }

        @Override
        public void changed() {
        }

        @Override
        public void warn(String uuid, DeviceKeys.Trust what) {
            warnings.add(uuid.charAt(0) + " " + what.name().toLowerCase(java.util.Locale.ROOT));
        }

        @Override
        public void resetRequested(long due) {
            resets.add(due);
        }
    }

    private final FakeStore store = new FakeStore(ME);
    private final FakeLink link = new FakeLink();
    private final DeviceKeys keys = new DeviceKeys(() -> store);

    @AfterEach
    void close() throws Exception {
        assertEquals(List.of(), store.strangers, "the library is called on its own thread only");
        keys.close();
        until(() -> store.closed || keys.status().state() == DeviceKeys.State.OFF);
    }

    private static void until(BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "nothing happened");
            Thread.sleep(5);
        }
    }

    private void state(DeviceKeys.State s) throws InterruptedException {
        until(() -> keys.status().state() == s);
    }

    /** The {@code n}th call with this op, waits for it. */
    private Call call(String op, int n) throws InterruptedException {
        until(() -> link.calls.stream().filter(c -> c.op().equals(op)).count() > n);
        return link.calls.stream().filter(c -> c.op().equals(op)).toList().get(n);
    }

    private static JsonObject identity(String list, int signed) {
        return identity(FakeStore.list(list, "a".repeat(32), DEVICE), signed);
    }

    private static JsonObject identity(byte[] list, int signed, String... blocked) {
        byte[] sig = new byte[64];
        Arrays.fill(sig, (byte) signed);
        return Js.obj().put("list", Base64.getEncoder().encodeToString(list)).put("sig", Base64.getEncoder().encodeToString(sig))
                .put("blocked", Js.array(List.of(blocked), Js::prim)).json();
    }

    private static JsonObject welcome(JsonObject identity) {
        return Js.obj().put("challenge", Base64.getEncoder().encodeToString(new byte[32]))
                .put("identity", identity == null ? JsonNull.INSTANCE : identity).json();
    }

    private static SocialClient.SocialException error(String code) {
        return new SocialClient.SocialException(new SocialText(code, List.of(), code));
    }

    private void load() throws InterruptedException {
        keys.attach(link);
        keys.start();
        assertTrue(keys.ready(ME, 10_000));
    }

    private void signIn() throws InterruptedException {
        load();
        keys.connected(welcome(identity("me 1", 1)), ME, List.of(), false);
        call("device.hello", 0).answer.complete(new JsonObject());
        state(DeviceKeys.State.READY);
    }

    @Test
    void theDeviceSignsInAndPublishesThePackageForEmergencies() throws Exception {
        load();
        assertEquals(DeviceKeys.State.OFFLINE, keys.status().state());
        keys.connected(welcome(identity("me 1", 1)), ME, List.of(), false);
        Call hello = call("device.hello", 0);
        assertEquals("d".repeat(32), Js.str(hello.body, "device", ""));
        assertEquals(64, Base64.getDecoder().decode(Js.str(hello.body, "sig", "")).length);
        assertEquals(DeviceKeys.State.SIGNING_IN, keys.status().state());
        keys.low(48); // the server is quicker than the answer
        hello.answer.complete(new JsonObject());
        assertEquals("Bw==", Js.str(call("keys.publish", 0).body, "lastResort", ""));
        assertEquals(2, call("keys.publish", 1).body.get("packages").getAsJsonArray().size());
        assertFalse(call("keys.publish", 1).body.has("lastResort"));
    }

    @Test
    void packagesGoInSmallMessagesAndNotWithoutEnd() throws Exception {
        signIn();
        keys.low(-5);
        int sent = 0;
        for (int i = 1; sent < DeviceKeys.PACKAGES; i++) {
            Call c = call("keys.publish", i);
            assertTrue(c.body.toString().length() < 60_000);
            sent += c.body.get("packages").getAsJsonArray().size();
            keys.low(0); // as long as they are on their way nothing more is made
            c.answer.complete(new JsonObject());
        }
        assertEquals(DeviceKeys.PACKAGES, sent);
        int calls = link.calls.size();
        for (int i = 0; i < 100; i++) {
            keys.low(0);
        }
        Thread.sleep(100);
        assertEquals(calls, link.calls.size(), "once a minute");
        assertEquals(DeviceKeys.PACKAGES, store.made);
    }

    @Test
    void aFullStoreMakesNoMorePackages() throws Exception {
        store.made = DeviceKeys.PACKAGES_KEPT;
        signIn();
        keys.low(0);
        Thread.sleep(50);
        assertEquals(DeviceKeys.PACKAGES_KEPT, store.made);
    }

    @Test
    void aRemovedDeviceStaysOutUntilItIsApproved() throws Exception {
        load();
        keys.connected(welcome(identity("me 1", 1)), ME, List.of(), false);
        call("device.hello", 0).answer.completeExceptionally(error("device.unknown"));
        state(DeviceKeys.State.NOT_APPROVED);
        keys.low(0);
        keys.ownChanged(identity("me 2", 1));
        call("device.hello", 1).answer.complete(new JsonObject());
        state(DeviceKeys.State.READY);

        // the server ends the connection of a removed device; it comes back as none
        for (JsonObject without : List.of(identity(FakeStore.list("me 2", "a".repeat(32), DEVICE), 1, DEVICE),
                identity(FakeStore.list("me 3", "a".repeat(32)), 1))) {
            keys.disconnected();
            state(DeviceKeys.State.OFFLINE);
            keys.connected(welcome(without), ME, List.of(), false);
            state(DeviceKeys.State.NOT_APPROVED);
        }
        assertEquals(2, link.calls.stream().filter(c -> c.op().equals("device.hello")).count());
    }

    @Test
    void anAnswerOfAnOlderConnectionCountsForNothing() throws Exception {
        load();
        keys.connected(welcome(identity("me 1", 1)), ME, List.of(), false);
        Call old = call("device.hello", 0);
        keys.disconnected();
        keys.connected(welcome(null), ME, List.of(), false);
        old.answer.complete(new JsonObject());
        state(DeviceKeys.State.CHANGED);
        Thread.sleep(50);
        assertEquals(DeviceKeys.State.CHANGED, keys.status().state());
    }

    /** "Not set up yet" would make the player replace an identity the server only keeps quiet about. */
    @Test
    void aHiddenOwnIdentityIsNotAMissingOne() throws Exception {
        load();
        keys.connected(welcome(null), ME, List.of(), false);
        state(DeviceKeys.State.NO_IDENTITY);
        keys.ownChanged(identity("me 1", 1));
        call("device.hello", 0).answer.complete(new JsonObject());
        state(DeviceKeys.State.READY);
        keys.disconnected();
        keys.connected(welcome(null), ME, List.of(), false);
        state(DeviceKeys.State.CHANGED);
        assertEquals(1, link.calls.stream().filter(c -> c.op().equals("device.hello")).count());
        keys.ownChanged(identity("me 1", 1));
        call("device.hello", 1).answer.complete(new JsonObject());
        state(DeviceKeys.State.READY);
    }

    /** What was compared belongs to an identity the server does not show at the moment. */
    @Test
    void nothingIsComparedWithoutAnIdentityThatCounts() throws Exception {
        signIn();
        keys.changed(ALEX, identity("alex 2", 1));
        until(() -> keys.contact(ALEX) != null);
        keys.verify(ALEX, FakeStore.number("alex"), true).get(10, TimeUnit.SECONDS);
        var good = new DeviceKeys.Contact(DeviceKeys.Trust.KNOWN, true, false, FakeStore.number("alex"));
        assertEquals(good, keys.contact(ALEX));

        keys.changed(ALEX, JsonNull.INSTANCE);
        until(() -> keys.contact(ALEX).trust() == DeviceKeys.Trust.MISSING);
        assertEquals(new DeviceKeys.Contact(DeviceKeys.Trust.MISSING, false, false, ""), keys.contact(ALEX));
        assertThrows(CompletionException.class, () -> keys.verify(ALEX, FakeStore.number("alex"), true).join());
        keys.changed(ALEX, identity("alex 2", 1));
        until(() -> keys.contact(ALEX).equals(good));

        keys.changed(ALEX, identity("alex 2", 0));
        until(() -> keys.contact(ALEX).trust() == DeviceKeys.Trust.INVALID);
        assertEquals(new DeviceKeys.Contact(DeviceKeys.Trust.INVALID, false, false, ""), keys.contact(ALEX));
        keys.changed(ALEX, identity("alex 1", 1));
        call("identity.get", 0).answer.complete(Js.obj().put("identity", identity("alex 1", 1)).json());
        until(() -> keys.contact(ALEX).trust() == DeviceKeys.Trust.ROLLBACK);
        assertEquals(new DeviceKeys.Contact(DeviceKeys.Trust.ROLLBACK, false, false, ""), keys.contact(ALEX));
        keys.changed(ALEX, identity("alex 2", 1));
        until(() -> keys.contact(ALEX).equals(good));
    }

    /** Only the launcher may accept a new identity of the own account. */
    @Test
    void theOwnIdentityIsNeverAcceptedHere() throws Exception {
        signIn();
        keys.disconnected();
        for (JsonObject other : List.of(identity("somebody 1", 1), identity("me 2", 0), new JsonObject())) {
            keys.connected(welcome(other), ME, List.of(), false);
            state(DeviceKeys.State.CHANGED);
            keys.disconnected();
            state(DeviceKeys.State.OFFLINE);
        }
        assertEquals(1, link.calls.stream().filter(c -> c.op().equals("device.hello")).count());
        keys.connected(welcome(identity("somebody 1", 1)), ME, List.of(), false);
        state(DeviceKeys.State.CHANGED);
        var number = FakeStore.number("somebody");
        assertThrows(CompletionException.class, () -> keys.accept(ME, number).join());
        assertThrows(CompletionException.class, () -> keys.verify(ME, number, true).join());
        assertThrows(CompletionException.class, () -> keys.keep(ME, number).join());
        keys.ownChanged(identity("me 1", 1)); // also when the server shows the known one again
        Thread.sleep(50);
        assertEquals(1, link.calls.stream().filter(c -> c.op().equals("device.hello")).count());
        assertTrue(store.entries.containsKey(ME));
        state(DeviceKeys.State.CHANGED);
    }

    @Test
    void noKeysWithoutTheServerOrForAnotherAccount() throws Exception {
        load();
        keys.connected(null, ME, List.of(), false);
        state(DeviceKeys.State.OLD_SERVER);
        assertFalse(keys.ready(ALEX, 0));
        assertEquals(new DeviceKeys.Status(DeviceKeys.State.OFF, Library.Reason.ACCOUNT, 0), keys.status());
    }

    @Test
    void withoutTheLibraryThereIsAReason() throws Exception {
        try (DeviceKeys off = new DeviceKeys(() -> {
            throw new Library.Unavailable(Library.Reason.HASH);
        })) {
            assertFalse(off.ready(ME, 0), "not started");
            off.start();
            assertFalse(off.ready(ME, 10_000));
            assertEquals(new DeviceKeys.Status(DeviceKeys.State.OFF, Library.Reason.HASH, 0), off.status());
            off.look(ALEX);
            assertNull(off.contact(ALEX));
        }
        load();
    }

    @Test
    void aNewIdentityOfAFriendWarnsUntilItIsAccepted() throws Exception {
        signIn();
        keys.look(ALEX);
        call("identity.get", 0).answer.complete(Js.obj().put("identity", identity("alex 1", 1)).json());
        until(() -> keys.contact(ALEX) != null);
        assertEquals(new DeviceKeys.Contact(DeviceKeys.Trust.KNOWN, false, false, FakeStore.number("alex")), keys.contact(ALEX));
        keys.verify(ALEX, FakeStore.number("alex"), true).get(10, TimeUnit.SECONDS);
        assertTrue(keys.contact(ALEX).verified());

        keys.changed(ALEX, identity("alex 2", 1)); // another PC
        keys.changed(ALEX, identity("other 1", 1));
        until(() -> keys.contact(ALEX).trust() == DeviceKeys.Trust.CHANGED);
        assertEquals(new DeviceKeys.Contact(DeviceKeys.Trust.CHANGED, false, true, FakeStore.number("other")), keys.contact(ALEX));
        keys.changed(ALEX, identity("other 1", 1));
        // what was compared is the number from before
        var late = assertThrows(CompletionException.class, () -> keys.verify(ALEX, FakeStore.number("alex"), true).join());
        assertEquals("client.keys_changed", SocialClient.SocialException.textOf(late).code);
        assertFalse(keys.contact(ALEX).verified());
        assertEquals(List.of("1 changed"), link.warnings, "told once");
        keys.accept(ALEX, FakeStore.number("other")).get(10, TimeUnit.SECONDS);
        assertEquals(DeviceKeys.Trust.KNOWN, keys.contact(ALEX).trust());
        assertFalse(keys.contact(ALEX).verified());
    }

    /** A server that showed a false identity for a while must not have burned the real one. */
    @Test
    void theKnownIdentityCanStayAfterAFalseOne() throws Exception {
        signIn();
        keys.changed(ALEX, identity("alex 1", 1));
        until(() -> keys.contact(ALEX) != null);
        keys.verify(ALEX, FakeStore.number("alex"), true).get(10, TimeUnit.SECONDS);
        keys.changed(ALEX, identity("false 1", 1));
        until(() -> keys.contact(ALEX).trust() == DeviceKeys.Trust.CHANGED);
        keys.changed(ALEX, identity("alex 1", 1));
        call("identity.get", 0).answer.complete(Js.obj().put("identity", identity("alex 1", 1)).json());
        until(() -> keys.contact(ALEX).trust() == DeviceKeys.Trust.BACK);
        assertEquals(new DeviceKeys.Contact(DeviceKeys.Trust.BACK, false, true, FakeStore.number("false")), keys.contact(ALEX),
                "nothing is decided for the player");
        assertThrows(CompletionException.class, () -> keys.keep(ALEX, FakeStore.number("alex")).join(), "not what was asked about");
        assertEquals(List.of("1 changed", "1 back"), link.warnings);
        keys.keep(ALEX, FakeStore.number("false")).get(10, TimeUnit.SECONDS);
        assertEquals(new DeviceKeys.Contact(DeviceKeys.Trust.KNOWN, true, false, FakeStore.number("alex")), keys.contact(ALEX));
        assertThrows(CompletionException.class, () -> keys.keep(ALEX, FakeStore.number("alex")).join(), "no question is open");
        assertTrue(keys.contact(ALEX).verified());
    }

    @Test
    void whatIsRefusedOrReplacedCountsAsOutdated() throws Exception {
        signIn();
        for (String f : List.of(ALEX, TOBY)) {
            keys.changed(f, identity("first 1", 1));
            keys.changed(f, identity("second 1", 1));
            until(() -> keys.contact(f) != null && keys.contact(f).trust() == DeviceKeys.Trust.CHANGED);
        }
        // the server still shows the second one
        keys.keep(ALEX, FakeStore.number("second")).get(10, TimeUnit.SECONDS);
        assertEquals(new DeviceKeys.Contact(DeviceKeys.Trust.ROLLBACK, false, false, ""), keys.contact(ALEX));
        keys.changed(TOBY, identity("first 1", 1));
        call("identity.get", 0).answer.complete(Js.obj().put("identity", identity("first 1", 1)).json());
        until(() -> keys.contact(TOBY).trust() == DeviceKeys.Trust.BACK);
        keys.accept(TOBY, FakeStore.number("second")).get(10, TimeUnit.SECONDS);
        assertEquals(new DeviceKeys.Contact(DeviceKeys.Trust.ROLLBACK, false, false, ""), keys.contact(TOBY));
        assertEquals(List.of("1 changed", "2 changed", "2 back"), link.warnings, "no warning about the own decision");
    }

    @Test
    void anOldListIsAskedForAgainBeforeTheWarning() throws Exception {
        signIn();
        keys.changed(ALEX, identity("alex 5", 1));
        keys.changed(ALEX, identity("alex 4", 1));
        call("identity.get", 0).answer.complete(Js.obj().put("identity", identity("alex 5", 1)).json());
        until(() -> keys.contact(ALEX) != null);
        assertEquals(List.of(), link.warnings);
        keys.changed(ALEX, identity("alex 4", 1));
        call("identity.get", 1).answer.complete(Js.obj().put("identity", identity("alex 4", 1)).json());
        until(() -> keys.contact(ALEX).trust() == DeviceKeys.Trust.ROLLBACK);
        assertEquals(List.of("1 rollback"), link.warnings);
    }

    @Test
    void aListWithoutAValidSignatureIsNotUsed() throws Exception {
        signIn();
        keys.changed(ALEX, identity("alex 1", 0));
        until(() -> keys.contact(ALEX) != null);
        assertEquals(new DeviceKeys.Contact(DeviceKeys.Trust.INVALID, false, false, ""), keys.contact(ALEX));
        keys.changed(ALEX, JsonNull.INSTANCE);
        until(() -> keys.contact(ALEX).trust() == DeviceKeys.Trust.NONE);
        assertEquals(List.of("1 invalid"), link.warnings);
    }

    @Test
    void afterTheLoginOnlyComparedFriendsAreLookedAt() throws Exception {
        signIn();
        for (String f : List.of(ALEX, TOBY)) {
            keys.changed(f, identity("friend 1", 1));
            until(() -> keys.contact(f) != null);
        }
        keys.verify(TOBY, FakeStore.number("friend"), true).get(10, TimeUnit.SECONDS);
        keys.disconnected();
        keys.connected(welcome(identity("me 1", 1)), ME, List.of(ALEX, TOBY), false);
        Call asked = call("identity.get", 0);
        assertEquals(TOBY, Js.str(asked.body, "uuid", ""));
        asked.answer.complete(Js.obj().put("identity", identity("new 1", 1)).json());
        until(() -> !link.warnings.isEmpty());
        assertEquals(List.of("2 changed"), link.warnings);
        Thread.sleep(400);
        assertEquals(1, link.calls.stream().filter(c -> c.op().equals("identity.get")).count());
    }

    @Test
    void aRequestForANewIdentityIsToldOnce() throws Exception {
        signIn();
        keys.reset(5_000);
        keys.reset(5_000);
        until(() -> keys.status().resetDue() == 5_000);
        keys.reset(0);
        until(() -> keys.status().resetDue() == 0);
        assertEquals(List.of(5_000L), link.resets);
        assertEquals(DeviceKeys.State.READY, keys.status().state());
    }

    @Test
    void anErrorOfTheLibraryEndsNothingElse() throws Exception {
        load();
        store.broken = true;
        keys.connected(welcome(identity("me 1", 1)), ME, List.of(ALEX), false);
        state(DeviceKeys.State.FAILED);
        store.broken = false;
        keys.disconnected();
        keys.connected(welcome(identity("me 1", 1)), ME, List.of(), false);
        call("device.hello", 0).answer.complete(new JsonObject());
        state(DeviceKeys.State.READY);
    }
}
