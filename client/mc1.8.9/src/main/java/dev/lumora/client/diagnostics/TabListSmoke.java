package dev.lumora.client.diagnostics;

import com.mojang.authlib.GameProfile;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.Team;
import net.minecraft.text.LiteralText;
import net.minecraft.util.Formatting;
import net.minecraft.world.level.LevelInfo;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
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
    static void fill(MinecraftClient mc, int count) throws ReflectiveOperationException {
        ClientPlayNetworkHandler connection = mc.getNetworkHandler();
        Scoreboard board = mc.world.getScoreboard();
        String[] teams = {team(board, "smoke_blue", "Blue", Formatting.BLUE), team(board, "smoke_gold", "Gold", Formatting.GOLD),
                team(board, "smoke_red", "Red", Formatting.RED)};
        for (int i = 0; i < count; i++) {
            String name = i < NAMES.length ? NAMES[i] : NAMES[i % NAMES.length].substring(0, 5) + i;
            PlayerListEntry entry = add(connection, new GameProfile(new UUID(0x4000L | (long) (i + 1) << 32, Long.MIN_VALUE | i), name));
            set(entry, "setLatency", int.class, i % 11 == 10 ? 0 : 12 + i * 37 % 420);
            set(entry, "setGameMode", LevelInfo.GameMode.class, i % 6 == 1 ? LevelInfo.GameMode.CREATIVE
                    : i % 6 == 3 ? LevelInfo.GameMode.ADVENTURE : i % 11 == 10 ? LevelInfo.GameMode.SPECTATOR : LevelInfo.GameMode.SURVIVAL);
            if (i % 4 != 3) {
                board.addPlayerToTeam(name, teams[i % 4]);
            }
        }
        add(connection, new GameProfile(new UUID(0x2000L, Long.MIN_VALUE | 1), "!info"))
                .setDisplayName(new LiteralText(Formatting.GRAY + "Server info: 20.0 TPS"));
        mc.inGameHud.getPlayerListWidget().setHeader(new LiteralText(Formatting.AQUA + "Welcome to " + Formatting.YELLOW + "play.example.net"));
        mc.inGameHud.getPlayerListWidget().setFooter(new LiteralText(Formatting.GRAY + "Have fun!"));
    }

    private static String team(Scoreboard board, String id, String name, Formatting color) {
        if (board.getTeam(id) == null) {
            Team team = board.addTeam(id);
            team.setDisplayName(name);
            team.setPrefix(color.toString());
            team.setFormatting(color);
        }
        return id;
    }

    @SuppressWarnings("unchecked")
    private static PlayerListEntry add(ClientPlayNetworkHandler connection, GameProfile profile) throws ReflectiveOperationException {
        PlayerListEntry entry = new PlayerListEntry(profile);
        Field f = ClientPlayNetworkHandler.class.getDeclaredField("playerListEntries");
        f.setAccessible(true);
        ((Map<UUID, PlayerListEntry>) f.get(connection)).put(profile.getId(), entry);
        return entry;
    }

    private static void set(PlayerListEntry entry, String method, Class<?> type, Object value) throws ReflectiveOperationException {
        Method m = PlayerListEntry.class.getDeclaredMethod(method, type);
        m.setAccessible(true);
        m.invoke(entry, value);
    }
}
