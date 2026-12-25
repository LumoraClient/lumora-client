package dev.lumora.core.hub;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.FakePlatform;
import dev.lumora.core.LumoraCore;
import dev.lumora.core.addon.AddonStore;
import dev.lumora.core.addon.StoreFixture;
import dev.lumora.core.extras.Extras;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorePageTest {
    private static final int[][] SIZES = {{320, 240}, {427, 240}, {480, 270}, {640, 360}, {854, 480}, {1280, 720}};
    private static final int STORE = 6;

    @TempDir
    Path root;
    private StoreFixture server;
    private FakePlatform platform;
    private LumoraCore core;

    /** Text drawn at a place. */
    private record Drawn(String text, int x, int y, int w, boolean content) {
    }

    @BeforeEach
    void start() throws IOException {
        server = new StoreFixture(root);
        platform = new FakePlatform(root);
        core = new LumoraCore(platform);
        core.loadAddons(Extras.candidates(platform));
    }

    @AfterEach
    void stop() {
        HubView.select(0);
        server.close();
        core.stopping();
    }

    private HubView view(AddonStore store) {
        HubView v = new HubView(core, new HubViewTest.FakeHost(), store);
        v.tipDelay = 0;
        HubView.select(STORE);
        return v;
    }

    /** Draws the hub and notes where every text ends up; {@code content}: in the scrolling part of the page. */
    private static List<Drawn> draw(HubView view, int w, int h, int mx, int my) {
        List<Drawn> out = new ArrayList<>();
        FakeGraphics g = new FakeGraphics();
        boolean[] content = {false};
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "enableScissor" -> content[0] = true;
                case "disableScissor" -> content[0] = false;
                case "text" -> out.add(new Drawn((String) args[0], (int) args[1], (int) args[2], g.textWidth((String) args[0]), content[0]));
                default -> {
                }
            }
            if (method.isDefault() && method.getDeclaringClass() == HudGraphics.class && !method.getName().equals("text")) {
                return InvocationHandler.invokeDefault(proxy, method, args);
            }
            try {
                return method.invoke(g, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        };
        view.render((HudGraphics) Proxy.newProxyInstance(HudGraphics.class.getClassLoader(), new Class<?>[]{HudGraphics.class}, handler),
                w, h, mx, my);
        assertEquals(0, g.depth, "push/pop balanced");
        return out;
    }

    private static boolean shows(List<Drawn> drawn, String text) {
        return drawn.stream().anyMatch(d -> d.text().contains(text));
    }

    /** No text of the page leaves the hub or lies on another one. */
    private static void tidy(List<Drawn> drawn, int width, String where) {
        List<Drawn> page = drawn.stream().filter(Drawn::content).filter(d -> !d.text().isBlank()).toList();
        for (int i = 0; i < page.size(); i++) {
            Drawn a = page.get(i);
            assertTrue(a.x() >= 0 && a.x() + a.w() <= width - 8, where + ": leaves the hub: " + a);
            for (int k = i + 1; k < page.size(); k++) {
                Drawn b = page.get(k);
                boolean apart = a.x() + a.w() <= b.x() || b.x() + b.w() <= a.x() || a.y() + 8 <= b.y() || b.y() + 8 <= a.y();
                assertTrue(apart, where + ": on top of each other: " + a + " and " + b);
            }
        }
    }

    /** Clicks the text on the page (scrolled into view). */
    private static boolean click(HubView view, String text) {
        for (int scroll = 0; scroll < 60; scroll++) {
            for (Drawn d : draw(view, 854, 480, 0, 0)) {
                if (d.content() && d.text().equals(text) && d.y() > view.contentTop && d.y() + 8 < view.contentBottom) {
                    return view.mouseClicked(d.x() + 2, d.y() + 4, 0);
                }
            }
            view.mouseScrolled(427, 300, -1);
        }
        return false;
    }

    /** Every state of a card at once. */
    private AddonStore everyState() throws Exception {
        StoreFixture.write(root.resolve("game/addons/old.jar"), jar("updating", "1.0.0"));
        StoreFixture.write(root.resolve("game/addons/old2.jar"), jar("updating-with-a-long-name", "1.0.0"));
        StoreFixture.write(root.resolve("game/addons/there.jar"), jar("there", "1.0.0"));
        server.put("updating", "1.1.0").put("updating-with-a-long-name", "10.20.30").put("there", "1.0.0").put("plain", "1.0.0")
                .put("fresh", "1.0.0").with("fresh", "\"created\":1766500000000,").put("later", "1.0.0").put("toonew", "1.0.0", "1.8.9")
                .put("missing", "1.0.0").icon("plain", StoreFixture.png(32, 32));
        AddonStore s = server.checked();
        StoreFixture.install(s, "later");
        server.breakFile("missing", "1.0.0");
        assertTrue(StoreFixture.install(s, "missing").failure() != null);
        return s;
    }

    private static byte[] jar(String id, String version) {
        return StoreFixture.jar(id, version, "*", "{}");
    }

    @Test
    void everyStateFitsOnSmallAndLargeScreens() throws Exception {
        HubView view = view(everyState());
        for (int[] size : SIZES) {
            String where = size[0] + "x" + size[1];
            List<Drawn> all = new ArrayList<>();
            for (int scroll = 0; scroll < 40; scroll++) {
                List<Drawn> frame = draw(view, size[0], size[1], size[0] * 3 / 4, size[1] - 40);
                tidy(frame, size[0], where);
                all.addAll(frame);
                view.mouseScrolled(size[0] - 40, size[1] - 40, -1);
            }
            assertTrue(view.contentBottom - view.contentTop >= 50, where + ": room for the cards");
            for (String text : List.of("Update all", "Notifications", "Install", "Update", "Try again", "Installed", "Not compatible")) {
                assertTrue(shows(all, text), where + " shows " + text);
            }
            assertTrue(shows(all, "Active after") && shows(all, "v1.0.0 → v1.1.0"), where);
            HubView.select(0);
            draw(view, size[0], size[1], 0, 0);
            HubView.select(STORE);
        }
        assertTrue(platform.textures.keySet().stream().anyMatch(p -> p.startsWith("addon-store/")), "the store's icon is used");
        view.removed();
        assertTrue(platform.textures.isEmpty(), "freed with the hub");
    }

    @Test
    void updatesComeFirstThenNewOnes() throws Exception {
        AddonStore s = everyState();
        assertEquals(List.of("updating", "updating-with-a-long-name", "fresh"),
                s.snapshot().items().subList(0, 3).stream().map(AddonStore.Item::id).toList());
        HubView view = view(s);
        HubView.select(0);
        List<Drawn> hub = draw(view, 854, 480, 0, 0);
        Drawn entry = entry(hub, "Addon store");
        assertTrue(hub.stream().anyMatch(d -> d.text().equals("§e2") && d.y() == entry.y()), "the sidebar counts the updates");
    }

    /** An entry of the sidebar. */
    private static Drawn entry(List<Drawn> drawn, String label) {
        List<Drawn> found = drawn.stream().filter(d -> !d.content() && d.text().replace("§e", "").equals(label)).toList();
        assertEquals(1, found.size(), label + " is there once: " + found);
        return found.get(0);
    }

    @Test
    void theStoreIsItsOwnSectionRightBelowAddons() throws Exception {
        HubView view = view(everyState());
        for (int[] size : SIZES) {
            String where = size[0] + "x" + size[1];
            HubView.select(0);
            List<Drawn> hub = draw(view, size[0], size[1], 0, 0);
            Drawn addons = entry(hub, "Addons");
            Drawn store = entry(hub, "Addon store");
            Drawn friends = entry(hub, "Friends");
            Drawn general = hub.stream().filter(d -> d.text().contains("New profile")).findFirst().orElseThrow();
            assertEquals(addons.x(), store.x(), where);
            assertEquals(store.y() - addons.y(), friends.y() - store.y(), where + ": directly between Addons and Friends");
            assertTrue(store.text().startsWith("§e") || hub.stream().anyMatch(d -> d.text().equals("§e2") && d.y() == store.y()),
                    where + ": the updates are seen, as a number or as a yellow name");
            assertTrue(entry(hub, "Emotes").y() + 8 < general.y(), where + ": all sections fit");
            for (Drawn d : hub) {
                assertTrue(d == store || d.y() != store.y() || d.x() >= store.x() + store.w() || d.x() + d.w() <= store.x(), where + ": over the name: " + d);
            }
            assertTrue(view.mouseClicked(store.x() + 2, store.y() + 4, 0), where);
            List<Drawn> page = draw(view, size[0], size[1], 0, 0);
            assertTrue(shows(page, "§lAddon store"), where + ": opened");
            assertFalse(shows(page, "Library"), where + ": without the tabs of the Addons page");
        }
    }

    @Test
    void anEmptyAnUnreachableAndAnUnknownStoreSaySo() {
        HubView view = view(server.store());
        assertTrue(shows(draw(view, 854, 480, 0, 0), "Loading the addon store"));
        view = view(server.checked());
        assertTrue(shows(draw(view, 854, 480, 0, 0), "no addons in the store yet"));
        server.put("timer", "1.0.0");
        server.checked();
        server.stopAnswering();
        view = view(server.checked());
        for (int[] size : SIZES) {
            List<Drawn> d = draw(view, size[0], size[1], 0, 0);
            assertTrue(shows(d, "Store not"), size[0] + ": " + d);
            tidy(d, size[0], size[0] + " offline");
        }
        assertTrue(shows(draw(view, 854, 480, 0, 0), "timer name"), "the last list");
    }

    @Test
    void theHoverWindowTellsMoreAndStaysOnTheScreen() throws Exception {
        AddonStore s = everyState();
        for (int[] size : new int[][]{{320, 240}, {854, 480}}) {
            HubView view = view(s);
            List<Drawn> all = new ArrayList<>();
            for (int scroll = 0; scroll < 40; scroll++) {
                List<Drawn> frame = draw(view, size[0], size[1], size[0] * 45 / 100, view.contentTop + 20);
                for (Drawn d : frame) {
                    assertTrue(d.content() || d.y() >= 0 && d.y() + 8 <= size[1] && d.x() + d.w() <= size[0], size[0] + ": " + d);
                }
                all.addAll(frame);
                view.mouseScrolled(size[0] - 40, size[1] - 40, -1);
            }
            assertTrue(shows(all, "New in 1.1.0:") && shows(all, "Notes of updating 1.1.0"), "notes at " + size[0]);
            assertTrue(shows(all, "May: show things on the") && shows(all, "Minecraft: all versions"), "permissions at " + size[0]);
        }
    }

    @Test
    void theButtonsInstallUpdateAllAndRemoveAfterAQuestion() throws Exception {
        StoreFixture.write(root.resolve("game/addons/one.jar"), jar("one", "1.0.0"));
        StoreFixture.write(root.resolve("game/addons/two.jar"), jar("two", "1.0.0"));
        server.put("one", "1.1.0").put("two", "1.1.0").put("three", "1.0.0");
        AddonStore s = server.checked();
        HubView view = view(s);
        assertTrue(click(view, "Update all"));
        waitFor(() -> s.snapshot().updates() == 0);
        assertTrue(click(view, "Install"));
        waitFor(() -> Files.exists(root.resolve("game/addons/three-1.0.0.jar"))
                && s.snapshot().items().stream().allMatch(i -> s.state(i) == AddonStore.State.RESTART));

        search(view, "three");
        List<Drawn> page = draw(view, 854, 480, 0, 0);
        assertFalse(shows(page, "one name"), "the search works here too");
        // the bin sits at the right end of the button row
        Drawn state = page.stream().filter(d -> d.content() && d.text().equals("Active after restart")).findFirst().orElseThrow();
        int binX = state.x() + state.w() + 8 + 4 + 7;
        view.mouseClicked(binX, state.y() + 4, 0);
        assertTrue(shows(draw(view, 854, 480, 0, 0), "Really remove?"));
        view.mouseClicked(binX, state.y() + 4, 0);
        assertTrue(Files.exists(root.resolve("game/addons/three-1.0.0.jar")), "a double click does not answer the question");
        Thread.sleep(StorePage.CONFIRM_DELAY_MS + 50);
        draw(view, 854, 480, 0, 0);
        view.mouseClicked(binX, state.y() + 4, 0);
        waitFor(() -> !Files.exists(root.resolve("game/addons/three-1.0.0.jar")));
        waitFor(() -> shows(draw(view, 854, 480, 0, 0), "Install"));
    }

    private static void search(HubView view, String text) throws InterruptedException {
        Thread.sleep(220); // the hub ignores the key that opened it
        view.keyPressed(Keys.F, true, false);
        for (char c : text.toCharArray()) {
            view.charTyped(c);
        }
    }

    private static void waitFor(java.util.function.BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + 20_000_000_000L;
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "nothing happens");
            Thread.sleep(5);
        }
    }
}
