package dev.lumora.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.lumora.client.compat.GuiGraphics;
import dev.lumora.client.config.LumoraConfig;
import dev.lumora.client.diagnostics.Diagnostics;
import dev.lumora.client.diagnostics.SmokeTest;
import dev.lumora.client.gui.LumoraButton;
import dev.lumora.client.gui.LumoraFont;
import dev.lumora.client.gui.LumoraHubScreen;
import dev.lumora.client.gui.ScreenTransition;
import dev.lumora.client.api.LumoraRuntime;
import dev.lumora.client.zoom.LumoraZoom;
import dev.lumora.client.integration.RuntimeInfo;
import dev.lumora.client.perf.FrameStats;
import dev.lumora.client.platform.Hooks;
import dev.lumora.client.platform.LoaderEnv;
import dev.lumora.client.platform.Packs;
import dev.lumora.loader.api.ClientEntrypoint;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entry point, started by the Lumora Loader before Minecraft runs. Everything is wired through Lumora's own hooks
 * ({@link Hooks}: screen init, lifecycle, ticks, HUD, key mappings) and resource packs ({@link Packs}).
 */
public final class LumoraClient implements ClientEntrypoint {
    public static final Logger LOG = LoggerFactory.getLogger("Lumora");
    private static LumoraConfig config;
    private static KeyMapping benchmarkKey;
    private static KeyMapping hubKey;
    private static SmokeTest smokeTest;

    public static LumoraConfig config() {
        return config;
    }

