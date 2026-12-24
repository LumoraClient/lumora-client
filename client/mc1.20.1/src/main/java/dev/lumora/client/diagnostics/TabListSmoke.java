package dev.lumora.client.diagnostics;

import com.mojang.authlib.GameProfile;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.GameType;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Fills the tab list of the throwaway smoke world the way a server would (teams, game modes, ping, header, footer, lines
 * that are no players), on this client only. For the pictures of the smoke test.
 */
final class TabListSmoke {
    private static final String[] NAMES = {"Bramble", "CobbleCaptain", "NovaBlade", "RedstoneRiley", "GoldenKnight", "OakenBeard",
            "WizardWillow", "EmberCraft", "Frostbyte", "Jaxon_", "NightOwl", "BlockyBen"};

    private TabListSmoke() {
    }

    /** Adds {@code count} made-up entries. */
    static void fill(Minecraft mc, int count) throws ReflectiveOperationException {
        ClientPacketListener connection = mc.getConnection();
        Scoreboard board = mc.level.getScoreboard();
        PlayerTeam[] teams = {team(board, "smoke_blue", "Blue", ChatFormatting.BLUE), team(board, "smoke_gold", "Gold", ChatFormatting.GOLD),
                team(board, "smoke_red", "Red", ChatFormatting.RED)};
        for (int i = 0; i < count; i++) {
            String name = i < NAMES.length ? NAMES[i] : NAMES[i % NAMES.length].substring(0, 5) + i;
            PlayerInfo info = add(connection, new GameProfile(new UUID(0x4000L | (long) (i + 1) << 32, Long.MIN_VALUE | i), name));
            set(info, "setLatency", int.class, i % 11 == 10 ? 0 : 12 + i * 37 % 420);
            set(info, "setGameMode", GameType.class, i % 6 == 1 ? GameType.CREATIVE : i % 6 == 3 ? GameType.ADVENTURE
                    : i % 11 == 10 ? GameType.SPECTATOR : GameType.SURVIVAL);
            if (i % 4 != 3) {
                board.addPlayerToTeam(name, teams[i % 4]);
            }
        }
        PlayerInfo npc = add(connection, new GameProfile(new UUID(0x2000L, Long.MIN_VALUE | 1), "!info"));
        npc.setTabListDisplayName(Component.literal("Server info: 20.0 TPS").withStyle(ChatFormatting.GRAY));
        mc.gui.getTabList().setHeader(Component.literal("Welcome to ").withStyle(ChatFormatting.AQUA)
                .append(Component.literal("play.example.net").withStyle(ChatFormatting.YELLOW)));
        mc.gui.getTabList().setFooter(Component.literal("Have fun!").withStyle(ChatFormatting.GRAY));
    }

    private static PlayerTeam team(Scoreboard board, String id, String name, ChatFormatting color) {
        PlayerTeam team = board.getPlayerTeam(id);
        if (team == null) {
            team = board.addPlayerTeam(id);
            team.setDisplayName(Component.literal(name));
            team.setColor(color);
        }
        return team;
    }

    @SuppressWarnings("unchecked")
    private static PlayerInfo add(ClientPacketListener connection, GameProfile profile) throws ReflectiveOperationException {
        PlayerInfo info = new PlayerInfo(profile, false);
        PlayerInfo before = ((Map<UUID, PlayerInfo>) field("playerInfoMap").get(connection)).put(profile.getId(), info);
        Set<PlayerInfo> listed = (Set<PlayerInfo>) field("listedPlayers").get(connection);
        listed.remove(before);
        listed.add(info);
        return info;
    }

    private static Field field(String name) throws ReflectiveOperationException {
        Field f = ClientPacketListener.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static void set(PlayerInfo info, String method, Class<?> type, Object value) throws ReflectiveOperationException {
        Method m = PlayerInfo.class.getDeclaredMethod(method, type);
        m.setAccessible(true);
        m.invoke(info, value);
    }
}
