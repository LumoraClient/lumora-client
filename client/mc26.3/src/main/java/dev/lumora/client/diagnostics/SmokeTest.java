package dev.lumora.client.diagnostics;

import dev.lumora.client.LumoraClient;
import dev.lumora.client.anim.SwingAnimation;
import dev.lumora.client.gui.LumoraHubScreen;
import dev.lumora.client.gui.LumoraFont;
import dev.lumora.client.gui.SettingsScreen;
import dev.lumora.core.browser.WorldsCheck;
import dev.lumora.core.cosmetics.CosmeticsCheck;
import net.minecraft.network.chat.Component;
import dev.lumora.client.hud.HudEditorScreen;
import dev.lumora.client.zoom.LumoraZoom;
import dev.lumora.client.gui.LumoraTitleScreen;
import dev.lumora.client.perf.FrameStats;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Automated start check, active only when the launcher passes -Dlumora.smokeTest=&lt;report file&gt;.
 * Once the main menu is shown it records 5 seconds of frame times, then opens a series of menus (Lumora hub,
 * options, world selection, multiplayer) and captures a screenshot of each (F2 path, saved in screenshots/),
 * then joins the demo world (one screenshot per swing animation, pause menu, hub from the pause menu),
 * writes a JSON report and closes the game normally.
 */
public final class SmokeTest {
    private static final Logger LOG = LoggerFactory.getLogger("Lumora");
    private static final int SETTLE_TICKS = 40;
    private static final int SCREEN_TICKS = 20;

    private record Shot(String name, Function<Screen, Screen> open, int delay) {
        Shot(String name, Function<Screen, Screen> open) {
            this(name, open, SCREEN_TICKS);
        }
    }

    private enum Phase { WAIT_MENU, RECORDING, SHOTS, WORLD_LOAD, IN_WORLD, DONE }

    private static final String TEST_WORLD = "Lumora_SmokeTest";
    /** Max. wait for the demo world (generation included) before the in-world part is skipped. */
    private static final int WORLD_TIMEOUT_TICKS = 20 * 180;
    private static final int WORLD_SETTLE_TICKS = 100;

    private String worldResult = "not run";
    /** Performance comparison instead of the menu screenshots and the world steps ({@code -Dlumora.perfBench=true}). */
    private PerfBench perfBench;
    /** The same for particles, weather, block entities and players ({@code -Dlumora.perfBench=render}). */
    private RenderBenchHost renderBench;
    private int worldStep;
    /** The cosmetics check runs ({@link CosmeticsSmoke}). */
    private boolean cosmetics;
    /** Only {@link WorldsSmoke} runs, from the main menu on. */
    private boolean worldsOnly;
    /** Lumora's world loading screen was captured once. */
    private boolean loadingShot;
    private String savedSwing;
    private int zoomPhase;
    private int inventoryTicks;
    private Boolean labyVoiceBefore;
    private dev.lumora.core.RegistrationTracker nameTagPreview;
    private dev.lumora.api.Registration badgePreview;
    private final List<String> extraProblems = new ArrayList<>();
    /** Pitch of the player before the light overlay step looks at the ground. */
    private float lightPitch;