    @Override
    public void onInitializeClient() {
        config = LumoraConfig.load(LoaderEnv.configDir().resolve("lumora-client.json"));
        dev.lumora.client.gui.LumoraUi.applyAccent(config.accentColor);
        smokeTest = SmokeTest.fromSystemProperty();
        LOG.info("Lumora Client initialising (profile {}, Sodium {}, ViaFabricPlus {})",
                Diagnostics.profile(), RuntimeInfo.sodiumLoaded(), RuntimeInfo.viaFabricPlusLoaded());

        // Lumora Theme: the whole Minecraft GUI (buttons, sliders, text fields, tabs, lists, toasts) in the
        // launcher's colors. Built into the client (no resource pack to pick): on with the Lumora theme, off with Vanilla (hub).
        Packs.builtin("lumora_theme", Component.translatable("lumora.pack.theme"));
        // Lumora fonts (Inter, Outfit ...): built in as well, chosen in the hub (Themes > Font)
        Packs.builtin("lumora_font", Component.translatable("lumora.pack.font"));
        for (dev.lumora.core.theme.LumoraFonts.Font f : dev.lumora.core.theme.LumoraFonts.ALL) {
            if (f.pack() != null && !f.pack().equals("lumora_font")) {
                Packs.builtin(f.pack(), Component.literal("Lumora Schrift: " + f.name()));
            }
        }

        // Lumora API: addons, widgets, HUD editor (lumora-core, connected to this Minecraft version)
        LumoraRuntime.init();

        // zoom border, HUD widgets, notifications and the fade back into the game share one HUD layer on top of everything
        Hooks.hudLayer((pose, delta) -> {
            GuiGraphics g = GuiGraphics.of(pose);
            LumoraZoom.overlay(g);
            LumoraRuntime.renderHud(g, delta);
            if (Minecraft.getInstance().screen == null) {
                ScreenTransition.draw(g, g.guiWidth(), g.guiHeight());
            }
        });

        String category = "key.categories.lumora";
        benchmarkKey = Hooks.registerKey(new KeyMapping("key.lumora.benchmark",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F9, category));
        hubKey = Hooks.registerKey(new KeyMapping("key.lumora.hub",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_SHIFT, category));
        LumoraZoom.init(Hooks.registerKey(new KeyMapping("key.lumora.zoom",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_C, category)));

        Hooks.onStarted(mc -> {
            LOG.info("Lumora Loader: {}", dev.lumora.loader.api.LumoraLoader.classLoadingStats());
            RuntimeInfo.registerVfpLogging();
            if (config.writeDiagnosticsOnStart) {
                Diagnostics.write("game-" + Diagnostics.profile() + "-latest.json", Diagnostics.collect());
            }
        });

        Hooks.onEndTick(mc -> {
            while (benchmarkKey.consumeClick()) {
                startBenchmark();
            }
            LumoraZoom.tick(mc);
            while (hubKey.consumeClick()) {
                if (mc.screen == null) {
                    mc.setScreen(LumoraHubScreen.create(null));
                }
            }
            if (FrameStats.INSTANCE.isFinished() && smokeTest == null) {
                finishBenchmark(mc);
            }
            if (smokeTest != null) {
                smokeTest.tick(mc);
            }
        });

        Hooks.afterScreenInit((mc, screen, w, h) -> {
            if (screen instanceof TitleScreen && config.titleScreenButton) {
                Hooks.addWidget(screen, Button.builder(Component.translatable("lumora.title.button"),
                        b -> mc.setScreen(LumoraHubScreen.create(screen))).bounds(4, 4, 80, 20).build());
                Hooks.addWidget(screen, new LumoraButton(88, 4, 20, 20, Component.literal("Screenshots"), LumoraButton.Style.SECONDARY, "#camera",
                        () -> dev.lumora.core.hub.ScreenshotView.open(dev.lumora.client.api.LumoraRuntime.core())));
            } else if (screen instanceof PauseScreen pause && !pause.children().isEmpty() /* 1.19.4: F3+Esc pause has no buttons */ && config.pauseMenuButton) {
                // same pill as in the Lumora main menu; the hub returns to the pause menu when closed
                Hooks.addWidget(screen, new LumoraButton(6, 6, 74, 18, Component.translatable("lumora.menu.hub"),
                        LumoraButton.Style.SECONDARY, "✦", () -> mc.setScreen(LumoraHubScreen.create(screen))));
                Hooks.addWidget(screen, new LumoraButton(84, 6, 84, 18, dev.lumora.client.gui.SocialScreen.label(),
                        LumoraButton.Style.SECONDARY, "☻", () -> mc.setScreen(dev.lumora.client.gui.SocialScreen.create(screen))));
                Hooks.addWidget(screen, new LumoraButton(172, 6, 18, 18, Component.literal("Screenshots"), LumoraButton.Style.SECONDARY, "#camera",
                        () -> dev.lumora.core.hub.ScreenshotView.open(dev.lumora.client.api.LumoraRuntime.core())));
                String share = dev.lumora.core.worlds.FriendWorlds.button();
                if (share != null) {
                    Hooks.addWidget(screen, new LumoraButton(6, 28, 126, 18, Component.literal(share),
                            LumoraButton.Style.SECONDARY, "⚑", dev.lumora.core.worlds.FriendWorlds::clicked));
                }
            } else if (screen instanceof JoinMultiplayerScreen && config.multiplayerProtocolLabel && RuntimeInfo.viaFabricPlusLoaded()) {
                String target = RuntimeInfo.vfpTargetVersion();
                Component text = Component.translatable("lumora.multiplayer.protocol",
                        target != null ? target : Component.translatable("lumora.multiplayer.protocol.auto"));
                Hooks.addWidget(screen, new StringWidget(4, 4, mc.font.width(text) + 4, 12, text, mc.font));
            }
        });
    }

    public static void startBenchmark() {
        if (FrameStats.INSTANCE.isRecording()) {
            return;
        }
        FrameStats.INSTANCE.start(config.benchmarkSeconds);
        toast(Minecraft.getInstance(), Component.translatable("lumora.benchmark.started", config.benchmarkSeconds));
    }

    private static void finishBenchmark(Minecraft mc) {
        FrameStats.Summary s = FrameStats.INSTANCE.finish();
        if (s == null) {
            return;
        }
        LOG.info("Benchmark: {}", s.format());
        var file = Diagnostics.writeBenchmark(s);
        toast(mc, Component.literal(String.format(java.util.Locale.ROOT, "Ø %.0f FPS · 1%% low %.0f · p99 %.1f ms → %s",
                s.avgFps(), s.onePercentLowFps(), s.p99Ms(), file.getFileName())));
    }

    private static void toast(Minecraft mc, Component body) {
        SystemToast.addOrUpdate(mc.getToasts(), SystemToast.SystemToastIds.PERIODIC_NOTIFICATION,
                Component.translatable("lumora.toast.title"), body);
    }
}
