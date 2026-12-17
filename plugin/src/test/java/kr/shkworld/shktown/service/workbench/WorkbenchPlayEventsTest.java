package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.core.alpha.PlayEvent;
import kr.shkworld.shktown.core.workbench.StopReason;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 알파 기록 craft_stop 세부 (alpha-data.md): 레시피와 이유가 잘리지 않고 조회 SQL이 ':'로 나눌 수 있다. */
class WorkbenchPlayEventsTest {
    private static final List<String> PROFESSIONS = List.of("woodworking", "smelting", "crafting", "recycling", "cooking");

    @Test
    void stopDetailIsRecipeAndLowercaseReason() {
        assertEquals("cooking_bread:no_materials", WorkbenchEngine.stopDetail("cooking_bread", StopReason.NO_MATERIALS));
        assertEquals("aluminum_plate:no_money", WorkbenchEngine.stopDetail("aluminum_plate", StopReason.NO_MONEY));
        assertEquals("cooking_bread:locked", WorkbenchEngine.detail("cooking_bread", WorkbenchEngine.LOCKED));
    }

    @Test
    void everyShippedRecipeFitsWithTheLongestReason() throws IOException {
        var longest = Arrays.stream(StopReason.values()).max((a, b) -> a.name().length() - b.name().length()).orElseThrow();
        assertTrue(longest.name().length() >= WorkbenchEngine.LOCKED.length(), "잠김(locked)보다 긴 이유로 검사한다");
        int recipes = 0;
        for (var profession : PROFESSIONS) {
            var yaml = YamlConfiguration.loadConfiguration(Files.newBufferedReader(
                    Path.of("src/main/resources/" + profession + ".yml"), StandardCharsets.UTF_8));
            var section = yaml.getConfigurationSection("recipes");
            assertTrue(section != null, profession);
            for (var id : section.getKeys(false)) {
                recipes++;
                var detail = WorkbenchEngine.stopDetail(id, longest);
                assertTrue(detail.length() <= PlayEvent.MAX_DETAIL, detail + " 길이 " + detail.length());
                assertFalse(id.contains(":"), "레시피 ID에 ':'가 있으면 조회 SQL이 이유를 잘못 나눈다: " + id);
            }
        }
        assertTrue(recipes > 100, "출하 레시피를 읽었다: " + recipes);
    }
}
