package dev.lumora.client.api;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.render.NameTags;
import dev.lumora.api.tablist.StyledText;
import dev.lumora.api.tablist.TabPlayer;
import dev.lumora.client.compat.GuiGraphics;
import dev.lumora.client.mixin.PlayerTabOverlayAccessor;
import dev.lumora.client.render.NameTagIcons;
import dev.lumora.core.tablist.TabListPlatform;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.level.GameType;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Predicate;

/** Minecraft 1.16.5 implementation of {@link TabListPlatform}. */
final class McTabList implements TabListPlatform {
    /** Display slot of the tab list. */
    private static final int LIST_SLOT = 0;

    /** Text with its visual order and width, worked out once. */
    private static final class Text implements StyledText {
        private final FormattedCharSequence order;
        private final int width;
        private String plain;
        /** Set for the name of a player: animated anew every time it is drawn (cosmetics). */
        private Component name;
        private UUID player;

        Text(FormattedCharSequence order) {
            this.order = order;
            this.width = Minecraft.getInstance().font.width(order);
        }

        Text(Component name, UUID player) {
            this(name.getVisualOrderText());
            this.name = name;
            this.player = player;
        }

        FormattedCharSequence now() {
            return player == null || dev.lumora.core.cosmetics.Cosmetics.nameEffect(player) == null ? order
                    : dev.lumora.client.render.NameFxText.tab(name, player).getVisualOrderText();
        }

        @Override
        public int width() {
            return width;
        }

        @Override
        public String plain() {
            if (plain == null) {
                StringBuilder s = new StringBuilder();
                order.accept((at, style, codePoint) -> {
                    s.appendCodePoint(codePoint);
                    return true;
                });
                plain = s.toString();
            }
            return plain;
        }
    }

    private static Text text(Component c) {
        return new Text(c.getVisualOrderText());
    }

    @Override
    public List<TabPlayer> players(Predicate<UUID> lumora) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            return List.of();
        }
        List<PlayerInfo> infos = new ArrayList<>(mc.player.connection.getOnlinePlayers());
        infos.sort(PlayerTabOverlayAccessor.lumora$order());
        Scoreboard scoreboard = mc.level.getScoreboard();
        Objective objective = scoreboard.getDisplayObjective(LIST_SLOT);
        UUID self = mc.player.getUUID();
        List<TabPlayer> out = new ArrayList<>(infos.size());
        for (PlayerInfo info : infos) {
            UUID id = info.getProfile().getId();
            PlayerTeam team = info.getTeam();
            Integer color = team == null ? null : team.getColor().getColor();
            out.add(new TabPlayer(id, info.getProfile().getName(), new Text(mc.gui.getTabList().getNameForDisplay(info), id), info.getLatency(),
                    mode(info.getGameMode()), team == null ? "" : team.getName(),
                    team == null ? Optional.empty() : Optional.of(text(team.getDisplayName())),
                    color == null ? OptionalInt.empty() : OptionalInt.of(color),
                    objective == null ? Optional.empty() : score(scoreboard, objective, info.getProfile().getName()),
                    NameTagIcons.suffix(id, NameTags.Place.TAB_LIST).map(McTabList::text), id.equals(self) || lumora.test(id)));
        }
        return out;
    }

    private static TabPlayer.GameMode mode(GameType type) {
        return switch (type) {
            case SURVIVAL -> TabPlayer.GameMode.SURVIVAL;
            case CREATIVE -> TabPlayer.GameMode.CREATIVE;
            case ADVENTURE -> TabPlayer.GameMode.ADVENTURE;
            case SPECTATOR -> TabPlayer.GameMode.SPECTATOR;
            case null, default -> TabPlayer.GameMode.UNKNOWN;
        };
    }

    /** Asks first: getOrCreatePlayerScore would add a score for every entry. */
    private static Optional<StyledText> score(Scoreboard scoreboard, Objective objective, String name) {
        boolean known = scoreboard.hasPlayerScore(name, objective);
        int value = known ? scoreboard.getOrCreatePlayerScore(name, objective).getScore() : 0;
        if (objective.getRenderType() == ObjectiveCriteria.RenderType.HEARTS) {
            return known ? Optional.of(text(new TextComponent(value + "\u2764").withStyle(ChatFormatting.RED))) : Optional.empty();
        }
        return Optional.of(text(new TextComponent(Integer.toString(value)).withStyle(ChatFormatting.YELLOW)));
    }

    private static List<StyledText> lines(Component text, int maxWidth) {
        if (text == null) {
            return List.of();
        }
        List<StyledText> out = new ArrayList<>();
        for (FormattedCharSequence line : Minecraft.getInstance().font.split(text, Math.max(1, maxWidth))) {
            out.add(new Text(line));
        }
        return out;
    }

    private static PlayerTabOverlayAccessor overlay() {
        return (PlayerTabOverlayAccessor) Minecraft.getInstance().gui.getTabList();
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
        return text(NameTagIcons.component(icon));
    }

    @Override
    public void drawText(HudGraphics graphics, StyledText text, int x, int y, int color, boolean shadow) {
        // the font draws an alpha below 4 opaque
        if (text instanceof Text t && (color & 0xFC000000) != 0) {
            ((McHudGraphics) graphics).graphics().drawString(Minecraft.getInstance().font, t.now(), x, y, color, shadow);
        }
    }

    @Override
    public void drawHead(HudGraphics graphics, UUID player, int x, int y, int size, int alpha) {
        var connection = Minecraft.getInstance().getConnection();
        PlayerInfo info = connection == null ? null : connection.getPlayerInfo(player);
        ResourceLocation skin = info == null ? DefaultPlayerSkin.getDefaultSkin(player) : info.getSkinLocation();
        GuiGraphics g = ((McHudGraphics) graphics).graphics();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        g.setColor(1f, 1f, 1f, alpha / 255f);
        g.blit(skin, x, y, size, size, 8f, 8f, 8, 8, 64, 64);
        g.blit(skin, x, y, size, size, 40f, 8f, 8, 8, 64, 64);
        // blending off again, like after a text or a rectangle
        g.setColor(1f, 1f, 1f, 1f);
        RenderSystem.disableBlend();
    }
}
