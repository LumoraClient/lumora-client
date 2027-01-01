package dev.lumora.core.worlds;

import com.google.gson.JsonObject;
import dev.lumora.api.input.Keys;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.LanguageFiles;
import dev.lumora.core.browser.BrowserPlatform;
import dev.lumora.core.browser.ServerBrowserView;
import dev.lumora.core.browser.WorldPlan;
import dev.lumora.core.browser.WorldShareView;
import dev.lumora.core.connection.ConnectionAttempt;
import dev.lumora.core.connection.ConnectionModule;
import dev.lumora.core.social.SocialFixture;
import dev.lumora.social.Js;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendWorld;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.SharedWorld;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The screens around worlds of friends, drawn and clicked in the smallest and a usual window. */
@Timeout(30)
class WorldViewsTest {
    private static final Profile ALEX = SocialFixture.ALEX;
    private static final Profile TOBY = SocialFixture.TOBY;
    private static final int[][] SIZES = {{320, 240}, {427, 240}, {640, 360}};

    @TempDir
    Path dir;
    private SocialFixture with;
    private FriendWorlds worlds;
    private List<String> sent;
    private final List<String> joined = new ArrayList<>();
    private int port = -1;
    private boolean modes = true;

    private final BrowserPlatform game = new BrowserPlatform() {
        @Override public void join(String address, String name) { joined.add(address + " " + name); }
        @Override public void playWorld(String folder, String name) { }
        @Override public void createWorld() { }
        @Override public void createWorld(WorldPlan plan, boolean openMenu) { }
        @Override public void openClassic(boolean multiplayer) { }
        @Override public int protocolVersion() { return 769; }
    };

    private final WorldHostPlatform host = new WorldHostPlatform() {
        @Override public int port() { return port; }
        @Override public int open(GuestMode mode, boolean cheats, int wanted) { return port = wanted; }
        @Override public boolean close() { return false; }
        @Override public boolean modes() { return modes; }
        @Override public String worldName() { return "Insel"; }
        @Override public void leave() { port = -1; }
        @Override public boolean ready() { return true; }
    };

