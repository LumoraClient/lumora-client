package dev.lumora.core.social;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.core.FakeGraphics;
import dev.lumora.social.Js;
import dev.lumora.social.e2ee.DeviceKeys;
import dev.lumora.social.e2ee.DeviceStore;
import dev.lumora.social.e2ee.IdentityData;
import dev.lumora.social.e2ee.Library;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the player sees of keys: the state in the settings, safety number and warning at a friend. */
class KeysViewTest {
    private static final Profile ALEX = SocialFixture.ALEX;
    private static final String FIRST = "11111 22222 33333 44444";

    /** Knows one friend; the first byte of a list is his identity. */
    private static final class Store implements DeviceStore {
        private int identity;
        /** The identity before an open change. */
        private int known;
        private boolean verified;
        private boolean unaccepted;
        private boolean wasVerified;

        @Override
        public String account() {
            return SocialFixture.ME.uuid;
        }

        @Override
        public String device() {
            return "d".repeat(32);
        }

        @Override
        public byte[] signHello(byte[] challenge) {
            return new byte[64];
        }

        @Override
        public List<byte[]> packages(int n) {
            return List.of();
        }

        @Override
        public byte[] lastResort() {
            return new byte[1];
        }

        @Override
        public int packageCount() {
            return 0;
        }

        @Override
        public Check check(String uuid, IdentityData d) {
            if (!uuid.equals(ALEX.uuid)) {
                return Check.SAME;
            }
            if (unaccepted && known == d.list()[0]) {
                return Check.BACK;
            }
            if (identity != 0 && identity != d.list()[0]) {
                known = identity;
                unaccepted = true;
                wasVerified = verified;
                verified = false;
            }
            identity = d.list()[0];
            return unaccepted ? Check.CHANGED : Check.SAME;
        }

        @Override
        public void accept(String uuid) {
            unaccepted = false;
        }

        @Override
        public void keep(String uuid) {
            identity = known;
            verified = wasVerified;
            unaccepted = false;
        }

        @Override
        public void verified(String uuid, boolean now) {
            verified = now;
            unaccepted &= !now;
        }

        @Override
        public Known known(String uuid) {
            return identity == 0 || !uuid.equals(ALEX.uuid) ? null : new Known(verified, unaccepted, wasVerified);
        }

        @Override
        public String safetyNumber(String uuid) {
            return identity + "11112222233333444445555566666777778888899999000001234567890";
        }

        @Override
        public void close() {
        }
    }

    /** One device, the one of {@link Store}. */
    private static JsonObject identity(int which) {
        byte[] list = new byte[70 + 73];
        list[0] = (byte) which;
        list[69] = 1;
        java.util.Arrays.fill(list, 70, 86, (byte) 0xdd);
        return Js.obj().put("list", Base64.getEncoder().encodeToString(list))
                .put("sig", Base64.getEncoder().encodeToString(new byte[64])).put("blocked", new JsonArray()).json();
    }

    private static FakeGraphics draw(SocialView view) {
        FakeGraphics g = new FakeGraphics();
        view.render(g, 800, 480, 0, 0);
        return g;
    }

    private static String text(SocialView view) {
        return String.join(" ", draw(view).texts);
    }

    private static void click(SocialView view, String label) {
        int[] at = SocialFixture.at(draw(view), label);
        view.mouseClicked(at[0] + 2, at[1] + 4, 0);
    }

    private static int notifications(SocialFixture f) {
        return f.core.notificationCenter().visibleCount() + f.core.notificationCenter().queuedCount();
    }

