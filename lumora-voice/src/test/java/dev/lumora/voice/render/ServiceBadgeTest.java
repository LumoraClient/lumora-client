package dev.lumora.voice.render;

import dev.lumora.voice.VoiceConfig;
import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import static org.junit.jupiter.api.Assertions.*;

/** The voice chat badges match the font and the textures in the jar. */
class ServiceBadgeTest {
    private static String font() throws IOException {
        try (var in = ServiceBadge.class.getResourceAsStream("/assets/lumoravoice/font/nametags.json")) {
            assertNotNull(in, "nametags.json");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test void everyServiceExceptAutoHasItsBadge() {
        assertNull(ServiceBadge.of(null));
        assertNull(ServiceBadge.of(VoiceConfig.Service.AUTO));
        assertEquals(ServiceBadge.SIMPLE, ServiceBadge.of(VoiceConfig.Service.SIMPLE_VOICE_CHAT));
        assertEquals(ServiceBadge.PLASMO, ServiceBadge.of(VoiceConfig.Service.PLASMO_VOICE));
        assertEquals(ServiceBadge.LABY, ServiceBadge.of(VoiceConfig.Service.LABY));
    }

    @Test void glyphsAreDistinctAndInTheFontOnce() throws IOException {
        String font = font();
        var glyphs = new HashSet<String>();
        for (var state : NameTagState.values()) glyphs.add(state.glyph());
        for (var badge : ServiceBadge.values()) {
            String glyph = badge.glyph();
            assertEquals(1, glyph.length(), badge + " is one character");
            assertTrue(glyphs.add(glyph), badge + " shares its glyph");
            assertEquals(1, font.chars().filter(c -> c == glyph.charAt(0)).count(), badge + " in nametags.json");
            // the font names textures relative to textures/
            String file = badge.texture().namespace() + ":" + badge.texture().path().substring("textures/".length());
            String provider = font.lines().filter(line -> line.contains(glyph)).findFirst().orElseThrow();
            assertTrue(provider.contains('"' + file + '"'), badge + " draws " + file);
        }
    }

    @Test void texturesHaveTheDeclaredSize() throws IOException {
        for (var badge : ServiceBadge.values()) {
            String path = "/assets/" + badge.texture().namespace() + "/" + badge.texture().path();
            try (var in = ServiceBadge.class.getResourceAsStream(path)) {
                assertNotNull(in, path);
                var image = ImageIO.read(in);
                assertEquals(16, image.getHeight(), path);
                assertEquals(badge.textureWidth(), image.getWidth(), path);
                assertEquals(badge.width() * 2, image.getWidth(), path + " has a whole GUI width");
            }
        }
    }
}
