package dev.lumora.client.api;

import dev.lumora.client.mixin.CreateWorldScreenAccessor;
import dev.lumora.core.browser.BrowserModule;
import dev.lumora.core.browser.BrowserPlatform;
import dev.lumora.core.browser.WorldPlan;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ConnectScreen;
import net.minecraft.client.gui.screen.multiplayer.MultiplayerScreen;
import net.minecraft.client.gui.screen.world.CreateWorldScreen;
import net.minecraft.client.gui.screen.world.SelectWorldScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.client.option.ServerList;
import net.minecraft.world.Difficulty;

/** Starting servers and worlds for the Lumora server and world lists (1.8.9). */
final class McBrowsers implements BrowserPlatform {
    private static final int PROTOCOL = 47;

    @Override
    public void join(String address, String name) {
        MinecraftClient mc = MinecraftClient.getInstance();
        mc.setScreen(new ConnectScreen(mc.currentScreen, mc, serverInfo(mc, address, name)));
    }

    /** The saved entry (keeps its resource pack choice) or a new one for direct connect. */
    private static ServerInfo serverInfo(MinecraftClient mc, String address, String name) {
        ServerList list = new ServerList(mc);
        list.loadFile();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).address.equalsIgnoreCase(address)) {
                return list.get(i);
            }
        }
        return new ServerInfo(name, address, false);
    }

    @Override
    public void playWorld(String folder, String name) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.getCurrentSave().levelExists(folder)) {
            mc.setScreen(null); // like vanilla's world list: close the menu first, then start the world
            mc.startIntegratedServer(folder, name, null);
        }
    }

    @Override
    public void createWorld() {
        MinecraftClient mc = MinecraftClient.getInstance();
        mc.setScreen(new CreateWorldScreen(mc.currentScreen));
    }

    @Override
    public void createWorld(WorldPlan plan, boolean openMenu) {
        MinecraftClient mc = MinecraftClient.getInstance();
        CreateWorldScreen screen = new CreateWorldScreen(mc.currentScreen);
        CreateWorldScreenAccessor values = (CreateWorldScreenAccessor) screen;
        values.lumora$name(plan.name());
        values.lumora$mode(plan.mode().name().toLowerCase(java.util.Locale.ROOT));
        values.lumora$hardcore(plan.hardcore());
        values.lumora$cheats(plan.cheats());
        values.lumora$cheatsChosen(plan.cheats() != plan.creative());
        values.lumora$structures(plan.structures());
        values.lumora$bonusChest(plan.bonusChest());
        values.lumora$seed(plan.seed());
        values.lumora$type(plan.type().ordinal()); // same order as LevelGeneratorType.TYPES
        ((NewWorldDifficulty.Holder) screen).lumora$difficulty(Difficulty.byOrdinal(plan.difficulty().ordinal()));
        mc.setScreen(screen); // builds its fields from these values
        if (!openMenu) {
            values.lumora$click(new ButtonWidget(0, 0, 0, "")); // "Create New World"
        }
    }

    @Override
    public void openClassic(boolean multiplayer) {
        MinecraftClient mc = MinecraftClient.getInstance();
        BrowserModule.bypassOnce();
        mc.setScreen(multiplayer ? new MultiplayerScreen(mc.currentScreen) : new SelectWorldScreen(mc.currentScreen));
    }

    @Override
    public int protocolVersion() {
        return PROTOCOL;
    }
}
