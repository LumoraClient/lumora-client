package dev.lumora.client.api;

import com.mojang.blaze3d.platform.GlStateManager;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.render.NameTags;
import dev.lumora.api.tablist.StyledText;
import dev.lumora.api.tablist.TabPlayer;
import dev.lumora.client.compat.GuiGraphics;
import dev.lumora.client.mixin.PlayerListHudAccessor;
import dev.lumora.client.render.NameFxText;
import dev.lumora.client.render.NameTagIcons;
import dev.lumora.core.tablist.TabListPlatform;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.util.DefaultSkinHelper;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.ScoreboardCriterion;
import net.minecraft.scoreboard.ScoreboardObjective;
import net.minecraft.scoreboard.Team;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.world.level.LevelInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Predicate;

/** Minecraft 1.8.9 implementation of {@link TabListPlatform} (Yarn names; texts are strings with formatting codes). */
final class McTabList implements TabListPlatform {
    /** Display slot of the tab list. */
    private static final int LIST_SLOT = 0;
    /** The game's word wrap never ends when not even one character fits. */
    private static final int MIN_WRAP = 16;

    /** Text with formatting codes and its width, worked out once. */
    private static final class Text implements StyledText {
        private final String formatted;
        private final int width;
        private String plain;
        /** Set for the name of a player: it may be animated (cosmetics). */
        private final UUID player;

        Text(String formatted) {
            this(formatted, null);
        }

        Text(String formatted, UUID player) {
            this.player = player;
            this.formatted = formatted;
            this.width = MinecraftClient.getInstance().textRenderer.getStringWidth(formatted);
        }

        @Override
        public int width() {
            return width;
        }

        @Override
        public String plain() {
            if (plain == null) {
                plain = Formatting.strip(formatted);
            }
            return plain;
        }
    }

    @Override
    public List<TabPlayer> players(Predicate<UUID> lumora) {
        MinecraftClient mc = MinecraftClient.getInstance();
        var handler = mc.getNetworkHandler();
        if (mc.player == null || mc.world == null || handler == null) {
            return List.of();
        }
        List<PlayerListEntry> entries = new ArrayList<>(handler.getPlayerList());
        entries.sort(PlayerListHudAccessor.lumora$order());
        Scoreboard scoreboard = mc.world.getScoreboard();
        ScoreboardObjective objective = scoreboard.getObjectiveForSlot(LIST_SLOT);
        UUID self = mc.player.getUuid();
        List<TabPlayer> out = new ArrayList<>(entries.size());
        for (PlayerListEntry entry : entries) {
            UUID id = entry.getProfile().getId();
            Team team = entry.getScoreboardTeam();
            out.add(new TabPlayer(id, entry.getProfile().getName(), new Text(name(mc, entry), id),
                    entry.getLatency(), mode(entry.getGameMode()), team == null ? "" : team.getName(),
                    team == null ? Optional.empty() : Optional.of(new Text(team.getDisplayName())),
                    team == null ? OptionalInt.empty() : color(mc.textRenderer, team),
                    objective == null ? Optional.empty() : score(scoreboard, objective, entry.getProfile().getName()),
                    NameTagIcons.suffix(id, NameTags.Place.TAB_LIST).map(Text::new), id.equals(self) || lumora.test(id)));
        }
        return out;
    }

    /** Spectators in italics, like Minecraft's own list. */
    private static String name(MinecraftClient mc, PlayerListEntry entry) {
        String name = mc.inGameHud.getPlayerListWidget().getPlayerName(entry);
        return entry.getGameMode() == LevelInfo.GameMode.SPECTATOR ? Formatting.ITALIC + name : name;
    }

    private static TabPlayer.GameMode mode(LevelInfo.GameMode mode) {
        return switch (mode) {
            case SURVIVAL -> TabPlayer.GameMode.SURVIVAL;
            case CREATIVE -> TabPlayer.GameMode.CREATIVE;
            case ADVENTURE -> TabPlayer.GameMode.ADVENTURE;
            case SPECTATOR -> TabPlayer.GameMode.SPECTATOR;
            case null, default -> TabPlayer.GameMode.UNKNOWN;
        };
    }

