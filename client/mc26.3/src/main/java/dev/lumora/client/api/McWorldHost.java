package dev.lumora.client.api;

import dev.lumora.core.worlds.WorldHostPlatform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;

/** Opening the own world for friends (26.3). */
final class McWorldHost implements WorldHostPlatform {
    @Override
    public int port() {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? -1 : server.isPublished() ? server.getPort() : 0;
    }

    /** Guests get the game mode of the world. */
    @Override
    public boolean modes() {
        return false;
    }

    @Override
    public int open(GuestMode mode, boolean cheats, int port) {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null) {
            return 0;
        }
        return server.publishServer(MinecraftServer.MultiplayerScope.LAN, cheats, port) ? port : 0;
    }

    @Override
    public boolean close() {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        return server != null && server.unpublishServer();
    }

    @Override
    public String worldName() {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? "" : server.getWorldData().getLevelName();
    }

    @Override
    public void leave() {
        Minecraft.getInstance().disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
    }

    @Override
    public boolean ready() {
        Minecraft mc = Minecraft.getInstance();
        return mc.gui.screen() != null && mc.gui.overlay() == null;
    }
}
