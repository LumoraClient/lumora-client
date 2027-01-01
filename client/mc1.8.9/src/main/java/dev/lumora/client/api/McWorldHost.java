package dev.lumora.client.api;

import dev.lumora.core.worlds.WorldHostPlatform;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.world.level.LevelInfo.GameMode;

/** Opening the own world for friends (1.8.9). */
public final class McWorldHost implements WorldHostPlatform {
    /** Where a server of this game listens; Minecraft does not keep it (set by LocalWorldMixin). */
    private static volatile int bound;

    public static void bound(int port) {
        bound = port;
    }

    @Override
    public int port() {
        IntegratedServer server = MinecraftClient.getInstance().getServer();
        return server == null ? -1 : server.isPublished() ? bound : 0;
    }

    @Override
    public int open(GuestMode mode, boolean cheats, int port) {
        IntegratedServer server = MinecraftClient.getInstance().getServer();
        if (server == null) {
            return 0;
        }
        String opened = server.getPort(switch (mode) {
            case SURVIVAL -> GameMode.SURVIVAL;
            case CREATIVE -> GameMode.CREATIVE;
            case ADVENTURE -> GameMode.ADVENTURE;
        }, cheats);
        return opened == null ? 0 : bound;
    }

    @Override
    public boolean close() {
        return false;
    }

    @Override
    public String worldName() {
        IntegratedServer server = MinecraftClient.getInstance().getServer();
        return server == null || server.worlds.length == 0 || server.worlds[0] == null ? ""
                : server.worlds[0].getLevelProperties().getLevelName();
    }

    @Override
    public void leave() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world != null) {
            mc.world.disconnect();
        }
        mc.connect((ClientWorld) null);
        mc.setScreen(new TitleScreen());
    }

    @Override
    public boolean ready() {
        return MinecraftClient.getInstance().currentScreen != null;
    }
}
