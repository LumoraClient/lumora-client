package dev.lumora.voice.render;

import dev.lumora.api.render.TextureRef;
import dev.lumora.voice.VoiceConfig;

/**
 * Colored tag with the voice chat a player is connected with, shown behind the {@link NameTagState} icon
 * (name tag and tab list) and in the voice HUD: a glyph of the font {@link NameTagState#FONT} and the same
 * picture as a texture. Versions without custom fonts (1.8.9, 1.12.2) show the text of {@link #textKey()}.
 */
public enum ServiceBadge {
    /** Simple Voice Chat: teal. */
    SIMPLE("\uE006", "simple", 28),
    /** Plasmo Voice: violet. */
    PLASMO("\uE007", "plasmo", 54),
    /** Laby Voice: blue. */
    LABY("\uE008", "laby", 36);

    /** Height of every texture in pixels; drawn half as high, like the icons next to names. */
    public static final int TEXTURE_HEIGHT = 16;

    private final String glyph, textKey;
    private final TextureRef texture;
    private final int textureWidth;

    ServiceBadge(String glyph, String name, int textureWidth) {
        this.glyph = glyph; this.textureWidth = textureWidth;
        texture = new TextureRef("lumoravoice", "textures/icon/service_" + name + ".png");
        textKey = "lumoravoice.service." + name + ".tag";
    }

    /** The badge of a voice service; {@code null} for {@link VoiceConfig.Service#AUTO} (no service known yet) and {@code null}. */
    public static ServiceBadge of(VoiceConfig.Service service) {
        if (service == null) return null;
        return switch (service) { case AUTO -> null; case SIMPLE_VOICE_CHAT -> SIMPLE; case PLASMO_VOICE -> PLASMO; case LABY -> LABY; };
    }

    /** Character of {@link NameTagState#FONT}. */
    public String glyph() { return glyph; }

    /** The badge as a texture, {@link #textureWidth()} x {@link #TEXTURE_HEIGHT} pixels. */
    public TextureRef texture() { return texture; }

    /** Texture width in pixels. */
    public int textureWidth() { return textureWidth; }

    /** Width on screen in GUI pixels (two texture pixels per GUI pixel). */
    public int width() { return textureWidth / 2; }

    /** Height on screen in GUI pixels. */
    public int height() { return TEXTURE_HEIGHT / 2; }

    /** Language key of the short name. */
    public String textKey() { return textKey; }
}