    private static void until(SocialFixture f, BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "nothing happened");
            Thread.sleep(5);
            f.social.tick();
        }
    }

    @Test
    void aFriendHasASafetyNumberAndAChangeWarns(@TempDir Path dir) throws Exception {
        try (SocialFixture f = new SocialFixture(dir, new DeviceKeys(Store::new))) {
            f.offerKeys();
            List<String> sent = f.connect();
            JsonObject e2ee = Js.obj().put("challenge", Base64.getEncoder().encodeToString(new byte[32]))
                    .put("identity", identity(9)).json();
            JsonArray caps = Js.array(List.of(DeviceKeys.CAP), Js::prim);
            f.receive(SocialFixture.welcome(List.of(new Friend(ALEX, SocialFixture.MENU, 1))).put("caps", caps).put("e2ee", e2ee));
            until(f, () -> SocialFixture.last(sent, "device.hello") != null);
            f.answer(SocialFixture.last(sent, "device.hello"), "ok");
            until(f, () -> f.client.keys().status().state() == DeviceKeys.State.READY);

            SocialView view = f.view();
            view.profile(ALEX.uuid, ALEX.name);
            draw(view);
            until(f, () -> SocialFixture.last(sent, "identity.get") != null);
            assertFalse(text(view).contains("SAFETY NUMBER"), "nothing before the answer");
            f.receive(Js.op("ok").put("rid", Js.num(SocialFixture.last(sent, "identity.get"), "rid", 0)).put("identity", identity(1)));
            until(f, () -> text(view).contains("SAFETY NUMBER"));
            assertTrue(draw(view).texts.contains(FIRST), draw(view).texts.toString());
            assertTrue(text(view).contains("Only comparing the number"));

            click(view, "Mark as compared");
            assertFalse(f.client.keys().contact(ALEX.uuid).verified(), "asks first");
            click(view, "All 60 digits the same?");
            until(f, () -> f.client.keys().contact(ALEX.uuid).verified());
            until(f, () -> text(view).contains("You have compared"));

            int before = notifications(f);
            f.receive(Js.op("identity.changed").put("uuid", ALEX.uuid).put("identity", identity(2)));
            until(f, () -> text(view).contains("has changed"));
            assertTrue(text(view).contains("You had compared the old number."));
            assertFalse(text(view).contains("You have compared"));
            until(f, () -> notifications(f) > before);
            assertTrue(draw(view).texts.contains("Stay with the known one"));

            // the server shows the first one again; it is asked twice
            f.receive(Js.op("identity.changed").put("uuid", ALEX.uuid).put("identity", identity(1)));
            JsonObject first = SocialFixture.last(sent, "identity.get");
            until(f, () -> !SocialFixture.last(sent, "identity.get").equals(first));
            f.receive(Js.op("ok").put("rid", Js.num(SocialFixture.last(sent, "identity.get"), "rid", 0)).put("identity", identity(1)));
            until(f, () -> text(view).contains("shows the known identity"));
            assertFalse(text(view).contains("Mark as compared"), "the number would be the one of the other identity");
            click(view, "Stay with the known one");
            assertEquals(DeviceKeys.Trust.BACK, f.client.keys().contact(ALEX.uuid).trust(), "asks first");
            click(view, "Reject the new one for good?");
            until(f, () -> text(view).contains("You have compared"));

            // the server hides what is known: the old number says nothing now
            f.receive(Js.op("identity.changed").put("uuid", ALEX.uuid).put("identity", JsonNull.INSTANCE));
            until(f, () -> text(view).contains("shows no keys of Alex"));
            assertFalse(text(view).contains("You have compared"));
            assertFalse(draw(view).texts.contains(FIRST));
            f.receive(Js.op("identity.changed").put("uuid", ALEX.uuid).put("identity", identity(1)));
            until(f, () -> text(view).contains("You have compared"));

            f.receive(Js.op("identity.changed").put("uuid", ALEX.uuid).put("identity", identity(4)));
            until(f, () -> text(view).contains("has changed"));
            click(view, "Accept without comparing");
            click(view, "Really without comparing?");
            until(f, () -> !text(view).contains("has changed"));
            assertFalse(f.client.keys().contact(ALEX.uuid).verified());

            // somebody who is no friend is not listened to
            f.receive(Js.op("identity.changed").put("uuid", SocialFixture.TOBY.uuid).put("identity", identity(3)));
            f.receive(Js.op("identity.changed").put("uuid", ALEX.uuid).put("identity", JsonNull.INSTANCE));
            until(f, () -> f.client.keys().contact(ALEX.uuid).trust() == DeviceKeys.Trust.MISSING);
            assertNull(f.client.keys().contact(SocialFixture.TOBY.uuid));
        }
    }

    @Test
    void theSettingsSayWhyThereAreNoKeys(@TempDir Path dir) throws Exception {
        DeviceKeys keys = new DeviceKeys(() -> {
            throw new Library.Unavailable(Library.Reason.LOCKED);
        });
        try (SocialFixture f = new SocialFixture(dir, keys)) {
            f.receive(SocialFixture.welcome(List.of()));
            SocialView view = f.view();
            view.show(SocialView.Section.SETTINGS);
            assertTrue(text(view).contains("KEYS ON THIS PC Loading"));
            keys.start();
            until(f, () -> text(view).contains("Another game with this account"));
            f.receive(SocialFixture.welcome(List.of(new Friend(ALEX, SocialFixture.MENU, 1))));
            assertEquals(1, f.client.friends().size(), "everything else works");
        }
    }

    @Test
    void numbersAreReadInGroupsOfFive() {
        assertEquals(FIRST + "\n55555 66666 77777 88888\n99999 00000 12345 67890",
                FriendDetails.groups(1 + "11112222233333444445555566666777778888899999000001234567890"));
        assertEquals("", FriendDetails.groups(""));
    }
}
