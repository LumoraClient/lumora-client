package dev.lumora.client.api;

import dev.lumora.client.mixin.CreateWorldScreenAccessor;
import dev.lumora.client.mixin.WorldGenSettingsAccessor;
import dev.lumora.client.mixin.WorldPresetAccessor;
import dev.lumora.core.browser.BrowserModule;
import dev.lumora.core.browser.BrowserPlatform;
import dev.lumora.core.browser.WorldPlan;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldPreset;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerList;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.levelgen.WorldGenSettings;

import java.util.Optional;

/** Starting servers and worlds for the Lumora server and world lists (1.18.2). */
final class McBrowsers implements BrowserPlatform {
    @Override
    public void join(String address, String name) {
        Minecraft mc = Minecraft.getInstance();
        ConnectScreen.startConnecting(mc.screen, mc, ServerAddress.parseString(address), serverData(mc, address, name));
    }

    /** The saved entry (keeps its resource pack choice) or a new one for direct connect. */
    private static ServerData serverData(Minecraft mc, String address, String name) {
        ServerList list = new ServerList(mc);
        list.load();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).ip.equalsIgnoreCase(address)) {
                return list.get(i);
            }
        }
        return new ServerData(name, address, false);
    }

    @Override
    public void playWorld(String folder, String name) {
        Minecraft mc = Minecraft.getInstance();
        Screen back = mc.screen;
        mc.loadLevel(folder);
    }

    @Override
    public void createWorld() {
        Minecraft mc = Minecraft.getInstance();
        Screen back = mc.screen;
        mc.setScreen(CreateWorldScreen.createFresh(back));
    }

    @Override
    public void createWorld(WorldPlan plan, boolean openMenu) {
        Minecraft mc = Minecraft.getInstance();
        CreateWorldScreen screen = CreateWorldScreen.createFresh(mc.screen);
        CreateWorldScreenAccessor values = (CreateWorldScreenAccessor) screen;
        values.lumora$name(plan.name());
        if (!plan.hardcore()) {
            values.lumora$difficulty(Difficulty.byId(plan.difficulty().ordinal()));
        }
        WorldGenSettingsAccessor gen = (WorldGenSettingsAccessor) screen.worldGenSettingsComponent;
        WorldPreset preset = switch (plan.type()) {
            case NORMAL -> WorldPreset.NORMAL;
            case FLAT -> WorldPresetAccessor.lumora$flat();
            case LARGE_BIOMES -> WorldPresetAccessor.lumora$largeBiomes();
            case AMPLIFIED -> WorldPreset.AMPLIFIED;
        };
        WorldGenSettings settings = gen.lumora$settings();
        gen.lumora$settings(preset.create(screen.worldGenSettingsComponent.registryHolder(), plan.seedValue().orElse(settings.seed()),
                plan.structures(), plan.bonusChest()));
        gen.lumora$preset(Optional.of(preset));
        gen.lumora$seed(plan.seedValue());
        mc.setScreen(screen); // builds its fields from these values
        // the game mode type is not accessible: step Minecraft's own button to it (cheats follow the mode until chosen)
        for (int i = 0; i < 3 && (screen.hardCore != plan.hardcore() || values.lumora$commands() != plan.creative()); i++) {
            values.lumora$modeButton().onPress();
        }
        if (plan.cheats() != plan.creative()) {
            values.lumora$commandsChanged(true);
            values.lumora$commands(plan.cheats());
            values.lumora$commandsButton().setValue(plan.cheats());
        }
        if (!openMenu) {
            values.lumora$create();
        }
    }

    @Override
    public void openClassic(boolean multiplayer) {
        Minecraft mc = Minecraft.getInstance();
        BrowserModule.bypassOnce();
        mc.setScreen(multiplayer ? new JoinMultiplayerScreen(mc.screen) : new SelectWorldScreen(mc.screen));
    }

    @Override
    public int protocolVersion() {
        return SharedConstants.getProtocolVersion();
    }
}