    /** The colour at the end of the prefix: this version colours names (and glowing outlines) only with it. */
    private static OptionalInt color(TextRenderer font, Team team) {
        String codes = TextRenderer.getFormattingOnly(team.getPrefix());
        char code = codes.length() < 2 ? ' ' : Character.toLowerCase(codes.charAt(1));
        // the font knows only these codes, others fail in it
        return "0123456789abcdef".indexOf(code) < 0 ? OptionalInt.empty() : OptionalInt.of(font.getColor(code));
    }

    /** Asks first: getPlayerScore would add a score for every entry. */
    private static Optional<StyledText> score(Scoreboard scoreboard, ScoreboardObjective objective, String name) {
        boolean known = scoreboard.playerHasObjective(name, objective);
        int value = known ? scoreboard.getPlayerScore(name, objective).getScore() : 0;
        if (objective.getRenderType() == ScoreboardCriterion.RenderType.HEARTS) {
            return known ? Optional.of(new Text(Formatting.RED.toString() + value + "\u2764")) : Optional.empty();
        }
        return Optional.of(new Text(Formatting.YELLOW.toString() + value));
    }

    private static List<StyledText> lines(net.minecraft.text.Text text, int maxWidth) {
        if (text == null) {
            return List.of();
        }
        List<StyledText> out = new ArrayList<>();
        for (String line : MinecraftClient.getInstance().textRenderer.wrapLines(text.asFormattedString(), Math.max(MIN_WRAP, maxWidth))) {
            out.add(new Text(line));
        }
        return out;
    }

    private static PlayerListHudAccessor overlay() {
        return (PlayerListHudAccessor) MinecraftClient.getInstance().inGameHud.getPlayerListWidget();
    }

    @Override
    public List<StyledText> header(int maxWidth) {
        return lines(overlay().lumora$header(), maxWidth);
    }

    @Override
    public List<StyledText> footer(int maxWidth) {
        return lines(overlay().lumora$footer(), maxWidth);
    }

    @Override
    public StyledText icon(NameTags.Icon icon) {
        return new Text(NameTagIcons.text(icon));
    }

    /**
     * Blending like Minecraft's own list: it calls the list with blending on, but every rectangle turns it off. It stays
     * on afterwards (as after a texture), so a following translucent text is blended too.
     */
    private static void blend() {
        GlStateManager.enableBlend();
        GlStateManager.blendFuncSeparate(770, 771, 1, 0);
    }

    @Override
    public void drawText(HudGraphics graphics, StyledText text, int x, int y, int color, boolean shadow) {
        // the font draws an alpha below 4 opaque
        if (text instanceof Text t && (color & 0xFC000000) != 0) {
            blend();
            TextRenderer font = MinecraftClient.getInstance().textRenderer;
            if (t.player == null || !NameFxText.tab(font, t.formatted, t.player, x, y, color, shadow)) {
                font.draw(t.formatted, (float) x, (float) y, color, shadow);
            }
            // the font leaves the colour of the last characters
            GlStateManager.color(1f, 1f, 1f, 1f);
        }
    }

    @Override
    public void drawHead(HudGraphics graphics, UUID player, int x, int y, int size, int alpha) {
        var handler = MinecraftClient.getInstance().getNetworkHandler();
        PlayerListEntry entry = handler == null ? null : handler.getPlayerListEntry(player);
        Identifier skin = entry == null ? DefaultSkinHelper.getTexture(player) : entry.getSkinTexture();
        GuiGraphics g = ((McHudGraphics) graphics).graphics();
        blend();
        g.setColor(1f, 1f, 1f, alpha / 255f);
        g.blit(skin, x, y, size, size, 8f, 8f, 8, 8, 64, 64);
        g.blit(skin, x, y, size, size, 40f, 8f, 8, 8, 64, 64);
        g.setColor(1f, 1f, 1f, 1f);
    }
}
