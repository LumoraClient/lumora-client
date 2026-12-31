package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.anim.Animation;
import dev.lumora.core.cosmetics.model.GeoModel;

/**
 * What a player shows in an emote that is a game (rock, paper, scissors). It is picked when the emote starts and is
 * part of the id that is sent, so every client knows both players' choices and sees the same winner.
 *
 * @param game    the emote as it is in the menu
 * @param index   each choice beats the one before it, the first one beats the last
 * @param of      number of choices
 * @param model   what the hand holds up
 * @param texture its texture id
 * @param win     what the winner does; after a draw both do what the emote itself says
 * @param lose    what the loser does
 */
public record EmoteChoice(EmoteDefinition game, int index, int of, GeoModel model, String texture, Animation win, Animation lose) {
    /** What this player does against {@code other}. */
    Animation against(EmoteChoice other, Animation draw) {
        return other == null || other.index == index ? draw : (other.index + 1) % of == index ? win : lose;
    }
}
