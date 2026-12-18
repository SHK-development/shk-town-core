package kr.shkworld.shktown.listener.item;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 옛 아이템 ID 바꾸기 설정 (POL-096 14회차 이행: 요리 빈 그릇 → 도자기그릇). */
class LegacyItemsTest {
    @Test
    void shippedConfigMapsOldBowlToTheBowlCookingUses() throws Exception {
        // 목적: 배포 기본 설정이 옛 요리 그릇을 요리 설정(bowl-item)이 쓰는 그릇으로 바꾼다. 둘이 어긋나면 바꾼 그릇이 쓸모없어진다.
        var resources = Path.of("src/main/resources");
        var config = YamlConfiguration.loadConfiguration(
                Files.newBufferedReader(resources.resolve("config.yml"), StandardCharsets.UTF_8));
        var cooking = YamlConfiguration.loadConfiguration(
                Files.newBufferedReader(resources.resolve("cooking.yml"), StandardCharsets.UTF_8));
        var section = config.getConfigurationSection("legacy-items");
        var legacy = new LinkedHashMap<String, String>();
        for (var key : section.getKeys(false)) {
            legacy.put(key, section.getString(key));
        }
        var renames = LegacyItems.validate(legacy);
        assertEquals(cooking.getString("eating.bowl-item"),
                renames.get("shktown:cooking_bowl"));
        assertEquals("shktown:crafting_ceramic_bowl", renames.get("shktown:cooking_bowl"));
    }

    @Test
    void rejectsSelfBlankAndChainedRenames() {
        // 목적: 자기 자신·빈 ID·연쇄(a→b, b→c)는 바꿀 때마다 결과가 달라지므로 설정 오류로 막는다.
        assertThrows(IllegalArgumentException.class, () -> LegacyItems.validate(Map.of("a", "a")));
        assertThrows(IllegalArgumentException.class, () -> LegacyItems.validate(Map.of("a", " ")));
        assertThrows(IllegalArgumentException.class, () -> LegacyItems.validate(Map.of("a", "b", "b", "c")));
    }
}
