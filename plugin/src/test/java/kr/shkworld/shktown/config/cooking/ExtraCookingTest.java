package kr.shkworld.shktown.config.cooking;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 요리 추가 획득(COOK-REQ-044) 대상 분류: 완성 음식만. 정식·음료·중간 가공은 제외한다. */
class ExtraCookingTest {
    private static CookingConfig cooking() {
        var stream = Objects.requireNonNull(ExtraCookingTest.class.getResourceAsStream("/cooking.yml"));
        return CookingConfig.load(YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8)));
    }

    @Test
    void completedFoodGetsOneMoreOfEachOutputWithCoalAndBowl() {
        var config = cooking();
        var recipe = config.profession().recipe("steamed_corn").orElseThrow(); // 냄비, 성공 XP 2
        var batch = config.extraBatch(recipe).orElseThrow();
        assertEquals(Map.of("shktown:cooking_steamed_corn", 1), batch.outputs(), "같은 음식 1개");
        assertEquals(Map.of("shktown:mining_coal", 1), batch.inputs(), "석탄 1개 (이 레시피엔 그릇 재료가 없다)");
    }

    @Test
    void mealsDrinksAndPrepAreExcluded() {
        var config = cooking();
        for (var recipe : config.profession().recipes()) {
            var station = config.food(recipe.id()).orElseThrow().station();
            var batch = config.extraBatch(recipe);
            boolean finished = Set.of("cooking_oven", "cooking_pan", "cooking_pot").contains(station) && recipe.successXp() >= 2;
            assertEquals(finished, batch.isPresent(), recipe.id() + " @" + station + " xp=" + recipe.successXp());
        }
    }

    @Test
    void extraInputsAreOnlyThoseTheRecipeUses() {
        var config = cooking();
        for (var recipe : config.profession().recipes()) {
            config.extraBatch(recipe).ifPresent(batch -> batch.inputs().forEach((id, amount) -> {
                assertEquals(1, amount, recipe.id());
                assertTrue(recipe.inputs().containsKey(id), recipe.id() + ": 레시피에 없는 재료를 쓰면 안 된다 " + id);
            }));
        }
    }

    @Test
    void bundledConfigClassifiesAtLeastOneFoodAndNoPrepOrMeal() {
        var config = cooking();
        var extraByStation = new java.util.TreeMap<String, Integer>();
        int excluded = 0;
        for (var recipe : config.profession().recipes()) {
            if (config.extraBatch(recipe).isPresent()) {
                extraByStation.merge(config.food(recipe.id()).orElseThrow().station(), 1, Integer::sum);
            } else {
                excluded++;
            }
        }
        // 종합표 xlsx 대조 (QA L2 2026-12-18): 추가 60 (팬 24·냄비 22·오븐 14), 제외 57 (정식 15·음료 9·가공 33)
        assertEquals(Map.of("cooking_oven", 14, "cooking_pan", 24, "cooking_pot", 22), extraByStation);
        assertEquals(57, excluded);
        assertTrue(config.extra().stations().contains("cooking_pot"));
        assertFalse(config.extra().stations().contains("cooking_stove"), "정식 제외");
        assertFalse(config.extra().stations().contains("cooking_blender"), "음료 제외");
    }

    @Test
    void missingSectionMeansNoExtra() {
        var yaml = new YamlConfiguration();
        assertSame(ExtraCooking.NONE, ExtraCooking.load(yaml.getConfigurationSection("extra-cooking")));
    }
}
