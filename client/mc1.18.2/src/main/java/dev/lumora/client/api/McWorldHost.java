package dev.lumora.client.api;

import dev.lumora.core.worlds.WorldHostPlatform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericDirtMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.world.level.GameType;

/** Opening the own world for friends (1.18.2). */
final class McWorldHost implements WorldHostPlatform {
    @Override
    public int port() {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? -1 : server.isPublished() ? server.getPort() : 0;
    }

    @Override
    public int open(GuestMode mode, boolean cheats, int port) {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null) {
            return 0;
        }
        return server.publishServer(switch (mode) {
            case SURVIVAL -> GameType.SURVIVAL;
            case CREATIVE -> GameType.CREATIVE;
            case ADVENTURE -> GameType.ADVENTURE;
        }, cheats, port) ? port : 0;
    }

    @Override
    public boolean close() {
        return false;
    }

    @Override
    public String worldName() {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? "" : server.getWorldData().getLevelName();
    }

    @Override
    public void leave() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            mc.level.disconnect();
        }
        mc.clearLevel(new GenericDirtMessageScreen(new TranslatableComponent("menu.savingLevel")));
        mc.setScreen(new TitleScreen());
    }

    @Override
    public boolean ready() {
        Minecraft mc = Minecraft.getInstance();
        return mc.screen != null && mc.getOverlay() == null;
    }
}
