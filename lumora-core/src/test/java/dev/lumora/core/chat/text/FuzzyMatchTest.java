package dev.lumora.core.chat.text;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FuzzyMatchTest {
    private static final List<String> COMMANDS = List.of("advancement", "ban", "ban-ip", "clear", "clone", "difficulty", "effect",
            "enchant", "fill", "gamemode", "gamemodecreative", "gamerule", "give", "help", "kick", "kill", "msg", "particle", "say",
            "setblock", "spawnpoint", "stop", "summon", "teleport", "time", "title", "tp", "weather", "whitelist", "worldborder");
    private static final List<String> ITEMS = List.of("minecraft:diamond", "minecraft:diamond_sword", "minecraft:golden_sword",
            "minecraft:stone", "minecraft:sandstone", "minecraft:redstone", "minecraft:stone_sword", "minecraft:wooden_door");

    private static List<String> rank(String typed) {
        return FuzzyMatch.rank(typed, COMMANDS, 10);
    }

    @Test
    void plainPrefixesComeFirst() {
        assertEquals(List.of("gamemode", "gamerule", "gamemodecreative"), rank("game").subList(0, 3), "shorter names first");
        assertEquals("tp", rank("t").get(0));
        assertEquals("tp", rank("tp").get(0), "not teleport, which only fits with gaps");
        assertTrue(rank("tp").contains("teleport"));
        assertEquals("kill", rank("kill").get(0));
        assertEquals("give", rank("GIVE").get(0), "upper case does not matter");
    }

    @Test
    void gapsAreForgiven() {
        assertEquals("gamemodecreative", rank("gmc").get(0));
        assertEquals("gamemode", rank("gmd").get(0));
        assertTrue(rank("wborder").contains("worldborder"));
        assertEquals("minecraft:diamond_sword", FuzzyMatch.rank("dsword", ITEMS, 5).get(0));
    }

    @Test
    void typosAreForgiven() {
        assertEquals("gamemode", rank("gamemdoe").get(0), "two letters swapped");
        assertEquals("gamemode", rank("gamemod").get(0));
        assertEquals("weather", rank("waether").get(0));
        assertEquals("teleport", rank("telport").get(0), "a letter missing");
        assertEquals("teleport", rank("telleport").get(0), "a letter too much");
        assertEquals("difficulty", rank("dificullty").get(0), "two typos in a long word");
        assertEquals(1, FuzzyMatch.distance("gamemdoe", "gamemode"), "swapped neighbours are one typo");
    }

    @Test
    void theNameWithoutMinecraftIsEnough() {
        assertEquals(List.of("minecraft:stone", "minecraft:stone_sword"), FuzzyMatch.rank("stone", ITEMS, 10).subList(0, 2),
                "names that start with it before those that only contain it");
        assertEquals("minecraft:stone", FuzzyMatch.rank("minecraft:sto", ITEMS, 10).get(0));
        assertTrue(FuzzyMatch.rank("sword", ITEMS, 10).containsAll(
                List.of("minecraft:diamond_sword", "minecraft:golden_sword", "minecraft:stone_sword")));
    }

    @Test
    void nothingSenseless() {
        assertEquals(List.of(), rank("xyz"));
        assertEquals(List.of(), rank("qqqq"));
        assertFalse(rank("tp").contains("stop"), "the first letter has to start a word");
        assertFalse(rank("p").contains("stop"), "one letter only from the start of a word");
        assertFalse(rank("sey").contains("say"), "a typo in a very short word says nothing");
        assertFalse(rank("weather").contains("whitelist"));
        assertEquals(List.of(), rank("this is a whole sentence and surely no command name at all"));
        assertEquals(0, FuzzyMatch.score("a", null));
        assertEquals(0, FuzzyMatch.score("a", ""));
    }

    @Test
    void anEmptyTextKeepsTheOrderAndTheLimitHolds() {
        assertEquals(List.of("b", "a", "c"), FuzzyMatch.rank("", List.of("b", "a", "b", "c"), 10), "every name once");
        assertEquals(List.of("b", "a"), FuzzyMatch.rank(null, List.of("b", "a", "c"), 2));
        assertEquals(2, FuzzyMatch.rank("ga", COMMANDS, 2).size());
    }
}
