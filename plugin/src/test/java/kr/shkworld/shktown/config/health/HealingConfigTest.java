package kr.shkworld.shktown.config.health;

import kr.shkworld.shktown.core.health.HealRule;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** healing.yml: health.yml heals와 CraftEngine 아이템 연결, 사용 시간(기획서 4·8·4초), 잘못된 값 거부. */
class HealingConfigTest {
    private static final Map<String, HealRule> HEALS = Map.of(
            "bandage", new HealRule(0.7, 20, 10),
            "first_aid_kit", new HealRule(0.7, 40, 10),
            "syringe", new HealRule(1.0, 60, 0),
            "ems_syringe", new HealRule(1.0, -1, 0));

    private static YamlConfiguration read(String name) throws IOException {
        return YamlConfiguration.loadConfiguration(
                Files.newBufferedReader(Path.of("src/main/resources/" + name), StandardCharsets.UTF_8));
    }

    @Test
    void shippedFileLinksEveryHealRuleToAnItem() throws IOException {
        var healthRules = HealthConfig.load(read("health.yml")).rules();
        var config = HealingConfig.load(read("healing.yml"), healthRules.heals(), healthRules.max());
        assertEquals(healthRules.heals().keySet(), config.itemIds().keySet(), "heals의 모든 회복 수단에 아이템이 있다");
        assertEquals(4, config.rules().kind("bandage").orElseThrow().useSeconds());
        assertEquals(8, config.rules().kind("first_aid_kit").orElseThrow().useSeconds());
        assertEquals(4, config.rules().kind("syringe").orElseThrow().useSeconds());
        assertEquals(4, config.rules().kind("ems_syringe").orElseThrow().useSeconds(), "기획서 4장 확정값");
        assertEquals(java.util.Set.of("ems_syringe"), config.medicOnly(), "119 주사기는 구급대원 전용 (PM 2026-12-18)");
        assertEquals(0.7, config.slow(), 1e-9);
        assertEquals("bandage", config.kindOf("shktown:crafting_bandage").orElseThrow());
        assertEquals("first_aid_kit", config.kindOf("shktown:medical_first_aid_kit").orElseThrow());
        assertEquals("syringe", config.kindOf("shktown:crafting_syringe").orElseThrow());
        assertEquals("ems_syringe", config.kindOf("shktown:medical_syringe_119").orElseThrow());
        assertTrue(config.kindOf("shktown:food_bread").isEmpty());
        assertTrue(config.kindOf("").isEmpty());
    }

    @Test
    void rejectsUnknownHealRuleDuplicateItemAndBadValues() {
        assertThrows(IllegalArgumentException.class, () -> load("items:\n  potion: {item: 'a:b', use-seconds: 4}\n"));
        assertThrows(IllegalArgumentException.class, () -> load("items:\n  bandage: {item: 'a:b', use-seconds: 0}\n"));
        assertThrows(IllegalArgumentException.class, () -> load("items:\n  bandage: {use-seconds: 4}\n"));
        assertThrows(IllegalArgumentException.class, () -> load("items:\n  bandage: {item: 'a:b', use-seconds: 4}\n"
                + "  syringe: {item: 'a:b', use-seconds: 4}\n"));
        assertThrows(IllegalArgumentException.class, () -> load("use-slow: 1.0\nitems:\n  bandage: {item: 'a:b', use-seconds: 4}\n"));
        assertThrows(IllegalArgumentException.class, () -> load("use-slow: 0.7\n"));
    }

    private static HealingConfig load(String text) throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return HealingConfig.load(yaml, HEALS, 100);
    }
}