    @BeforeEach
    void start() {
        with = new SocialFixture(dir);
        with.platform.translations = LanguageFiles.translations("en_us");
        with.platform.mc = "1.21.4";
        with.platform.worldHost = host;
        with.platform.browsers = game;
        worlds = with.social.worlds();
        worlds.installGlobal();
        sent = with.connect();
        with.receive(SocialFixture.welcome(List.of(new Friend(ALEX, SocialFixture.MENU, 1), new Friend(TOBY, SocialFixture.MENU, 1)))
                .put("caps", Js.array(List.of("worlds"), Js::prim)));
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

    /** Draws the view; no text may leave the window or overlap another one in its line. */
    private static FakeGraphics draw(AddonView view, int w, int h) {
        FakeGraphics g = new FakeGraphics();
        view.render(g, w, h, -1, -1);
        assertEquals(0, g.depth);
        for (int i = 0; i < g.texts.size(); i++) {
            int[] a = g.textOnScreen.get(i);
            String text = g.texts.get(i);
            assertTrue(a[0] >= 0 && a[0] + text.replaceAll("§.", "").length() * 6 <= w && a[1] >= 0 && a[1] + 8 <= h, w + "x" + h + " " + text + " at " + a[0] + "," + a[1]);
        }
        return g;
    }

    private static void click(AddonView view, int w, int h, String label) {
        FakeGraphics g = draw(view, w, h);
        int i = g.texts.lastIndexOf(label);
        assertTrue(i >= 0, label + " in " + g.texts);
        int[] at = g.textOnScreen.get(i);
        view.mouseClicked(at[0] + 2, at[1] + 2, 0);
        view.mouseReleased(at[0] + 2, at[1] + 2, 0);
    }

    private static boolean shows(FakeGraphics g, String part) {
        return g.texts.stream().anyMatch(s -> s.contains(part));
    }

    private void shared(List<Profile> guests, List<Profile> invited) {
        with.receive(Js.op("world.mine").put("world", new SharedWorld("id1", true, 7, guests, invited).json()));
    }

    @Test
    void sharesTheWorldWithTheChosenRules() {
        port = 0;
        with.platform.inWorld = true;
        WorldShareView view = new WorldShareView(with.platform, game, worlds);
        for (int[] s : SIZES) {
            assertTrue(shows(draw(view, s[0], s[1]), "Share"));
        }
        click(view, 640, 360, "Guests: Survival");
        click(view, 640, 360, "At most 7 guests");
        draw(view, 640, 360);
        assertEquals(WorldHostPlatform.GuestMode.CREATIVE, worlds.settings().mode());
        assertEquals(1, worlds.settings().max());

        click(view, 640, 360, "Share world");
        JsonObject open = SocialFixture.last(sent, "world.open");
        assertEquals(1, Js.num(open, "max", 0));
        with.answer(open, Js.op("ok"));
        until(worlds::sharing);
        shared(List.of(ALEX), List.of());
        for (int[] s : SIZES) {
            FakeGraphics g = draw(view, s[0], s[1]);
            assertTrue(g.texts.contains("Alex") && g.texts.contains("Toby"), s[0] + " " + g.texts);
            assertFalse(shows(g, "Guests: "), "Minecraft takes the rules only once");
        }
        click(view, 640, 360, "Invite");
        assertEquals(TOBY.uuid, Js.str(SocialFixture.last(sent, "world.invite"), "uuid", ""));
        shared(List.of(ALEX), List.of(TOBY));
        assertTrue(draw(view, 640, 360).texts.contains("Take back"));
        view.keyPressed(Keys.ENTER, false, false);
        assertNull(SocialFixture.last(sent, "world.kick"), "only the button sends somebody away");
        click(view, 640, 360, "Remove");
        assertEquals(ALEX.uuid, Js.str(SocialFixture.last(sent, "world.kick"), "uuid", ""));
        click(view, 640, 360, "Stop sharing");
        assertFalse(worlds.sharing());
    }

    @Test
    void asksOnlyForWhatTheVersionCanDo() {
        port = 0;
        modes = false;
        with.platform.inWorld = true;
        FakeGraphics g = draw(new WorldShareView(with.platform, game, worlds), 640, 360);
        assertFalse(shows(g, "Guests: "));
        assertTrue(g.texts.contains("Cheats for guests"));
    }

    @Test
    void worldsOfFriendsAreAboveTheServers() {
        ServerBrowserView view = new ServerBrowserView(with.platform, game);
        assertFalse(shows(draw(view, 640, 360), "playing"));
        with.receive(Js.op("world").put("uuid", ALEX.uuid).put("world", new FriendWorld("1.21.4", 2, 7, "Castle", true).json()));
        with.receive(Js.op("world").put("uuid", TOBY.uuid).put("world", new FriendWorld("1.8.9", 1, 7, "", false).json()));
        FakeGraphics g = draw(view, 640, 360);
        assertTrue(g.texts.contains("Castle · Alex"), g.texts.toString());
        assertTrue(g.texts.contains("You are invited · 2 playing"), g.texts.toString());
        assertTrue(g.texts.contains("needs Minecraft 1.8.9"), g.texts.toString());
        for (int[] s : SIZES) {
            draw(view, s[0], s[1]);
        }
        with.receive(Js.op("world").put("uuid", ALEX.uuid));
        assertFalse(shows(draw(view, 640, 360), "Castle"));
    }

    @Test
    void connectingAndLosingAWorldNeverShowsTheAddress() {
        with.core.installGlobal();
        with.core.loadAddons(List.of());
        with.receive(Js.op("world").put("uuid", ALEX.uuid).put("world", new FriendWorld("1.21.4", 1, 7, "", false).json()));
        worlds.join(ALEX.uuid);
        with.answer(SocialFixture.last(sent, "world.join"), Js.op("ok").put("ticket", "ticket"));
        until(() -> joined.size() == 1);
        String address = joined.get(0).split(" ", 2)[0];
        AddonView connecting = ConnectionModule.connecting(new ConnectionAttempt() {
            @Override public String serverName() { return "World of Alex"; }
            @Override public String serverAddress() { return address; }
            @Override public String stage() { return "login"; }
            @Override public String statusKey() { return ""; }
            @Override public String remoteAddress() { return "/" + address; }
            @Override public void cancel() { }
        });
        assertNotNull(connecting, "Lumora's screen is on");
        for (int[] s : SIZES) {
            FakeGraphics g = draw(connecting, s[0], s[1]);
            assertTrue(shows(g, "World of Alex"), g.texts.toString());
            assertFalse(shows(g, "127.0.0.1"), g.texts.toString());
        }
        AddonView lost = ConnectionModule.disconnected(List.of("disconnect.lost"), "Connection lost");
        assertNotNull(lost);
        for (int[] s : SIZES) {
            FakeGraphics g = draw(lost, s[0], s[1]);
            assertTrue(shows(g, "World of Alex"), g.texts.toString());
            assertFalse(shows(g, "127.0.0.1"), g.texts.toString());
        }
        int asked = (int) sent.stream().filter(s -> s.contains("world.join")).count();
        click(lost, 640, 360, "Reconnect");
        assertEquals(asked + 1, sent.stream().filter(s -> s.contains("world.join")).count(), "a new ticket");
        assertEquals(1, joined.size(), "not the old address");
    }
}
