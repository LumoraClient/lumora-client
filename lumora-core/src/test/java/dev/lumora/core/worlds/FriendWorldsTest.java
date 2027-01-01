package dev.lumora.core.worlds;

import com.google.gson.JsonObject;
import dev.lumora.api.connection.ServerConnection;
import dev.lumora.api.game.ConnectionInfo;
import dev.lumora.core.LanguageFiles;
import dev.lumora.core.browser.BrowserPlatform;
import dev.lumora.core.browser.WorldPlan;
import dev.lumora.core.connection.ConnectionAttempt;
import dev.lumora.core.connection.ConnectionTracker;
import dev.lumora.core.social.SocialFixture;
import dev.lumora.social.Js;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendWorld;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.SharedWorld;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Sharing the own world and joining the one of a friend, without Minecraft and without a server. */
@Timeout(30)
class FriendWorldsTest {
    private static final Profile ALEX = SocialFixture.ALEX;
    private static final UUID ALEX_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");

    @TempDir
    Path dir;
    private SocialFixture with;
    private FriendWorlds worlds;
    private List<String> sent;
    private final Host host = new Host();
    private final List<String> joined = new ArrayList<>();

    /** The own world. */
    private static final class Host implements WorldHostPlatform {
        final List<String> calls = new ArrayList<>();
        int port = -1;
        boolean localOnly;
        boolean works = true;
        boolean closes;

        @Override public int port() { return port; }

        @Override
        public int open(GuestMode mode, boolean cheats, int wanted) {
            calls.add("open " + mode + " " + cheats);
            localOnly = FriendWorlds.local();
            port = works ? wanted : 0;
            return port;
        }

        @Override public boolean close() { calls.add("close"); port = closes ? 0 : port; return closes; }
        @Override public String worldName() { return "Insel"; }
        @Override public void leave() { calls.add("leave"); port = -1; }
        @Override public boolean ready() { return true; }
    }

    @BeforeEach
    void start() {
        with = new SocialFixture(dir);
        with.platform.translations = LanguageFiles.translations("en_us");
        with.platform.mc = "1.21.4";
        with.platform.worldHost = host;
        with.platform.browsers = new BrowserPlatform() {
            @Override public void join(String address, String name) { joined.add(address + " " + name); }
            @Override public void playWorld(String folder, String name) { }
            @Override public void createWorld() { }
            @Override public void createWorld(WorldPlan plan, boolean openMenu) { }
            @Override public void openClassic(boolean multiplayer) { }
            @Override public int protocolVersion() { return 769; }
        };
        worlds = with.social.worlds();
        worlds.installGlobal();
        sent = with.connect();
        with.receive(SocialFixture.welcome(List.of(new Friend(ALEX, SocialFixture.MENU, 1))).put("caps", Js.array(List.of("worlds"), Js::prim)));
    }

    @AfterEach
    void stop() {
        with.close();
    }

    private void until(BooleanSupplier what) {
        while (!what.getAsBoolean()) { // the test has a time limit
            with.core.tick();
            Thread.onSpinWait();
        }
    }

    private void share() {
        host.port = 0;
        with.platform.inWorld = true;
        with.platform.connection = new ConnectionInfo(ConnectionInfo.Kind.SINGLEPLAYER, "", -1);
        worlds.share();
        with.answer(SocialFixture.last(sent, "world.open"), Js.op("ok"));
        with.receive(Js.op("world.mine").put("world", new SharedWorld("id1", true, 7, List.of(), List.of()).json()));
        until(worlds::sharing);
    }

    private static SocketAddress from(String ip) throws Exception {
        return new InetSocketAddress(InetAddress.getByName(ip), 50_000);
    }

    @Test
    void sharesTheWorldOnlyOnThisComputer() {
        assertNull(FriendWorlds.button(), "in no world");
        host.port = 0;
        with.platform.inWorld = true;
        assertEquals("Play with friends", FriendWorlds.button());
        share();
        assertTrue(host.localOnly);
        assertEquals("/127.0.0.1", String.valueOf(FriendWorlds.bind(null)));
        assertEquals(List.of("open SURVIVAL false"), host.calls);
        JsonObject open = SocialFixture.last(sent, "world.open");
        assertEquals("1.21.4", Js.str(open, "version", ""));
        assertEquals("", Js.str(open, "name", "?"), "the name only if the player wants it");
        assertEquals("Shared · 0/7", FriendWorlds.button());

        worlds.settings(worlds.settings().withName(true).withFriends(false));
        open = SocialFixture.last(sent, "world.open");
        assertEquals("Insel", Js.str(open, "name", ""));
        assertEquals("id1", Js.str(open, "id", ""));
        assertFalse(Js.bool(open, "friends", true));
    }

    @Test
    void nothingIsOpenedIfTheServerRefuses() {
        host.port = 0;
        with.platform.inWorld = true;
        worlds.share();
        with.answer(SocialFixture.last(sent, "world.open"), Js.op("error").put("message", "off").put("code", "world.off"));
        with.core.tick();
        assertFalse(worlds.sharing());
        assertEquals(List.of(), host.calls);
        host.works = false;
        worlds.share();
        with.answer(SocialFixture.last(sent, "world.open"), Js.op("ok"));
        until(() -> SocialFixture.last(sent, "world.close") != null);
        assertFalse(worlds.sharing(), "Minecraft could not open it");
    }

