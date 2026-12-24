package dev.lumora.core.hub;

import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.input.Keybind;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.FakePlatform;
import dev.lumora.core.LumoraCore;
import dev.lumora.core.extras.Extras;
import dev.lumora.core.theme.LumoraTheme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HubViewTest {
    @TempDir
    Path dir;

    /** Client settings in a map, like lumora-client.json. */
    static final class FakeHost implements HubHost {
        final Map<String, Object> options = new HashMap<>(Map.of(
                "theme", "lumora", "accentColor", "purple", "customMainMenu", true, "menuBackground", true,
                "customLoadingScreen", true, "lumoraFont", true, "menuShaders", "auto", "zoomEnabled", true,
                "zoomFactor", 4.0, "transitionMillis", 220));

        {
            options.put("font", "inter");
        }
        int editorOpened;

        @Override public String versionLine() { return "Minecraft test · Java 25"; }
        @Override public boolean inWorld() { return false; }
        @Override public boolean has(String option) { return options.containsKey(option); }
        @Override public Object get(String option) { return options.get(option); }
        @Override public void set(String option, Object value) {
            options.put(option, value);
            if (option.equals("accentColor")) {
                LumoraTheme.setAccent(String.valueOf(value));
            }
        }
        boolean fonts = true;

        @Override public boolean fontSupported() { return fonts; }
        @Override public String zoomKey() { return "C"; }
        @Override public void openHudEditor() { editorOpened++; }
        int friendsOpened;
        @Override public void openFriends() { friendsOpened++; }
        String openedTitle;
        List<SettingsView.Section> openedSections = List.of();
        boolean openedWithEditor;

        @Override public void openSettings(String title, String description, SettingsGroup settings, List<Keybind> keybinds,
                                           Runnable onClose, boolean hudEditor) {
            openedTitle = title;
            openedWithEditor = hudEditor;
        }
        @Override public void openSettings(String title, String description, SettingsGroup settings, List<Keybind> keybinds,
                                           List<SettingsView.Section> sections, Runnable onClose, boolean hudEditor) {
            openedSections = sections;
            openSettings(title, description, settings, keybinds, onClose, hudEditor);
        }
        @Override public boolean classicMenuUntilRestart() { return false; }
        @Override public void showMainMenu(boolean lumora) { }
        @Override public String renderer() { return "OpenGL"; }
        @Override public String gpu() { return "Test GPU"; }
        @Override public String protocol() { return null; }
        @Override public boolean openProtocol() { return false; }
        @Override public void startBenchmark() { }
        @Override public String writeDiagnostics() { return "game.json"; }
        @Override public Path diagnosticsDirectory() { return null; }
        @Override public void openFolder(Path dir) { }
        @Override public void close() { }
    }

    @Test
    void smartMenusKeepTheCardsUntilSomethingTheyShowChanges() {
        LumoraCore core = core();
        dev.lumora.core.perf.PerformanceEngine.declareSupported(java.util.EnumSet.of(dev.lumora.core.perf.Optimization.SMART_HUD));
        dev.lumora.core.perf.PerformanceEngine.set(dev.lumora.core.perf.Optimization.SMART_HUD, true);
        HubView view = new HubView(core, new FakeHost());
        List<HubView.Card> first = view.cards();
        assertTrue(first == view.cards(), "nothing changed: same list");
        boolean armorBefore = first.stream().filter(c -> c.id().equals("addon:lumora-armor")).findFirst().orElseThrow().enabled();
        assertTrue(core.addonManager().setWanted("lumora-armor", !armorBefore).isEmpty());
        List<HubView.Card> afterToggle = view.cards();
        assertFalse(first == afterToggle, "an addon was switched: rebuilt");
        assertEquals(!armorBefore, afterToggle.stream().filter(c -> c.id().equals("addon:lumora-armor")).findFirst().orElseThrow().enabled());
        view.favorites().toggle("addon:lumora-armor");
        List<HubView.Card> afterFavorite = view.cards();
        assertFalse(afterToggle == afterFavorite, "a favourite changed the order: rebuilt");
        assertEquals("addon:lumora-armor", afterFavorite.get(0).id());
        dev.lumora.core.perf.PerformanceEngine.set(dev.lumora.core.perf.Optimization.SMART_HUD, false);
        assertFalse(view.cards() == view.cards(), "off: built every time like before");
    }

    /** The cores of this test; their IO thread is drained before JUnit deletes the temp folder. */
    private final List<LumoraCore> cores = new java.util.ArrayList<>();

    private LumoraCore core() {
        FakePlatform platform = new FakePlatform(dir);
        LumoraCore core = new LumoraCore(platform);
        core.loadAddons(Extras.candidates(platform));
        cores.add(core);
        return core;
    }

    @AfterEach
    void resetAccent() {
        // favourites and settings are written on the IO thread; a file still being written keeps Windows from
        // deleting the temp folder
        cores.forEach(c -> c.taskService().shutdown());
        LumoraTheme.setAccent("purple");
        HubView.select(0);
        dev.lumora.core.perf.PerformanceEngine.allOff();
    }

    @Test
    void everyPageRendersOnSmallAndLargeScreens() {
        LumoraCore core = core();
        HubView view = new HubView(core, new FakeHost());
        for (int page = 0; page < 7; page++) {
            HubView.select(page);
            for (int[] size : new int[][]{{320, 240}, {427, 240}, {854, 480}, {1280, 720}}) {
                FakeGraphics g = new FakeGraphics();
                view.render(g, size[0], size[1], size[0] / 2, size[1] / 2);
                assertEquals(0, g.depth, "push/pop balanced");
                assertTrue(g.texts.contains("§lLumora"), "brand on page " + page);
            }
        }
    }

    @Test
    void aModuleWithItsOwnHudWidgetIsOneCardWithTheWidgetAsSection() {
        LumoraCore core = core();
        FakeHost host = new FakeHost();
        HubView view = new HubView(core, host);
        List<HubView.Card> cards = view.cards();
        // Block-Overlay registers the "Block info" HUD widget: one card, no separate widget card
        assertTrue(core.widgets().stream().anyMatch(w -> w.addonId().equals("lumora-blockoverlay")));
        assertFalse(cards.stream().anyMatch(c -> c.id().startsWith("widget:lumora-blockoverlay")), cards.toString());
        HubView.Card card = cards.stream().filter(c -> c.id().equals("addon:lumora-blockoverlay")).findFirst().orElseThrow();
        assertTrue(card.settings() != null);
        card.settings().run();
        assertEquals("Block Overlay", host.openedTitle, "English name (lumora.module.lumora-blockoverlay)");
        assertTrue(host.openedWithEditor);
        assertEquals(1, host.openedSections.size());
        SettingsView.Section s = host.openedSections.get(0);
        assertTrue(s.title().startsWith("HUD · "), s.title());
        // no "Show in HUD" switch: whether a widget is in the HUD is decided in the HUD editor (like LabyMod)
        assertNull(s.switchLabel());
        assertNull(s.flip());
        // the search still finds the card by the widget's name
        String widgetName = s.title().substring("HUD · ".length());
        assertTrue(HubView.filter(cards, HubView.ALL, widgetName).contains(card), widgetName);
        // widgets of Lumora's collections stay cards of their own
        assertTrue(cards.stream().anyMatch(c -> c.id().startsWith("widget:lumora-info") || c.id().startsWith("widget:lumora:")));
    }

    @Test
    void armorHudIsOneCardWithEveryPieceAsItsOwnWidget() {
        LumoraCore core = core();
        assertTrue(core.addonManager().setWanted("lumora-armor", true).isEmpty());
        FakeHost host = new FakeHost();
        List<HubView.Card> cards = new HubView(core, host).cards();
        assertFalse(cards.stream().anyMatch(c -> c.id().startsWith("widget:lumora-armor")), "no card per piece");
        HubView.Card card = cards.stream().filter(c -> c.id().equals("addon:lumora-armor")).findFirst().orElseThrow();
        assertEquals("Armor HUD", card.name());
        assertEquals(dev.lumora.api.hud.WidgetCategory.COMBAT, card.category());
        card.settings().run();
        assertEquals(5, host.openedSections.size(), "helmet, chestplate, leggings, boots, held item");
        assertTrue(host.openedSections.stream().allMatch(s -> s.title().startsWith("HUD · ")));
    }

    /** Every module card name and description is in every language file of every version, the names in English. */
    @Test
    void moduleNamesComeFromTheLanguageFiles() throws Exception {
        LumoraCore core = core();
        List<String> ids = new java.util.ArrayList<>(List.of("zoom", "lumora"));
        core.addons().forEach(a -> ids.add(a.id()));
        Path clients = Path.of("..", "client");
        List<Path> files;
        try (var walk = Files.walk(clients)) {
            files = walk.filter(p -> p.toString().replace('\\', '/').endsWith("assets/lumora/lang/de_de.json")
                    && p.toString().replace('\\', '/').contains("/src/main/")).toList();
        }
        assertTrue(files.size() >= 16, "one per Minecraft version: " + files);
        com.google.gson.reflect.TypeToken<Map<String, String>> type = new com.google.gson.reflect.TypeToken<>() { };
        for (Path de : files) {
            Map<String, String> german = new com.google.gson.Gson().fromJson(Files.readString(de), type.getType());
            Map<String, String> english = new com.google.gson.Gson().fromJson(Files.readString(de.resolveSibling("en_us.json")),
                    type.getType());
            for (String id : ids) {
                String key = "lumora.module." + id;
                assertTrue(german.containsKey(key) && english.containsKey(key), de + " misses " + key);
                assertEquals(english.get(key), german.get(key), "English name in German too: " + key);
                assertTrue(german.containsKey(key + ".description") && english.containsKey(key + ".description"),
                        de + " misses " + key + ".description");
            }
            // widget names: English in both languages
            for (Map.Entry<String, String> e : english.entrySet()) {
                String k = e.getKey();
                if (k.matches("lumora\\.hud\\.(fps|cps|coords|keystrokes|ping|clock|speed|server|potions|helditem|items|compass|memory|day|packs|combo|togglesprint|blockinfo)")
                        || k.matches("lumora-(statusbars|armor)\\.widget\\.[a-z_]+")) {
                    assertEquals(e.getValue(), german.get(k), de + ": " + k);
                }
            }
            assertFalse(german.containsKey("lumora.hud.armor"), "old armor widget is gone: " + de);
        }
    }

    @Test
    void modulePageShowsBuiltInModulesAsCards() {
        LumoraCore core = core();
        HubView view = new HubView(core, new FakeHost());
        List<HubView.Card> cards = view.cards();
        assertTrue(cards.stream().anyMatch(c -> c.name().equals("Zoom")));
        assertTrue(cards.stream().anyMatch(c -> c.id().equals("addon:lumora-crosshair")));
        // the info widgets addon is only a container: its widgets have cards, the addon itself has none
        assertFalse(cards.stream().anyMatch(c -> c.id().equals("addon:lumora-info")));
        HubView.select(0);
        FakeGraphics g = new FakeGraphics();
        view.render(g, 854, 480, 0, 0);
        // the cards are sorted by name: Zoom is far down (below the visible part), Crosshair near the top
        assertTrue(g.texts.contains("Crosshair"), String.valueOf(g.texts));
        assertTrue(g.texts.stream().anyMatch(t -> t.endsWith(" modules")));
    }

    @Test
    void buttonDesignAndListsAreOnTheThemesPageNotModuleCards() {
        LumoraCore core = core();
        FakeHost host = new FakeHost();
        HubView view = new HubView(core, host);
        List<HubView.Card> cards = view.cards();
        assertFalse(cards.stream().anyMatch(c -> c.id().equals("addon:lumora-buttons")), "Button-Design only under Themes");
        assertFalse(cards.stream().anyMatch(c -> c.id().equals("addon:lumora-browser")), "server and world list only under Themes");
        assertTrue(cards.stream().anyMatch(c -> c.id().equals("addon:lumora-connection")), "Verbindung stays a module");
        assertTrue(cards.stream().anyMatch(c -> c.id().equals("addon:lumora-attackindicator")));
        // the Themes page switches the server list of the module
        HubView.select(1);
        FakeGraphics g = new FakeGraphics();
        view.render(g, 854, 480, 0, 0);
        String label = g.texts.contains("Lumora-Serverliste") ? "Lumora-Serverliste" : "Lumora server list";
        assertTrue(g.texts.contains(label), g.texts.toString());
        dev.lumora.api.config.BooleanSetting multiplayer = (dev.lumora.api.config.BooleanSetting) core.addonManager()
                .record("lumora-browser").orElseThrow().configuration().settings().get("multiplayer").orElseThrow();
        boolean before = multiplayer.enabled() && core.addon("lumora-browser").orElseThrow().wanted();
        for (int i = 0; i < 30; i++) { // the rows sit at the bottom of the page: scroll down
            view.mouseScrolled(427, 300, -5);
            view.render(new FakeGraphics(), 854, 480, 427, 300);
        }
        boolean clicked = false;
        for (int y = 40; y < 480 && !clicked; y += 3) {
            HubView.select(1);
            view.render(new FakeGraphics(), 854, 480, 600, y);
            view.mouseClicked(600, y, 0);
            clicked = (multiplayer.enabled() && core.addon("lumora-browser").orElseThrow().wanted()) != before;
        }
        assertTrue(clicked, "a click on the row switches the Lumora server list");
        core.stopping(); // waits for the settings to be written before the temp folder is removed
    }

    @Test
    void widgetDesignIsOnTheThemesPageNotAModuleCard() {
        LumoraCore core = core();
        FakeHost host = new FakeHost();
        HubView view = new HubView(core, host);
        assertFalse(view.cards().stream().anyMatch(c -> c.id().equals("addon:lumora-widgetdesign")), "no module card");
        HubView.select(1);
        boolean found = false;
        for (int i = 0; i < 40 && !found; i++) {
            FakeGraphics g = new FakeGraphics();
            view.render(g, 854, 480, 427, 300);
            found = g.texts.contains("Ein Design für alle Widgets") || g.texts.contains("One design for all widgets");
            if (!found) {
                view.mouseScrolled(427, 300, -2);
            }
        }
        assertTrue(found, "Themes › Widgets");
        for (int i = 0; i < 30; i++) { // the section sits near the bottom of the page: scroll down
            view.mouseScrolled(427, 300, -5);
            view.render(new FakeGraphics(), 854, 480, 427, 300);
        }
        // the row below the switch opens the settings of the design
        for (int y = 40; y < 480 && host.openedTitle == null; y += 3) {
            HubView.select(1);
            view.render(new FakeGraphics(), 854, 480, 600, y);
            view.mouseClicked(600, y, 0);
        }
        assertEquals("Widget Design", host.openedTitle);
        core.stopping();
    }

    @Test
    void sidebarHasTheSectionsAddonsFriendsCosmeticsEmotes() {
        LumoraCore core = core();
        FakeHost host = new FakeHost();
        HubView view = new HubView(core, host);
        HubView.select(0);
        FakeGraphics g = new FakeGraphics();
        view.render(g, 854, 480, 0, 0);
        for (String s : List.of("Addons", "Cosmetics", "Emotes")) {
            assertTrue(g.texts.contains(s), s + " in " + g.texts);
        }
        assertTrue(g.texts.contains("Friends") || g.texts.contains("Freunde"));
        assertTrue(g.texts.contains("Themes") && g.texts.contains("System"), "general section stays");
        // the categories are tabs of the Addons page now
        assertTrue(g.texts.stream().anyMatch(t -> t.startsWith("All") || t.startsWith("Alle")));
        // a click on "Friends" opens the friends list
        for (int y = 20; y < 200 && host.friendsOpened == 0; y += 2) {
            for (int x = 0; x < 260 && host.friendsOpened == 0; x += 8) {
                view.render(new FakeGraphics(), 854, 480, x, y);
                view.mouseClicked(x, y, 0);
            }
        }
        assertEquals(1, host.friendsOpened, "friends opened from the sidebar");
        core.stopping();
    }

    @Test
    void theHeartMarksAFavoriteThatComesFirst() {
        LumoraCore core = core();
        HubView view = new HubView(core, new FakeHost());
        assertTrue(view.favorites().isEmpty());
        view.favorites().toggle("addon:lumora-crosshair");
        List<HubView.Card> cards = view.cards();
        assertEquals("addon:lumora-crosshair", cards.get(0).id(), "favorites first");
        assertEquals(1, HubView.filter(cards, HubView.FAVORITES, "", view.favorites().all()).size());
        HubView.select(0);
        FakeGraphics g = new FakeGraphics();
        view.render(g, 854, 480, 0, 0);
        assertTrue(g.texts.stream().anyMatch(t -> t.startsWith("Favorites") || t.startsWith("Favoriten")), "own tab on the Addons page");
        // a click on the heart of the first card (top left) takes the favorite away again
        boolean clicked = false;
        for (int y = 40; y < 320 && !clicked; y++) {
            for (int x = 150; x < 600 && !clicked; x++) {
                HubView.select(0); // a click on a tab (category, library) must not leave the cards
                view.render(new FakeGraphics(), 854, 480, x, y);
                view.mouseClicked(x, y, 0);
                clicked = view.favorites().isEmpty();
            }
        }
        assertTrue(clicked, "the heart toggles the favorite");
        core.stopping();
    }

    @Test
    void theAddonsPageListsTheLibraryAndInstalls() throws Exception {
        FakePlatform platform = new FakePlatform(dir);
        platform.addons = dir.resolve("LumoraClient").resolve("instances").resolve("26.3").resolve("addons");
        Path library = dir.resolve("LumoraClient").resolve("addons");
        dev.lumora.core.addon.AddonLibraryTest.jar(library, "voice-1.0.jar", "voice", "1.0.0", "*");
        LumoraCore core = new LumoraCore(platform);
        core.loadAddons(Extras.candidates(platform));
        HubView view = new HubView(core, new FakeHost());
        HubView.select(5);
        FakeGraphics g = new FakeGraphics();
        view.render(g, 854, 480, 0, 0);
        assertTrue(g.texts.contains("§lAddon library") || g.texts.contains("§lAddon-Bibliothek"), "page title");
        assertTrue(g.texts.contains("Library") || g.texts.contains("Bibliothek"), "reached through the tab of the Addons page");
        assertTrue(g.texts.stream().anyMatch(t -> t.contains("voice name")), g.texts.toString());
        String install = g.texts.contains("Installieren") ? "Installieren" : "Install";
        assertTrue(g.texts.contains(install));
        boolean installed = false;
        for (int y = 60; y < 300 && !installed; y += 2) {
            for (int x = 200; x < 850 && !installed; x += 4) {
                HubView.select(5);
                view.render(new FakeGraphics(), 854, 480, x, y);
                view.mouseClicked(x, y, 0);
                installed = Files.isRegularFile(platform.addons.resolve("voice-1.0.jar"));
            }
        }
        assertTrue(installed, "the install button copies the jar into the game's addon folder");
        core.stopping();
    }

    /** Moves the mouse over the page until a text containing one of {@code wanted} is drawn. */
    private static boolean hoverFinds(HubView view, int page, String... wanted) {
        for (int y = 40; y < 440; y += 9) {
            for (int x = 140; x < 840; x += 14) {
                HubView.select(page);
                FakeGraphics g = new FakeGraphics();
                view.render(g, 854, 480, x, y);
                for (String w : wanted) {
                    if (g.texts.stream().anyMatch(t -> t.contains(w))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Test
    void anAddonForOtherVersionsIsLockedAndTheHoverWindowSaysWhy() {
        FakePlatform platform = new FakePlatform(dir);
        platform.mc = "26.2";
        LumoraCore core = new LumoraCore(platform);
        dev.lumora.api.addon.AddonDescriptor glint = dev.lumora.core.addon.VersionSupportTest.addon("1.3.0",
                List.of("SomeUser"), "1.21.4", "1.21.11");
        List<dev.lumora.core.addon.AddonCandidate> candidates = new java.util.ArrayList<>(Extras.candidates(platform));
        candidates.add(dev.lumora.core.addon.AddonCandidate.of(glint, () -> context -> { }));
        core.loadAddons(candidates);
        HubView view = new HubView(core, new FakeHost());
        view.tipDelay = 0;
        HubView.Card card = view.cards().stream().filter(c -> c.id().equals("addon:glint")).findFirst().orElseThrow();
        assertTrue(card.unavailable() != null, "locked");
        assertTrue(card.unavailable().get(1).contains("1.21.11"), card.unavailable().toString());
        assertTrue(card.unavailable().get(2).startsWith("§7") && card.unavailable().get(2).contains("SomeUser"),
                "note: made by someone else");
        assertEquals(null, card.settings(), "no settings for an addon that does not run");
        // the heart puts it first, so it is on screen
        view.favorites().toggle("addon:glint");
        assertTrue(hoverFinds(view, 0, "zu neu", "too new"), "hover window with the reason");
        card.toggle().run();
        core.stopping();
    }

    @Test
    void aLibraryAddonForAnotherVersionExplainsItself() throws Exception {
        FakePlatform platform = new FakePlatform(dir);
        platform.mc = "1.8.9";
        platform.addons = dir.resolve("LumoraClient").resolve("instances").resolve("1.8.9").resolve("addons");
        Path library = dir.resolve("LumoraClient").resolve("addons");
        dev.lumora.core.addon.AddonLibraryTest.jar(library, "new-1.0.jar", "newonly", "1.0.0", "26.3");
        LumoraCore core = new LumoraCore(platform);
        core.loadAddons(Extras.candidates(platform));
        HubView view = new HubView(core, new FakeHost());
        view.tipDelay = 0;
        HubView.select(5);
        FakeGraphics g = new FakeGraphics();
        view.render(g, 854, 480, 0, 0);
        assertTrue(g.texts.stream().anyMatch(t -> t.endsWith("1.8.9") && (t.startsWith("Nicht für") || t.startsWith("Not for"))),
                g.texts.toString());
        assertTrue(hoverFinds(view, 5, "zu alt", "too old"), "hover window: Minecraft 1.8.9 is too old");
        core.stopping();
    }

    @Test
    void fontsAreShownLockedWhereTheVersionHasNone() {
        LumoraCore core = core();
        FakeHost host = new FakeHost();
        host.fonts = false;
        HubView view = new HubView(core, host);
        view.tipDelay = 0;
        HubView.select(1);
        FakeGraphics g = new FakeGraphics();
        view.render(g, 854, 480, 0, 0);
        assertTrue(g.texts.contains("Lumora-Schriften") || g.texts.contains("Lumora fonts"), g.texts.toString());
        assertTrue(hoverFinds(view, 1, "1.13"), "hover window: fonts need 1.13");
        core.stopping();
    }

    @Test
    void categoriesStartWithAllAndEndWithAddons() {
        List<HubView.Card> cards = List.of(
                card("a", "addons"), card("b", "world"), card("c", "player"), card("d", "custom"), card("e", "general"));
        assertEquals(List.of("all", "general", "player", "world", "custom", "addons"), HubView.categories(cards));
    }

    @Test
    void searchFiltersByNameAndDescriptionWithinTheCategory() {
        List<HubView.Card> cards = List.of(card("FPS", "general"), card("Kompass", "world"), card("Ping", "server"));
        assertEquals(1, HubView.filter(cards, "all", "fp").size());
        assertEquals(3, HubView.filter(cards, "all", "").size());
        assertEquals(0, HubView.filter(cards, "server", "kompass").size());
        assertEquals(1, HubView.filter(cards, "world", "KOMP").size());
        assertEquals(3, HubView.filter(cards, "all", "description").size());
    }

    @Test
    void vanillaThemeSwitchesLumoraMenusOffAndBack() {
        LumoraCore core = core();
        FakeHost host = new FakeHost();
        HubView view = new HubView(core, host);
        view.applyTheme(LumoraTheme.VANILLA);
        assertEquals("vanilla", host.options.get("theme"));
        assertEquals(false, host.options.get("customMainMenu"));
        assertEquals(false, host.options.get("lumoraFont"));
        assertEquals("off", host.options.get("menuShaders"));
        assertFalse(core.addon("lumora-browser").orElseThrow().wanted());
        view.applyTheme(LumoraTheme.LUMORA);
        assertEquals("lumora", host.options.get("theme"));
        assertEquals(true, host.options.get("customLoadingScreen"));
        assertEquals("auto", host.options.get("menuShaders"));
        assertTrue(core.addon("lumora-browser").orElseThrow().wanted());
    }

    @Test
    void accentColoursAndMixing() {
        assertEquals(0xFF8B5CF6, LumoraTheme.accent());
        assertEquals(0xFFA27BFA, LumoraTheme.accentHover());
        LumoraTheme.setAccent("blue");
        assertEquals(0xFF3B82F6, LumoraTheme.accent());
        assertEquals(0x803B82F6, LumoraTheme.recolor(0x808B5CF6));
        LumoraTheme.setAccent("unknown");
        assertEquals(LumoraTheme.DEFAULT, LumoraTheme.current());
        assertEquals(0xFF808080, LumoraTheme.mix(0xFF000000, 0xFFFFFFFF, 0.5f));
        assertEquals(0x40123456, LumoraTheme.alpha(0xFF123456, 0x40));
    }

    @Test
    void newProfileIsCreatedFromTheSidebarButton() {
        LumoraCore core = core();
        HubView view = new HubView(core, new FakeHost());
        HubView.select(0);
        FakeGraphics g = new FakeGraphics();
        view.render(g, 854, 480, 0, 0);
        int before = core.hudEditor().profiles().size();
        // the button sits at the bottom of the sidebar, above "General"
        boolean clicked = false;
        for (int y = 300; y < 470 && !clicked; y += 2) {
            if (view.mouseClicked(80, y, 0) && core.hudEditor().profiles().size() > before) {
                clicked = true;
            }
            view.render(g, 854, 480, 0, 0);
        }
        assertTrue(clicked);
        assertEquals("custom-1", core.hudEditor().activeProfile());
    }

    @Test
    void fontChipsSwitchTheFont() {
        LumoraCore core = core();
        FakeHost host = new FakeHost();
        HubView view = new HubView(core, host);
        HubView.select(1);
        boolean outfit = false;
        for (int y = 60; y < 470 && !outfit; y += 3) {
            for (int x = 200; x < 840 && !outfit; x += 5) {
                HubView.select(1); // a click may have opened another page
                view.render(new FakeGraphics(), 854, 480, x, y);
                view.mouseClicked(x, y, 0);
                outfit = "outfit".equals(host.options.get("font")) && Boolean.TRUE.equals(host.options.get("lumoraFont"));
                if (LumoraTheme.VANILLA.equals(host.options.get("theme"))) {
                    view.applyTheme(LumoraTheme.LUMORA); // clicked the Vanilla card: back to Lumora
                }
                LumoraTheme.setAccent("purple");
            }
        }
        assertTrue(outfit, "the Outfit chip selects Outfit");
    }

    private static HubView.Card card(String name, String category) {
        return new HubView.Card(name, name, "description", category, "addon", true, null, null, null, null, null);
    }
}
