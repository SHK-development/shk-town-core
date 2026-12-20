package kr.shkworld.shktown.config.workbench;

import kr.shkworld.shktown.core.workbench.BenchSlots;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BenchConfigTest {
    private static YamlConfiguration yaml(String text) {
        var yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(text);
        } catch (org.bukkit.configuration.InvalidConfigurationException e) {
            throw new IllegalStateException(e);
        }
        return yaml;
    }

    @Test
    void missingSectionMeansNoBenchScreens() {
        assertSame(BenchConfig.NONE, BenchConfig.load(yaml("tick-interval: 2\n")));
        assertTrue(BenchConfig.NONE.kind("cooking_oven").isEmpty());
    }

    @Test
    void readsStationsAndItems() {
        var config = BenchConfig.load(yaml("""
                cooking-benches:
                  coal-item: 'a:coal'
                  bowl-item: 'a:bowl'
                  stations:
                    oven: furnace
                    stove: Assembly
                """));
        assertEquals("a:coal", config.coalItem());
        assertEquals("a:bowl", config.bowlItem());
        assertEquals(BenchSlots.Kind.FURNACE, config.kind("oven").orElseThrow());
        assertEquals(BenchSlots.Kind.ASSEMBLY, config.kind("stove").orElseThrow(), "대소문자를 가리지 않는다");
        assertTrue(config.kind("board").isEmpty());
    }

    @Test
    void rejectsUnknownKindAndMissingItems() {
        assertThrows(IllegalArgumentException.class, () -> BenchConfig.load(yaml("""
                cooking-benches:
                  coal-item: 'a:coal'
                  bowl-item: 'a:bowl'
                  stations: {oven: chest}
                """)));
        assertThrows(IllegalArgumentException.class, () -> BenchConfig.load(yaml("""
                cooking-benches:
                  stations: {oven: furnace}
                """)));
    }
}