    @Test
    void onlyAnnouncedFriendsGetIn() throws Exception {
        assertNull(FriendWorlds.refuse(from("127.0.0.1"), ALEX_ID), "a world Lumora has nothing to do with");
        share();
        assertNotNull(FriendWorlds.refuse(from("127.0.0.1"), ALEX_ID));
        assertNull(FriendWorlds.refuse(new SocketAddress() { }, UUID.randomUUID()), "the host");
        assertNull(FriendWorlds.refuse(from("192.168.1.7"), UUID.randomUUID()), "the home network, if Minecraft opened it there");
        with.platform.connection = new ConnectionInfo(ConnectionInfo.Kind.SINGLEPLAYER, "", -1);
        worlds.stopSharing();
        assertNotNull(SocialFixture.last(sent, "world.close"));
        assertEquals("close", host.calls.get(1));
        assertNotNull(FriendWorlds.refuse(from("127.0.0.1"), ALEX_ID), "older versions keep the port open until the world is left");
        host.port = -1;
        with.core.tick();
        worlds.tick();
        assertNull(FriendWorlds.refuse(from("127.0.0.1"), ALEX_ID));
        assertFalse(FriendWorlds.local());
    }

    @Test
    void minecraftsOwnLanWorkAgainWhereItCanBeClosed() throws Exception {
        host.closes = true;
        share();
        worlds.stopSharing();
        assertFalse(FriendWorlds.local());
        assertNull(FriendWorlds.bind(null));
        assertNull(FriendWorlds.refuse(from("127.0.0.1"), ALEX_ID));
        assertEquals(0, host.port);
    }

    @Test
    void aWorldThatIsOpenInTheHomeNetworkStaysOpenThere() {
        host.port = 4711;
        with.platform.inWorld = true;
        worlds.share();
        with.answer(SocialFixture.last(sent, "world.open"), Js.op("ok"));
        until(worlds::sharing);
        assertFalse(FriendWorlds.local());
        worlds.stopSharing();
        assertEquals(List.of(), host.calls);
    }

    @Test
    void leavingTheWorldEndsSharing() {
        share();
        host.port = -1;
        worlds.tick();
        assertFalse(worlds.sharing());
        assertNotNull(SocialFixture.last(sent, "world.close"));
    }

    private FriendWorlds.Visit join() {
        with.receive(Js.op("world").put("uuid", ALEX.uuid).put("world", new FriendWorld("1.21.4", 1, 8, "", false).json()));
        int before = joined.size();
        worlds.join(ALEX.uuid);
        with.answer(SocialFixture.last(sent, "world.join"), Js.op("ok").put("ticket", "ticket"));
        until(() -> joined.size() > before);
        return FriendWorlds.visit(tunnel());
    }

    private String tunnel() {
        return joined.get(joined.size() - 1).split(" ", 2)[0];
    }

    @Test
    void theAddressOfTheTunnelIsShownNowhere() {
        FriendWorlds.Visit v = join();
        String address = tunnel();
        assertTrue(address.matches("127\\.0\\.0\\.1:\\d+"), address);
        assertEquals("World of Alex", v.label);
        assertEquals("", FriendWorlds.address(address));
        assertEquals("127.0.0.1:1", FriendWorlds.address("127.0.0.1:1"), "another server on this computer");

        ConnectionTracker tracker = new ConnectionTracker(e -> { }, System::currentTimeMillis);
        tracker.begin(new ConnectionAttempt() {
            @Override public String serverName() { return v.label; }
            @Override public String serverAddress() { return address; }
            @Override public String stage() { return "login"; }
            @Override public String statusKey() { return ""; }
            @Override public String remoteAddress() { return "/" + address; }
            @Override public void cancel() { }
        });
        tracker.tick();
        tracker.worldJoined(true);
        ServerConnection c = tracker.snapshot();
        assertEquals("World of Alex", c.name());
        assertEquals("", c.address());
        assertEquals("", tracker.remoteAddress());
        assertEquals(v, tracker.visit());

        with.platform.inWorld = true;
        with.platform.connection = new ConnectionInfo(ConnectionInfo.Kind.MULTIPLAYER, FriendWorlds.address(address), 20);
        assertEquals(v, FriendWorlds.here(with.platform.connection));
        for (int i = 0; i < 40; i++) {
            with.core.tick();
            with.social.tick();
        }
        JsonObject presence = SocialFixture.last(sent, "presence");
        assertEquals(new Presence(Presence.State.MULTIPLAYER, "", "1.21.4"), Presence.read(Js.obj(presence, "presence")));
        String port = address.substring(address.indexOf(':') + 1);
        assertFalse(String.join("\n", sent).contains(port), "sent");
        assertFalse(String.join("\n", with.platform.logs).contains(port), "log");

        with.platform.connection = new ConnectionInfo(ConnectionInfo.Kind.MULTIPLAYER, "play.example.net", 20);
        assertNull(FriendWorlds.here(with.platform.connection));
    }

    @Test
    void joiningLeavesTheOwnWorldAndEachJoinHasItsOwnTunnel() {
        with.platform.inWorld = true;
        FriendWorlds.Visit first = join();
        assertEquals(List.of("leave"), host.calls);
        with.platform.inWorld = false;
        String before = tunnel();
        join();
        until(() -> first.ended() != 0);
        assertEquals(before, FriendWorlds.address(before), "only the current one");
        assertEquals("", FriendWorlds.address(tunnel()));
    }

    @Test
    void settingsAreKept() throws Exception {
        ShareSettings s = new ShareSettings(false, true, 3, WorldHostPlatform.GuestMode.ADVENTURE, true);
        Path file = dir.resolve("a").resolve("s.json");
        s.write(file);
        assertEquals(s, ShareSettings.read(file));
        Files.writeString(file, "{\"max\":-4,\"mode\":\"x\"}");
        assertEquals(ShareSettings.STANDARD, ShareSettings.read(file));
        Files.writeString(file, "nonsense");
        assertEquals(ShareSettings.STANDARD, ShareSettings.read(file));
    }
}
