package dev.lumora.api.tablist;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * One entry of the tab list. Servers also add entries that are no players (NPCs, lines of text).
 *
 * @param id          UUID of the profile
 * @param name        name of the profile ({@code Notch}; for text lines of servers often random or empty characters)
 * @param displayName the text Minecraft shows: name set by the server, or the name with the prefix, suffix and colour of
 *                    the team. Without the icons of addons and of the Lumora Badge
 * @param ping        latency in milliseconds; 0 or less when unknown
 * @param gameMode    game mode, as far as the server tells it
 * @param team        internal name of the scoreboard team, or empty without one
 * @param teamName    display name of the team; empty without one
 * @param teamColor   RGB colour of the team; empty without a team or colour
 * @param score       value of the objective the server shows in the tab list (points, or hearts as a number), if any
 * @param icon        what other addons show after the name of this player in the tab list (see
 *                    {@link dev.lumora.api.render.NameTags}): the icon, e.g. the speaker of a voice chat, and since 1.15.0
 *                    behind it their short texts ({@code NameTags.Decorator.note}), or only the texts without an icon
 * @param lumora      the player plays with Lumora right now, as far as the player lets others see it
 * @since 1.14.0
 */
public record TabPlayer(UUID id, String name, StyledText displayName, int ping, GameMode gameMode, String team,
                        Optional<StyledText> teamName, OptionalInt teamColor, Optional<StyledText> score,
                        Optional<StyledText> icon, boolean lumora) {
    /** Game mode of a player. */
    public enum GameMode { SURVIVAL, CREATIVE, ADVENTURE, SPECTATOR, UNKNOWN }
}