    /**
     * Three client-side preview players in front of the camera (idle, speaking, muted) for the name tag icons;
     * returns their UUIDs with the state index. Only in the throwaway smoke world.
     */
    private static Map<java.util.UUID, Integer> addPreviewPlayers(Minecraft mc) {
        var self = mc.player;
        var forward = self.getViewVector(1).multiply(1, 0, 1).normalize();
        var right = forward.cross(new net.minecraft.world.phys.Vec3(0, 1, 0)).normalize();
        String[] names = {"Bereit", "Spricht", "Stumm"};
        Map<java.util.UUID, Integer> states = new java.util.HashMap<>();
        for (int i = 0; i < names.length; i++) {
            var id = java.util.UUID.nameUUIDFromBytes(("lumora-nametag-preview-" + i).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var remote = new net.minecraft.client.player.RemotePlayer(mc.level, new com.mojang.authlib.GameProfile(id, names[i]));
            remote.setId(0x6F000001 + i);
            var at = self.position().add(forward.scale(4.5)).add(right.scale((i - 1) * 2.2));
            remote.setPos(at.x, at.y, at.z);
            remote.setYRot(self.getYRot() + 180);
            mc.level.addEntity(remote);
            // diamond armor for Hidden Armor; the second one was "just hit"
            remote.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_HELMET));
            remote.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_CHESTPLATE));
            remote.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_LEGGINGS));
            remote.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_BOOTS));
            if (i == 1) {
                remote.hurtTime = 10;
            }
            states.put(id, i);
        }
        return states;
    }

    private final Path report;
    private Phase phase = Phase.WAIT_MENU;
    private int ticks;
    private FrameStats.Summary summary;
    private String menuName = "?";
    private Screen mainMenu;
    private final List<String> screenshots = new ArrayList<>();
    private final Deque<Shot> pending = new ArrayDeque<>();
    private Shot current;

    private SmokeTest(Path report) {
        this.report = report;
    }

    public static SmokeTest fromSystemProperty() {
        String p = System.getProperty("lumora.smokeTest");
        return p == null || p.isBlank() ? null : new SmokeTest(Path.of(p));
    }

    private static boolean isMainMenu(Minecraft mc) {
        return mc.gui.screen() instanceof TitleScreen || mc.gui.screen() instanceof LumoraTitleScreen;
    }

    public void tick(Minecraft mc) {
        ticks++;
        if (worldsOnly) {
            if (phase != Phase.DONE && WorldsSmoke.step(mc, extraProblems, name -> screenshot(mc, name))) {
                worldResult = "PASSED: worlds only";
                phase = Phase.DONE;
                finish(mc);
            }
            return;
        }
        switch (phase) {
            case WAIT_MENU -> {
                if (!isMainMenu(mc)) {
                    ticks = 0;
                } else if (ticks >= SETTLE_TICKS) {
                    menuName = mc.gui.screen().getClass().getSimpleName();
                    mainMenu = mc.gui.screen();
                    ApiSmoke.logLoaded();
                    LOG.info("Smoke test: main menu reached ({}), recording frame times", menuName);
                    if (Boolean.getBoolean("lumora.smokeTest.crash")) {
                        // launcher crash test (--smoke-test --crash-test): let Minecraft write a real crash report
                        throw new IllegalStateException("Lumora smoke test: intentional crash");
                    }
                    FrameStats.INSTANCE.start(5);
                    phase = Phase.RECORDING;
                }
            }
            case RECORDING -> {
                if (FrameStats.INSTANCE.isFinished()) {
                    summary = FrameStats.INSTANCE.finish();
                    if ("startup".equals(System.getProperty("lumora.perfBench"))) {
                        // startup comparison only: the main menu was reached, done
                        worldResult = "skipped: startup measurement";
                        phase = Phase.DONE;
                        finish(mc);
                        return;
                    }
                    boolean render = "render".equals(System.getProperty("lumora.perfBench"));
                    if (render || Boolean.getBoolean("lumora.perfBench")) {
                        // only the performance comparison: straight into the world
                        String prefix = report.getFileName().toString().replace(".json", "");
                        if (render) {
                            renderBench = new RenderBenchHost(mc, prefix);
                        } else {
                            perfBench = new PerfBench(prefix);
                        }
                        phase = Phase.SHOTS;
                        ticks = 0;
                        return;
                    }
                    checkAddonViewInput(mc);
                    pending.add(new Shot("menu", parent -> null));
                    pending.add(new Shot("hub", LumoraHubScreen::create));
                    pending.add(new Shot("options", parent -> new OptionsScreen(parent, mc.options)));
                    pending.add(new Shot("worlds", SelectWorldScreen::new));
                    pending.add(new Shot("multiplayer", JoinMultiplayerScreen::new, 100));
                    // another account and back (version-specific), then the menu of the account card
                    pending.add(new Shot("account", parent -> {
                        dev.lumora.core.browser.BrowserModule.smoke("account");
                        return null;
                    }, 160));
                    pending.add(new Shot("account-menu", parent -> {
                        String problem = dev.lumora.core.browser.BrowserModule.smokeAccountResult();
                        LOG.info("Smoke test: switching the account {}", problem == null ? "works" : problem);
                        if (problem != null) {
                            extraProblems.add(problem);
                        }
                        dev.lumora.core.browser.BrowserModule.smoke("account-menu");
                        return new JoinMultiplayerScreen(parent);
                    }, 60));
                    // version-specific actions of the Lumora lists: vanilla screen once, create world, join (local test server or refused)
                    pending.add(new Shot("browser-classic", parent -> {
                        dev.lumora.core.browser.BrowserModule.smoke("classic");
                        return null;
                    }));
                    pending.add(new Shot("browser-create", parent -> {
                        dev.lumora.core.browser.BrowserModule.smoke("create");
                        return null;
                    }));
                    // Lumora connection screens: the connecting view while the test server that accepts and never answers (.t/SilentMc on 25602)
                    pending.add(new Shot("connecting", parent -> {
                        dev.lumora.core.browser.BrowserModule.smoke("join:127.0.0.1:25602");
                        return null;
                    }, 40));
                    pending.add(new Shot("browser-join", parent -> {
                        dev.lumora.core.connection.ConnectionTracker.get().cancelActive();
                        dev.lumora.core.browser.BrowserModule.smoke("join:127.0.0.1:25601");
                        return null;
                    }, 100));
                    pending.add(new Shot("connection-check", parent -> {
                        dev.lumora.core.connection.ConnectionTracker t = dev.lumora.core.connection.ConnectionTracker.get();
                        LOG.info("Smoke test: connection tracking last={} screens={}", t == null || t.last() == null ? "none"
                                : t.last().kind() + "@" + t.last().lastPhase(), dev.lumora.core.connection.ConnectionModule.enabled());
                        return null;
                    }, 1));
                    // about 100 ms into the cross-fade from the main menu to the options
                    pending.add(new Shot("transition", parent -> new OptionsScreen(parent, mc.options), 2));
                    pending.add(new Shot("hub-modules", parent -> LumoraHubScreen.withTab(parent, 0)));
                    pending.add(new Shot("hub-themes", parent -> LumoraHubScreen.withTab(parent, 1)));
                    pending.add(new Shot("hub-addons", parent -> LumoraHubScreen.withTab(parent, 5)));
                    pending.add(new Shot("hub-store", parent -> LumoraHubScreen.withTab(parent, 6)));
                    pending.add(new Shot("hud-editor", HudEditorScreen::new));
                    // Lumora API: move a widget with the editor logic (saved; the next run logs it as loaded), its
                    // generated settings screen and the addon list
                    pending.add(new Shot("hud-editor-move", HudEditorScreen::new, 30));
                    // HUD editor while dragging: anchor zones, grid, snap lines, position
                    pending.add(new Shot("hud-editor-drag", HudEditorScreen::new, 30));
                    // HUD editor like LabyMod's: a widget held over the bin in the middle, dropped (out of the HUD), added again
                    pending.add(new Shot("hud-editor-trash", HudEditorScreen::new, 30));
                    pending.add(new Shot("widget-settings", parent -> ApiSmoke.core().widgetRegistry().entry(ApiSmoke.testWidget())
                            .map(e -> (Screen) SettingsScreen.create(parent, Component.translatable(e.widget().nameKey()), e.widget().settings(), List.of(), null))
                            .orElse(null)));
                    pending.add(new Shot("hub-profiles", parent -> LumoraHubScreen.withTab(parent, 3)));
                    // screenshot manager with the smoke test's own screenshots: thumbnails need a few frames to decode
                    pending.add(new Shot("screenshot-manager", parent -> {
                        dev.lumora.core.hub.ScreenshotView.open(dev.lumora.client.api.LumoraRuntime.core());
                        return null;
                    }, 60));
                    // the albums tab: own albums with "New album", automatic albums by server, player and account
                    pending.add(new Shot("screenshot-albums", parent -> {
                        dev.lumora.core.hub.ScreenshotView.openAlbums(dev.lumora.client.api.LumoraRuntime.core());
                        return null;
                    }, 60));
                    // setting kinds of Lumora API 1.3 on the attack indicator page: sections, button row, drop-down,
                    // check boxes, rainbow colors; then the drop-down list and the color picker open
                    for (String popup : new String[]{"", "position", "color"}) {
                        pending.add(new Shot("settings-attack" + (popup.isEmpty() ? "" : "-" + popup), parent -> ApiSmoke.core().addonManager()
                                .record("lumora-attackindicator").filter(r -> r.configuration() != null)
                                .map(r -> {
                                    if (!popup.isEmpty()) {
                                        dev.lumora.core.hub.SettingsView.openPopupInNextView(popup);
                                    }
                                    return (Screen) SettingsScreen.create(parent, "Angriffsanzeige", "", r.configuration().settings(), List.of(), null, false);
                                })
                                .orElse(null)));
                    }

                    // crosshair editor above the crosshair settings, once per mode
                    for (String mode : new String[]{"shape", "preset", "custom"}) {
                        pending.add(new Shot("crosshair-" + mode, parent -> ApiSmoke.core().addonManager().record("lumora-crosshair")
                                .filter(r -> r.configuration() != null)
                                .map(r -> {
                                    r.configuration().settings().get("mode").ifPresent(s -> s.decode(mode));
                                    return (Screen) SettingsScreen.create(parent, Component.translatable("Fadenkreuz"), r.configuration().settings(), List.of(), null);
                                })
                                .orElse(null)));
                    }
                    if (ApiSmoke.voiceLoaded()) {
                        // LumoraVoice menus through the Lumora screen API (Lumora API 1.1)
                        pending.add(new Shot("voice-settings", parent -> {
                            ApiSmoke.openVoiceSettings(0);
                            return null;
                        }));
                        pending.add(new Shot("voice-microphone", parent -> {
                            ApiSmoke.openVoiceSettings(1);
                            return null;
                        }));
                    }
                    if (System.getProperty("lumora.social.server") != null) {
                        // Lumora Social against the test server: friend request (the bots accept and add to their group),
                        // group chat, a message the server has to confirm
                        pending.add(new Shot("social", parent -> {
                            dev.lumora.core.social.SocialSmoke.begin(ApiSmoke.core().social());
                            return dev.lumora.client.gui.SocialScreen.create(parent);
                        }, 240));
                        pending.add(new Shot("social-sent", parent -> {
                            // first: the view takes the conversation when it is made
                            dev.lumora.core.social.SocialSmoke.send(ApiSmoke.core().social(), Diagnostics.profile());
                            return dev.lumora.client.gui.SocialScreen.create(parent);
                        }, 140));
                    }
                    // Lumora loading screen: a resource reload shows it over the menu
                    pending.add(new Shot("loading", parent -> {
                        mc.reloadResourcePacks();
                        return null;
                    }, 6));
                    pending.add(new Shot("loading-done", parent -> null, 120));
                    // Lumora font (Inter) on, screenshot, and off again
                    pending.add(new Shot("font", parent -> {
                        LumoraFont.apply(mc, true);
                        return null;
                    }, 160));
                    pending.add(new Shot("font-off", parent -> {
                        LumoraFont.apply(mc, false);
                        return null;
                    }, 160));
                    if (CosmeticsCheck.ONLY) {
                        pending.clear();
                    }
                    if (WorldsCheck.ONLY) {
                        worldsOnly = true;
                        return;
                    }
                    phase = Phase.SHOTS;
                    ticks = 0;
                }
            }
            case SHOTS -> {
                if (current == null) {
                    if (pending.isEmpty()) {
                        startWorld(mc);
                        return;
                    }
                    if (ticks < 10) {
                        return; // let the fade back to the main menu finish
                    }
                    current = pending.poll();
                    Screen next = current.open().apply(mainMenu);
                    if (next != null) {
                        mc.gui.setScreen(next);
                    }
                    ticks = 0;
                } else if (ticks == current.delay() - 10 && current.name().equals("hud-editor-move")
                        && mc.gui.screen() instanceof HudEditorScreen editor) {
                    ApiSmoke.moveInEditor(editor.model());
                } else if (ticks == current.delay() - 10 && current.name().equals("hud-editor-drag")
                        && mc.gui.screen() instanceof HudEditorScreen editor) {
                    ApiSmoke.dragInEditor(editor.model(), mc.gui.screen().width, mc.gui.screen().height);
                } else if (ticks == current.delay() - 10 && current.name().equals("hud-editor-trash")
                        && mc.gui.screen() instanceof HudEditorScreen editor) {
                    ApiSmoke.trashInEditor(editor.model(), mc.gui.screen().width, mc.gui.screen().height);
                } else if (ticks >= current.delay()) {
                    if ((current.name().equals("multiplayer") || current.name().equals("worlds"))
                            && dev.lumora.core.browser.BrowserModule.enabled() && !dev.lumora.client.gui.AddonViewScreen.isShowing()) {
                        extraProblems.add(current.name() + ": Lumora list did not replace the vanilla screen");
                    }
                    if (current.name().equals("multiplayer")) {
                        LOG.info("Smoke test: Lumora list showing={}, SDL text input on={}", dev.lumora.client.gui.AddonViewScreen.isShowing(), textInputOn(mc));
                    }
                    if (current.name().equals("multiplayer") && dev.lumora.client.gui.AddonViewScreen.isShowing() && !textInputOn(mc)) {
                        extraProblems.add("multiplayer: SDL text input is off, typing in Lumora fields would not work");
                    }
                    if (current.name().startsWith("voice-") && !dev.lumora.client.gui.AddonViewScreen.isShowing()) {
                        extraProblems.add(current.name() + ": LumoraVoice menu did not open");
                    }
                    screenshot(mc, current.name());
                    if (current.name().equals("hud-editor-trash") && mc.gui.screen() instanceof HudEditorScreen editor) {
                        ApiSmoke.trashCheck(editor.model(), extraProblems);
                    }
                    current = null;
                    mc.gui.setScreen(mainMenu);
                    ticks = 0;
                }
            }
            case WORLD_LOAD -> {
                if (!loadingShot && dev.lumora.client.gui.AddonViewScreen.isShowing()) {
                    // Lumora's loading screen for the world (shown instead of Minecraft's loading screens)
                    loadingShot = true;
                    LOG.info("Smoke test: Lumora world loading screen shown");
                    screenshot(mc, "world-loading");
                }
                if (mc.level == null || mc.player == null) {
                    if (ticks % 200 == 0) {
                        LOG.info("Smoke test: waiting for the world, screen {}", mc.gui.screen() == null ? "-" : mc.gui.screen().getClass().getSimpleName());
                    }
                    if (ticks > WORLD_TIMEOUT_TICKS) {
                        worldResult = "skipped: demo world did not load within " + WORLD_TIMEOUT_TICKS / 20 + " s";
                        LOG.warn("Smoke test: {}", worldResult);
                        phase = Phase.DONE;
                        finish(mc);
                    }
                    return;
                }
                if (ticks < WORLD_SETTLE_TICKS) {
                    return;
                }
                LOG.info("Smoke test: demo world loaded, checking swing animations and pause menu");
                // the test window may be in the background: do not let Minecraft pause the game on its own
                mc.options.pauseOnLostFocus = false;
                mc.gui.setScreen(null); // closes the demo intro
                giveSword(mc);
                savedSwing = LumoraClient.config().swingAnimation;
                phase = Phase.IN_WORLD;
                ticks = 0;
                worldStep = 0;
                if (CosmeticsCheck.ONLY) {
                    startCosmetics(mc);
                }
            }
            case IN_WORLD -> {
                if (renderBench != null) {
                    renderBench.tick();
                    if (renderBench.done()) {
                        worldResult = "PERF: " + renderBench.bench().results();
                        extraProblems.addAll(renderBench.bench().problems());
                        phase = Phase.DONE;
                        finish(mc);
                    }
                } else if (perfBench == null) {
                    inWorld(mc);
                } else {
                    perfBench.tick(mc);
                    if (perfBench.done()) {
                        worldResult = "PERF: " + perfBench.results();
                        extraProblems.addAll(perfBench.problems());
                        phase = Phase.DONE;
                        finish(mc);
                    }
                }
            }
            case DONE -> { }
        }
    }

    /**
     * Minecraft 26.3 reports SDL mouse buttons and scancodes. Addon menus must still get the Lumora API values
     * (left button 0, GLFW key codes) and Escape must close them: sends real input events to an addon view.
     */
    private void checkAddonViewInput(Minecraft mc) {
        int[] seen = {-9, -9};
        dev.lumora.api.screen.AddonView probe = new dev.lumora.api.screen.AddonView() {
            @Override public void render(dev.lumora.api.render.HudGraphics g, int w, int h, int mx, int my) { }
            @Override public boolean mouseClicked(double x, double y, int button) { seen[0] = button; return true; }
            @Override public boolean keyPressed(int key, boolean ctrl, boolean shift) { seen[1] = key; return true; }
        };
        Screen before = mc.gui.screen();
        dev.lumora.client.gui.AddonViewScreen.show(probe);
        Screen shown = mc.gui.screen();
        shown.mouseClicked(new net.minecraft.client.input.MouseButtonEvent(10, 10,
                new net.minecraft.client.input.MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0)), false);
        shown.keyPressed(new net.minecraft.client.input.KeyEvent(com.mojang.blaze3d.platform.InputConstants.KEY_A, 0, 0));
        shown.keyPressed(new net.minecraft.client.input.KeyEvent(com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE, 0, 0));
        boolean closed = mc.gui.screen() == before;
        LOG.info("LUMORA_ADDON_INPUT button={} key={} escapeCloses={}", seen[0], seen[1], closed);
        if (seen[0] != 0 || seen[1] != dev.lumora.api.input.Keys.A || !closed) {
            extraProblems.add("addon menu input: button=" + seen[0] + " key=" + seen[1] + " escapeCloses=" + closed);
            mc.gui.setScreen(before);
        }
    }

    /** Creates a demo-mode world (same settings as the vanilla "Play Demo World" button). */
    private void startWorld(Minecraft mc) {
        if (!mc.isDemo()) {
            worldResult = "skipped: not a demo session";
            phase = Phase.DONE;
            finish(mc);
            return;
        }
        LOG.info("Smoke test: creating a fresh demo world ({})", TEST_WORLD);
        // own folder, recreated every run; the player's Demo_World stays untouched
        if (mc.getLevelSource().levelExists(TEST_WORLD)) {
            try (var access = mc.getLevelSource().createAccess(TEST_WORLD)) {
                access.deleteLevel();
            } catch (Exception e) {
                LOG.warn("Smoke test: could not delete old test world", e);
            }
        }
        mc.createWorldOpenFlows().createFreshLevel(TEST_WORLD, MinecraftServer.DEMO_SETTINGS, WorldOptions.DEMO_OPTIONS,
                WorldPresets::createNormalWorldDimensions, mainMenu);
        phase = Phase.WORLD_LOAD;
        ticks = 0;
    }

    private static void giveSword(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) {
            return;
        }
        var uuid = mc.player.getUUID();
        server.execute(() -> {
            var p = server.getPlayerList().getPlayer(uuid);
            if (p != null) {
                p.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_SWORD));
            }
        });
    }

    /**
     * Steps: per Lumora swing mode one swing with a screenshot mid-animation, then the pause menu (with the hub
     * button) and the hub opened from it. 20 ticks between steps.
     */
    private void inWorld(Minecraft mc) {
        SwingAnimation.Mode[] modes = SwingAnimation.Mode.values();
        if (mc.player == null) {
            worldResult = "failed: player disappeared";
            phase = Phase.DONE;
            finish(mc);
            return;
        }
        if (cosmetics) {
            // module "Cosmetics & Emotes", the last step of every version
            if (CosmeticsSmoke.step(mc, ticks, extraProblems, name -> screenshot(mc, name))) {
                phase = Phase.DONE;
                finish(mc);
            }
            return;
        }
        if (worldStep < modes.length) {
            SwingAnimation.Mode mode = modes[worldStep];
            if (ticks == 20) {
                LumoraClient.config().swingAnimation = mode.name().toLowerCase(java.util.Locale.ROOT);
                mc.player.swing(InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
            } else if (ticks == 23) {
                screenshot(mc, "swing-" + mode.name().toLowerCase(java.util.Locale.ROOT));
                worldStep++;
                ticks = 0;
            }
            return;
        }
        if (worldStep == modes.length && zoomPhase < 4) {
            // zoom: same view without and with zoom (zoom key pressed virtually), then release
            if (zoomPhase == 0) {
                mc.gui.setScreen(null);
                zoomPhase = 1;
                ticks = 0;
            } else if (zoomPhase == 1 && ticks >= 15) {
                screenshot(mc, "zoom-before");
                LumoraClient.config().zoomCinemaBars = true; // cinema bars slide in with the zoom (off by default)
                LumoraZoom.key().setDown(true);
                zoomPhase = 2;
                ticks = 0;
            } else if (zoomPhase == 2 && ticks >= 20) {
                screenshot(mc, "zoom");
                LumoraZoom.key().setDown(false);
                LumoraClient.config().zoomCinemaBars = false;
                zoomPhase = 3;
                ticks = 0;
            } else if (zoomPhase == 3 && ticks >= 10) {
                zoomPhase = 4;
            }
            return;
        }
        if (worldStep == modes.length && inventoryTicks < 40) {
            // the own name tag in third person: over the player in the world, not at the figure in the inventory
            if (++inventoryTicks == 1) {
                ApiSmoke.core().addonManager().setWanted("lumora-nametags", true);
                mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_FRONT);
            } else if (inventoryTicks == 15) {
                screenshot(mc, "own-tag");
                mc.gui.setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(mc.player));
            } else if (inventoryTicks == 38) {
                screenshot(mc, "own-tag-inventory");
            } else if (inventoryTicks == 40) {
                mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
                ApiSmoke.core().addonManager().setWanted("lumora-nametags", false);
            }
            return;
        }
        if (worldStep == modes.length) {
            LumoraClient.config().swingAnimation = savedSwing;
            mc.gui.setScreen(new PauseScreen(true));
            worldStep++;
            ticks = 0;
        } else if (worldStep == modes.length + 1 && ticks >= SCREEN_TICKS) {
            screenshot(mc, "pause");
            mc.gui.setScreen(LumoraHubScreen.create(mc.gui.screen()));
            worldStep++;
            ticks = 0;
        } else if (worldStep == modes.length + 2 && ticks >= SCREEN_TICKS) {
            screenshot(mc, "hub-ingame");
            mc.gui.setScreen(null);
            // LabyVoice HUD on for the widget screenshot (singleplayer: nothing connects, no microphone)
            labyVoiceBefore = ApiSmoke.setLabyVoiceEnabled(true);
            // look straight ahead: the preview players stand on the ground in front (the last session may have left the view tilted)
            if (mc.player != null) {
                mc.player.setXRot(0f);
                mc.player.xRotO = 0f;
            }
            // open space around the player so the preview players stand free (throwaway smoke world)
            PerfBench.command(mc, "execute at @p run fill ~-6 ~ ~-6 ~6 ~3 ~6 air");
            // preview players in armor (Hidden Armor), with name tag icons when a voice addon is there
            var previewPlayers = addPreviewPlayers(mc);
            ApiSmoke.hiddenArmorPreview();
            badgePreview = ApiSmoke.badgePreview(previewPlayers);
            if (ApiSmoke.voiceLoaded()) {
                nameTagPreview = ApiSmoke.nameTagPreview(previewPlayers);
            }
            worldStep++;
            ticks = 0;
        } else if (worldStep == modes.length + 3 && ticks >= SCREEN_TICKS * 2) {
            screenshot(mc, "hud-ingame");
            ApiSmoke.restoreLabyVoice(labyVoiceBefore);
            String armor = ApiSmoke.hiddenArmorDone(extraProblems);
            if (badgePreview != null) {
                badgePreview.unregister();
                badgePreview = null;
            }
            String icons = "";
            if (nameTagPreview != null) {
                nameTagPreview.closeAll(dev.lumora.client.api.LumoraRuntime.core().logger(), "smoke");
                icons = dev.lumora.client.render.NameTagIcons.drawn() ? ", name tag icons" : "";
                if (icons.isEmpty()) {
                    extraProblems.add("name tag icons were not drawn");
                }
            }
            worldResult = "PASSED: demo world, " + modes.length + " swing modes, pause menu, hub, HUD" + icons + armor;
            // look at the ground for the Block-Overlay screenshot
            if (mc.player != null) {
                mc.player.setXRot(70f);
                mc.player.xRotO = 70f;
            }
            worldStep++;
            ticks = 0;
        } else if (worldStep == modes.length + 4 && ticks == SCREEN_TICKS) {
            // module "Name Tags": own name tag in third person (with text shadow and background), one screenshot
            mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
            if (mc.player != null) {
                mc.player.setXRot(15f);
                mc.player.xRotO = 15f;
            }
        } else if (worldStep == modes.length + 4 && ticks == SCREEN_TICKS * 2) {
            screenshot(mc, "nametag-own");
            mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
            if (mc.player != null) {
                mc.player.setXRot(70f);
                mc.player.xRotO = 70f;
            }
        } else if (worldStep == modes.length + 4 && ticks >= SCREEN_TICKS * 3) {
            screenshot(mc, "blockoverlay");
            // attack indicator: module on, the attack strength recharging after a (virtual) hit, one shot per style
            ApiSmoke.core().addonManager().setWanted("lumora-attackindicator", true);
            worldStep++;
            ticks = 0;
        } else if (worldStep >= modes.length + 5 && worldStep < modes.length + 10) {
            String style = new String[]{"bar", "ring", "dot", "xpbar", "bossbar"}[worldStep - modes.length - 5];
            if (ticks == 2) {
                ApiSmoke.core().addonManager().record("lumora-attackindicator").filter(r -> r.configuration() != null)
                        .flatMap(r -> r.configuration().settings().get("style")).ifPresent(s -> s.decode(style));
                if (mc.player != null) {
                    mc.player.resetAttackStrengthTicker();
                }
            } else if (ticks == 8) {
                screenshot(mc, "attack-" + style);
                worldStep++;
                ticks = 0;
            }
        } else if (worldStep == modes.length + 10) {
            // elytra trails: glide for 1.5 s, then turn sideways while gliding: the camera sees the trails behind the wings
            if (ticks == 1) {
                ApiSmoke.core().addonManager().setWanted("lumora-attackindicator", false);
                ElytraSmoke.giveElytra(mc, true);
            } else if (ticks == 10) {
                ElytraSmoke.launch(mc);
            } else if (ticks == 13 || ticks == 18) {
                ElytraSmoke.glide(mc); // second try if the server still saw the player on the ground
            } else if (ticks == 43) {
                ElytraSmoke.turn(mc);
            } else if (ticks == 44) {
                String elytra = ElytraSmoke.lastStatus;
                LOG.info("LUMORA_ELYTRA {}", elytra);
                if (elytra.startsWith("gliding=true") && elytra.contains("trails=0")) {
                    extraProblems.add("elytra trails: none while gliding (" + elytra + ")");
                }
                screenshot(mc, "elytra");
                ElytraSmoke.setting("glow", "true");
            } else if (ticks == 47) {
                screenshot(mc, "elytra-glow");
                ElytraSmoke.setting("glow", "false");
                ElytraSmoke.reset(mc);
                worldStep++;
                ticks = 0;
            }
        } else if (worldStep == modes.length + 11) {
            // "Hotbar & Leisten": blocks and items in the hotbar, vanilla look, Lumora look, Minecraft's own hotbar
            if (ticks == 2) {
                HotbarSmoke.module(true);
                HotbarSmoke.style("vanilla");
                HotbarSmoke.fill(mc);
            } else if (ticks == 12) {
                screenshot(mc, "hotbar-vanilla");
                HotbarSmoke.style("lumora");
            } else if (ticks == 15) {
                screenshot(mc, "hotbar-lumora");
                HotbarSmoke.style("vanilla");
                HotbarSmoke.module(false);
            } else if (ticks == 18) {
                screenshot(mc, "hotbar-minecraft");
                HotbarSmoke.module(true);
                worldStep++;
                ticks = 0;
            }
        } else if (worldStep == modes.length + 12) {
            // chat module: messages, open chat, menu by right-click, then a smaller chat without background and shadow
            if (ticks == 2) {
                ChatSmoke.fill(mc);
            } else if (ticks == 8) {
                ChatSmoke.check(mc, extraProblems);
                ChatSmoke.windowsCheck(extraProblems);
            } else if (ticks == 10) {
                screenshot(mc, "chat-menu");
                ChatSmoke.look();
            } else if (ticks == 13) {
                screenshot(mc, "chat-look");
                ChatSmoke.emoji(mc);
            } else if (ticks == 20) {
                ChatSmoke.emojiCheck(extraProblems);
                screenshot(mc, "chat-emoji");
            } else if (ticks == 21) {
                ChatSmoke.wizard();
            } else if (ticks == 34) {
                screenshot(mc, "chat-tab-wizard");
                ChatSmoke.reset(mc);
                FreelookSmoke.start();
            } else if (ticks == 41) {
                FreelookSmoke.check(extraProblems);
                screenshot(mc, "freelook");
            } else if (ticks == 42) {
                FreelookSmoke.stop();
                if (mc.player != null) {
                    lightPitch = mc.player.getXRot();
                    mc.player.setXRot(70f);
                    mc.player.xRotO = 70f;
                }
                LightOverlaySmoke.start();
            } else if (ticks == 73) {
                // module "Light Block Overlay": spawn positions found within the time budget, crosses then numbers
                LightOverlaySmoke.check(extraProblems);
                screenshot(mc, "light-overlay");
                LightOverlaySmoke.style("number");
            } else if (ticks == 79) {
                screenshot(mc, "light-overlay-number");
                LightOverlaySmoke.mode("light"); // light level of every block, numbers by default
                LightOverlaySmoke.lightStyle("number");
            } else if (ticks == 87) {
                screenshot(mc, "light-level");
                LightOverlaySmoke.lightStyle("tile");
            } else if (ticks == 93) {
                screenshot(mc, "light-level-tile");
                LightOverlaySmoke.lightStyle("number");
                LightOverlaySmoke.stop();
                if (mc.player != null) {
                    mc.player.setXRot(lightPitch);
                    mc.player.xRotO = lightPitch;
                }
                worldStep++;
                ticks = 0;
            }
        } else if (worldStep == modes.length + 13) {
            // chat module: repeats, saved history, click info, previews, suggestions, long commands
            String shot = dev.lumora.core.extras.ChatChecks.tick(ticks, m -> mc.gui.hud.getChat().addServerSystemMessage((net.minecraft.network.chat.Component) m),
                    f -> net.minecraft.network.chat.Component.literal(dev.lumora.core.extras.ChatChecks.pictureText())
                            .withStyle(s -> s.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenFile(f))), extraProblems);
            if (shot == null) {
                mc.gui.setScreen(null);
                worldStep++;
                ticks = 0;
            } else if (!shot.isEmpty()) {
                screenshot(mc, shot);
            }
        } else if (worldStep == modes.length + 14) {
            // player menu: panel with the player card, Lumora's and test entries; then the category's own list
            if (ticks == 2) {
                PlayerMenuSmoke.prepare(mc);
            } else if (ticks == 10) {
                PlayerMenuSmoke.open();
            } else if (ticks == 17) {
                PlayerMenuSmoke.check(extraProblems);
                screenshot(mc, "playermenu");
            } else if (ticks == 18) {
                PlayerMenuSmoke.openCategory(mc);
            } else if (ticks == 20) {
                screenshot(mc, "playermenu-category");
            } else if (ticks == 22) {
                PlayerMenuSmoke.close(mc, extraProblems);
                worldStep++;
                ticks = 0;
            }
        } else if (worldStep == modes.length + 15) {
            // module "Off Hand": both hands, without the shield, without the off hand, then both empty arms
            if (ticks == 1) {
                OffHandSmoke.start(mc);
            } else if (ticks == 12) {
                screenshot(mc, "offhand-both");
                OffHandSmoke.hideShield(extraProblems);
            } else if (ticks == 18) {
                screenshot(mc, "offhand-no-shield");
                OffHandSmoke.hideOffHand(extraProblems);
            } else if (ticks == 24) {
                screenshot(mc, "offhand-no-offhand");
                OffHandSmoke.bothArms(mc, extraProblems);
            } else if (ticks == 34) {
                screenshot(mc, "offhand-both-arms");
                OffHandSmoke.leftArm(mc);
            } else if (ticks == 48) {
                screenshot(mc, "offhand-left");
                OffHandSmoke.restoreArm(mc);
                OffHandSmoke.stop(extraProblems);
                worldStep++;
                ticks = 0;
            }
        } else if (worldStep == modes.length + 16 && ticks >= 5) {
            startCosmetics(mc);
        }
    }

    /** Whether SDL text input is started (26.3 only delivers typed characters then). */
    private static boolean textInputOn(Minecraft mc) {
        try {
            java.lang.reflect.Field f = mc.textInputManager().getClass().getDeclaredField("textInputEnabled");
            f.setAccessible(true);
            return f.getBoolean(mc.textInputManager());
        } catch (ReflectiveOperationException | RuntimeException e) {
            return true; // cannot tell: no false alarm
        }
    }

    /** Free space and a level view for the cosmetics check, which ends the smoke test. */
    private void startCosmetics(Minecraft mc) {
        if (mc.player != null) {
            mc.player.setXRot(0f);
            mc.player.xRotO = 0f;
        }
        PerfBench.command(mc, "execute at @p run fill ~-6 ~ ~-6 ~6 ~3 ~6 air");
        if (CosmeticsCheck.ONLY) {
            worldResult = "PASSED: demo world, cosmetics only";
        }
        cosmetics = true;
        ticks = 0;
    }

    private void screenshot(Minecraft mc, String name) {
        // Same path as the F2 key.
        String file = report.getFileName().toString().replace(".json", "") + "-" + name + ".png";
        try {
            Screenshot.grab(mc.gameDirectory, file, mc.gameRenderer.mainRenderTarget(), 1,
                    msg -> LOG.info("Smoke test screenshot: {}", msg.getString()));
            screenshots.add(mc.gameDirectory.toPath().resolve(Screenshot.SCREENSHOT_DIR).resolve(file).toString());
        } catch (RuntimeException e) {
            LOG.warn("Screenshot not possible with this renderer: {}", e.toString());
        }
    }

    private void finish(Minecraft mc) {
        Map<String, Object> data = Diagnostics.collect();
        List<String> problems = new ArrayList<>(ApiSmoke.check());
        problems.addAll(extraProblems);
        problems.addAll(dev.lumora.core.social.SocialSmoke.problems(ApiSmoke.core().social()));
        data.put("smokeTest", problems.isEmpty() ? "PASSED: main menu reached, Lumora API checked" : "FAILED: " + problems);
        data.put("lumoraApi", ApiSmoke.report());
        data.put("mainMenu", menuName);
        data.put("titleScreenFrameStats", summary == null ? null : summary.format());
        data.put("screenshots", screenshots);
        data.put("inWorld", worldResult);
        if (perfBench != null) {
            data.put("perfBench", perfBench.results());
        }
        if (renderBench != null) {
            data.put("perfBench", renderBench.bench().results());
        }
        data.put("social", dev.lumora.core.social.SocialSmoke.result(ApiSmoke.core().social()));
        System.setProperty("lumora.diagnosticsDir", report.toAbsolutePath().getParent().toString());
        Diagnostics.write(report.getFileName().toString(), data);
        LOG.info("Smoke test finished, stopping client");
        mc.stop();
    }
}
