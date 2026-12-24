package dev.lumora.voice.lumora;

import dev.lumora.api.render.NameTags;
import dev.lumora.voice.VoiceClient;
import dev.lumora.voice.render.NameTagState;
import dev.lumora.voice.render.ServiceBadge;
import java.util.Optional;
import java.util.UUID;

/**
 * The icon next to a player's name (name tag and tab list): voice status, then a badge for every voice chat the player
 * is connected with. All of it is one text in the font {@link NameTagState#FONT}, drawn white because the pictures have
 * their own colors. Asked every frame for every player, so nothing is looked up that is not shown.
 */
public final class VoiceNameTag {
    private VoiceNameTag() {}

    /** The icon of {@code id} at {@code place}, or empty for none. */
    public static Optional<NameTags.Icon> icon(VoiceClient voice, UUID id, NameTags.Place place) {
        var c = voice.config();
        boolean world = place == NameTags.Place.WORLD;
        if (world ? !c.showNameIcons : !c.showTabIcons) return Optional.empty();
        var state = voice.nameTagState(id);
        if (state == NameTagState.ABSENT) return Optional.empty();
        String glyph = state.glyph(), fallback = state.fallback();
        if (c.showServiceTags) for (var service : voice.services(id)) {
            var badge = ServiceBadge.of(service);
            if (badge == null) continue;
            glyph += badge.glyph(); fallback += " " + voice.shortName(service);
        }
        return Optional.of(new NameTags.Icon(NameTagState.FONT, glyph, state.color(), fallback, world && c.showChannelNames ? subtitle(voice, id) : ""));
    }

    /** The channel under the name, only when it differs from the own channel. */
    private static String subtitle(VoiceClient voice, UUID id) {
        String channel = voice.channelOf(id);
        var channels = voice.channels();
        if (channel.isEmpty() || channels != null && channel.equals(voice.channelName(channels.current()))) return "";
        return "[" + channel + "]";
    }
}
