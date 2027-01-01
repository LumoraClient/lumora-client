package dev.lumora.core.cosmetics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How the menus sort: a category for every place, and the seasons besides. */
class SeasonTest {
    @Test
    void theCategoryFitsThePlace() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        for (CosmeticDefinition d : r.cosmetics()) {
            CosmeticSlot s = CosmeticSlot.of(d.slot());
            assertNotNull(s, d.id());
            assertEquals(CosmeticCategory.of(s), d.category(), d.id());
        }
    }

    @Test
    void theNewYearSet() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        for (CosmeticDefinition d : r.cosmetics()) {
            if (d.id().startsWith("firework_") || d.id().startsWith("rocket_") || d.id().endsWith("2027")) {
                assertEquals(Season.NEW_YEAR, d.season(), d.id());
            }
        }
        assertEquals(Season.NEW_YEAR, r.emote("light_painting").season());
        assertEquals(Season.CHRISTMAS, r.cosmetic("santa_hat").season());
        assertEquals(Season.HALLOWEEN, r.cosmetic("pumpkin_head").season());
        assertNull(r.cosmetic("top_hat").season());
        for (Season s : Season.values()) {
            assertTrue(r.cosmetics().stream().anyMatch(d -> d.season() == s), "something for " + s);
        }
    }

    /** The two themes: everything is there, with names in both languages and sparks in the colours of every variant. */
    @Test
    void theThemes() throws Exception {
        List<String> warnings = new ArrayList<>();
        CosmeticRegistry r = new CosmeticRegistry(warnings::add);
        r.loadBuiltIn();
        assertEquals(List.of(), warnings);
        Set<String> minecraft = Set.of("gust_aura", "ember_aura", "bat_wings", "spirit_wings", "parrot", "lantern_sprite", "axolotl");
        Set<String> agents = Set.of("wind_blades", "lightning_aura", "sound_aura", "toxic_underglow", "galaxy_wings", "spy_hat", "commander_beret",
                "healing_crystal", "robot_arms", "spy_drone", "blinky", "scamp", "countdown_backpack", "mini_turret", "boom_bot");
        assertEquals(minecraft, ids(r, Season.MINECRAFT));
        assertEquals(agents, ids(r, Season.AGENTS));
        for (CosmeticDefinition d : r.cosmetics()) {
            if (d.season() != Season.MINECRAFT && d.season() != Season.AGENTS) {
                continue;
            }
            assertTrue(d.variants().size() >= 5, d.id());
            for (CosmeticDefinition.Variant v : d.variants()) {
                String sparks = "/assets/" + Fireworks.texture(v.id()).replace(':', '/');
                assertTrue(d.sparks() == null || SeasonTest.class.getResource(sparks) != null, d.id() + " " + sparks);
                String model = "/assets/" + (v.texture() == null ? d.texture() : v.texture()).replace(':', '/');
                assertTrue(d.onlySparks() || SeasonTest.class.getResource(model) != null, d.id() + " " + model);
            }
        }
    }

    private static Set<String> ids(CosmeticRegistry r, Season season) {
        return r.cosmetics().stream().filter(d -> d.season() == season).map(CosmeticDefinition::id).collect(java.util.stream.Collectors.toSet());
    }

    /** Own files keep working with the category names of before; a season can be given, a wrong one is reported. */
    @Test
    void ownCosmetics(@TempDir Path dir) throws Exception {
        assertEquals(CosmeticCategory.HEADWEAR, CosmeticCategory.of("hats", CosmeticSlot.HEAD));
        assertEquals(CosmeticCategory.HEADWEAR, CosmeticCategory.of("accessories", CosmeticSlot.EYES));
        assertEquals(CosmeticCategory.BODYWEAR, CosmeticCategory.of("accessories", CosmeticSlot.WAIST));
        assertEquals(CosmeticCategory.PETS, CosmeticCategory.of("companions", null));
        assertEquals(CosmeticCategory.AURAS, CosmeticCategory.of("Auras", CosmeticSlot.HEAD), "what the file says");
        assertEquals(CosmeticCategory.NAMETAGS, CosmeticCategory.of(null, CosmeticSlot.NAME_STYLE));
        assertEquals(CosmeticCategory.OTHER, CosmeticCategory.of(null, null));
        for (String[] own : new String[][] {{"a", "halloween"}, {"b", "carnival"}}) {
            Files.writeString(Files.createDirectories(dir.resolve("cosmetics/" + own[0])).resolve("cosmetic.json"),
                    "{\"title\": \"T\", \"season\": \"" + own[1] + "\"}");
        }
        List<String> warnings = new ArrayList<>();
        CosmeticRegistry r = new CosmeticRegistry(warnings::add);
        r.loadCustom(dir);
        assertEquals(Season.HALLOWEEN, r.cosmetic("custom:a").season());
        assertNull(r.cosmetic("custom:b").season());
        assertEquals(1, warnings.size(), warnings.toString());
    }
}
