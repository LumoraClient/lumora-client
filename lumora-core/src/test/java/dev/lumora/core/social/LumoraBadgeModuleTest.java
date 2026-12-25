package dev.lumora.core.social;

import com.google.gson.JsonParser;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.render.NameTags;
import dev.lumora.social.model.Rank;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LumoraBadgeModuleTest {
    @Test
    void ownBadgeAndBothPlacesAreOnByDefault() {
        LumoraBadgeModule m = new LumoraBadgeModule(() -> null, () -> null);
        m.settings(new SettingsGroup("test."));
        assertTrue(m.own.get(), "players see their own badge without looking for the setting");
        assertTrue(m.aboveHead.get());
        assertTrue(m.tabList.get());
        assertTrue(m.ranks.get());
        assertTrue(m.share.get());
        // nobody known yet (not connected): no badge for a stranger
        assertTrue(m.icon(UUID.randomUUID(), NameTags.Place.TAB_LIST).isEmpty());
    }

    @Test
    void theStarStaysAndTheRankFollowsIt() {
        assertEquals(LumoraBadgeModule.BADGE, Ranks.withStar(Rank.USER), "a normal user has the star alone");
        assertNull(Ranks.alone(Rank.USER));
        Set<String> glyphs = new HashSet<>();
        for (Rank r : Rank.values()) {
            if (!r.shown()) {
                continue;
            }
            NameTags.Icon icon = Ranks.withStar(r);
            assertEquals(LumoraBadgeModule.GLYPH + Ranks.alone(r).glyph(), icon.glyph());
            assertEquals(LumoraBadgeModule.FALLBACK + " " + Ranks.alone(r).fallback(), icon.fallback());
            assertEquals(LumoraBadgeModule.COLOR, icon.color(), "the textures keep their own colors");
            assertTrue(glyphs.add(icon.glyph()) && glyphs.add(icon.fallback()), "every rank has its own symbol");
            assertNotEquals("●", Ranks.symbol(r), "a known symbol");
        }
    }

    @Test
    void theBadgeFontHasAGlyphForEveryRank() throws Exception {
        String chars;
        try (InputStream in = getClass().getResourceAsStream("/assets/lumora/font/badge.json")) {
            StringBuilder s = new StringBuilder();
            JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("providers")
                    .forEach(p -> p.getAsJsonObject().getAsJsonArray("chars").forEach(c -> s.append(c.getAsString())));
            chars = s.toString();
        }
        for (Rank r : Rank.values()) {
            for (char c : Ranks.withStar(r).glyph().toCharArray()) {
                assertTrue(chars.indexOf(c) >= 0, r + " needs U+" + Integer.toHexString(c));
            }
        }
    }
}
