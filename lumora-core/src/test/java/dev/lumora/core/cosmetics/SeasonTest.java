package dev.lumora.core.cosmetics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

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
            if (d.sparks() != null || d.id().endsWith("2027")) {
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
