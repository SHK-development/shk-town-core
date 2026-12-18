package kr.shkworld.shktown.config.cooking;

import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.CraftRoll;
import kr.shkworld.shktown.core.workbench.Recipe;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** 배포되는 cooking.yml이 읽히고 요리 기획서(COOK-REQ)·종합표 수치와 맞는지. 설정 오타로 요리가 꺼지는 것을 막는다. */
class CookingConfigTest {
    private static final String COAL = "shktown:mining_coal";
    private static final String BOWL = "shktown:crafting_ceramic_bowl"; // 도자기그릇 (ITEM_050, 12-18 빈 그릇 통합)
    private static final Set<String> ALL_STATIONS = Set.of("cooking_oven", "cooking_pan", "cooking_pot", "cooking_blender",
            "cooking_cutting_board", "cooking_mixing_bowl", "cooking_stove");
    private static final Set<String> STAGE_ONE = Set.of("cooking_oven", "cooking_pan", "cooking_pot", "cooking_blender");

    private static YamlConfiguration bundled(String name) {
        var stream = Objects.requireNonNull(CookingConfigTest.class.getResourceAsStream("/" + name), name);
        return YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    private static CookingConfig cooking() {
        return CookingConfig.load(bundled("cooking.yml"));
    }

    private static Recipe recipe(CookingConfig config, String id) {
        return config.profession().recipe(id).orElseThrow(() -> new AssertionError("레시피 없음: " + id));
    }

    @Test
    void licenseAndPromotionsMatchPlan() {
        var profession = cooking().profession();
        assertEquals("요리", profession.name());
        assertEquals("shktown:cooking_license", profession.certificateItem());
        var purchase = profession.purchase().orElseThrow();
        assertEquals(10_000_000, purchase.price());
        assertEquals(Map.of("shktown:woodworking_lumber_c", 50, "shktown:smelting_iron_ingot", 50), purchase.materials());
        // COOK-REQ-002: 4,000 / 10,000 XP, 각 10,000,000원, 2급 경험치통 20,000
        assertEquals(4_000, profession.promotions().get(ProfessionalGrade.GRADE_3).xp());
        assertEquals(10_000_000, profession.promotions().get(ProfessionalGrade.GRADE_3).price());
        assertEquals(10_000, profession.promotions().get(ProfessionalGrade.PRE_GRADE_2).xp());
        assertEquals(10_000_000, profession.promotions().get(ProfessionalGrade.PRE_GRADE_2).price());
        assertNull(profession.promotions().get(ProfessionalGrade.GRADE_2), "2급 이후 승급은 기획 미정");
        assertEquals(20_000, profession.experienceLimit().get(ProfessionalGrade.GRADE_2));
    }

    @Test
    void cycleTimeShrinksWithGrade() {
        var config = cooking();
        var pot = recipe(config, "steamed_potato");
        // COOK-REQ-011: 기본 7초, 준2급 6.5초, 2급 6초
        assertEquals(7.0, config.profession().seconds(ProfessionalGrade.GRADE_3, pot));
        assertEquals(6.5, config.profession().seconds(ProfessionalGrade.PRE_GRADE_2, pot));
        assertEquals(6.0, config.profession().seconds(ProfessionalGrade.GRADE_2, pot));
        var station = WorkbenchConfig.load(bundled("workbench.yml")).station("cooking_pot").orElseThrow().station();
        assertEquals(140, station.cycleTicks(config.profession().seconds(ProfessionalGrade.GRADE_3, pot)));
        assertEquals(130, station.cycleTicks(config.profession().seconds(ProfessionalGrade.PRE_GRADE_2, pot)));
        assertEquals(120, station.cycleTicks(config.profession().seconds(ProfessionalGrade.GRADE_2, pot)));
    }

    @Test
    void recipeTableHasEveryRowOfTheSummarySheet() {
        var recipes = cooking().profession().recipes();
        // 종합표 01 음식 75 + 02 음료 9(생수 제외) + 03 손질·가공 33
        assertEquals(117, recipes.size());
        assertEquals(117, recipes.stream().filter(Recipe::enabled).count(), "2단계 조리대 레시피까지 모두 켜져 있다");
        recipes.forEach(r -> {
            assertEquals(70, r.successRate(), r.id() + " 성공률 (COOK-REQ-020)");
            assertEquals(20, r.unitDestroy(), r.id() + " 실패 시 낱개별 파괴 (COOK-REQ-020)");
            assertEquals(7.0, r.seconds(), r.id() + " 기본 시간");
            assertEquals(1, r.failureXp(), r.id() + " 실패 경험치 (COOK-REQ-022)");
            assertFalse(r.outputs().isEmpty(), r.id());
        });
    }

    @Test
    void fuelAndBowlsFollowTheSheet() {
        var config = cooking();
        // 콩죽: 한 번에 3개, 그릇 3 + 석탄 3 (COOK-REQ-021)
        var porridge = recipe(config, "bean_porridge");
        assertEquals(Map.of("shktown:cooking_bean_porridge", 3), porridge.outputs());
        assertEquals(Map.of("shktown:soybean", 4, "shktown:facility_water", 2, BOWL, 3, COAL, 3), porridge.inputs());
        assertEquals(2, porridge.successXp());
        assertEquals("cooking_pot", config.food("bean_porridge").orElseThrow().station());
        // 일반 구이는 그릇 없이 석탄 1
        assertEquals(Map.of("shktown:farming_carrot", 1, COAL, 1), recipe(config, "grilled_carrot").inputs());
        // 믹서기는 석탄을 쓰지 않는다 (COOK-REQ-011)
        config.foods().forEach((id, food) -> {
            if (food.station().equals("cooking_blender")) {
                assertFalse(recipe(config, id).inputs().containsKey(COAL), id + " 믹서기는 석탄 없음");
            }
            if (!food.station().equals("cooking_blender") && STAGE_ONE.contains(food.station())) {
                assertTrue(recipe(config, id).inputs().containsKey(COAL), id + " 오븐·프라이팬·냄비는 석탄");
            }
        });
        // 석탄·그릇 개수는 산출 개수와 같다
        config.profession().recipes().stream().filter(r -> STAGE_ONE.contains(config.foods().get(r.id()).station())).forEach(r -> {
            int made = r.outputs().values().stream().mapToInt(Integer::intValue).sum();
            if (r.inputs().containsKey(BOWL)) {
                assertEquals(made, r.inputs().get(BOWL), r.id() + " 그릇");
            }
            if (r.inputs().containsKey(COAL)) {
                assertEquals(made, r.inputs().get(COAL), r.id() + " 석탄");
            }
        });
    }

    @Test
    void experienceSeparatesPrepFromFinishedDishes() {
        var config = cooking();
        assertEquals(1, recipe(config, "steamed_corn_kernels").successXp(), "중간 가공 +1");
        assertEquals(2, recipe(config, "steamed_potato").successXp(), "완성 음식 +2");
        assertEquals(2, recipe(config, "tomato_juice").successXp(), "음료 +2");
    }

    @Test
    void unlockGradesAndStationsFollowTheSheet() {
        var config = cooking();
        assertEquals(ProfessionalGrade.GRADE_3.number(), recipe(config, "steamed_potato").unlockRank());
        assertEquals(ProfessionalGrade.PRE_GRADE_2.number(), recipe(config, "soymilk").unlockRank());
        assertEquals(ProfessionalGrade.GRADE_2.number(), recipe(config, "health_soymilk_shake").unlockRank());
        assertEquals(ALL_STATIONS, config.activeStations());
        var food = config.food("health_juice").orElseThrow();
        assertEquals("cooking_blender", food.station());
        assertEquals(1, food.buffs().size());
        assertEquals(10, food.buffs().get(0).minutes());
        assertEquals(24, config.food("carp_braised_beans").orElseThrow().buffs().get(0).uses());
        assertEquals(-5, config.food("grilled_carrot").orElseThrow().thirst());
        assertTrue(recipe(config, "salmon_veggie_set").enabled(), "취사용 스토브 레시피도 켜져 있다 (COOK-REQ-012)");
    }

    @Test
    void everyCookedIngredientIsProducedByARecipe() {
        var config = cooking();
        var produced = config.profession().recipes().stream().flatMap(r -> r.outputs().keySet().stream())
                .collect(Collectors.toSet());
        var missing = new HashSet<String>();
        config.profession().recipes().forEach(r -> r.inputs().keySet().stream()
                .filter(item -> item.startsWith("shktown:cooking_") && !item.equals(BOWL) && !produced.contains(item))
                .forEach(missing::add));
        assertEquals(Set.of(), missing, "레시피 재료인데 만드는 레시피가 없는 요리 아이템");
    }

    @Test
    void bundledWorkbenchSplitsRecipesByStation() {
        var config = cooking();
        var workbench = WorkbenchConfig.load(bundled("workbench.yml")).withRecipes("cooking", config.stationRecipes());
        for (var station : STAGE_ONE) {
            assertTrue(workbench.station(station).isPresent(), station);
        }
        var oven = workbench.station("cooking_oven").orElseThrow().station();
        assertTrue(oven.offers(recipe(config, "bread")));
        assertFalse(oven.offers(recipe(config, "steamed_potato")), "냄비 레시피는 오븐에서 만들 수 없다");
        assertTrue(workbench.station("cooking_blender").orElseThrow().station().offers(recipe(config, "tomato_juice")));
        assertTrue(workbench.warnings().isEmpty(), workbench.warnings().toString());
    }

    @Test
    void failedCookingDestroysCoalAndBowlsPerPiece() {
        // 실패 30%, 실패 시 낱개별 20%: 콩죽(석탄 3·그릇 3·콩 4·물 2)을 많이 돌려 비율을 본다 (고정 시드)
        var porridge = recipe(cooking(), "bean_porridge");
        var random = new Random(20261217);
        int trials = 40_000, successes = 0, failures = 0, coalLost = 0, bowlsLost = 0;
        for (int i = 0; i < trials; i++) {
            var outcome = CraftRoll.roll(porridge, porridge.successRate(), random);
            if (outcome instanceof CraftRoll.Outcome.Failure failure) {
                failures++;
                coalLost += failure.destroy().getOrDefault(COAL, 0);
                bowlsLost += failure.destroy().getOrDefault(BOWL, 0);
            } else {
                successes++;
            }
        }
        assertEquals(0.70, successes / (double) trials, 0.01);
        assertEquals(0.20, coalLost / (3.0 * failures), 0.01, "실패 시 석탄도 낱개별 20% 파괴");
        assertEquals(0.20, bowlsLost / (3.0 * failures), 0.01, "실패 시 그릇도 낱개별 20% 파괴");
    }

    @Test
    void recipeDefaultsAreOverriddenByTheRecipeItself() {
        var yaml = new YamlConfiguration();
        yaml.set("certificate-item", "shktown:cooking_license");
        yaml.set("recipe-defaults.seconds", 7);
        yaml.set("recipe-defaults.success-rate", 70);
        for (var id : new String[]{"a", "b"}) {
            yaml.set("recipes." + id + ".station", "cooking_pot");
            yaml.set("recipes." + id + ".inputs.shktown:farming_potato", 1);
            yaml.set("recipes." + id + ".outputs.shktown:cooking_steamed_potato", 1);
        }
        yaml.set("recipes.b.seconds", 3);
        var config = CookingConfig.load(yaml);
        assertEquals(7.0, recipe(config, "a").seconds());
        assertEquals(3.0, recipe(config, "b").seconds());
        assertEquals(70.0, recipe(config, "a").successRate());
    }

    @Test
    void brokenCookingConfigIsRejectedWithThePath() {
        assertBroken("station", yaml -> yaml.set("recipes.a.station", "pot"));
        assertBroken("station", yaml -> yaml.set("recipes.a.station", null));
        assertBroken("buffs[1].minutes", yaml -> yaml.set("recipes.a.buffs",
                java.util.List.of(java.util.Map.of("id", "extra_wood_35", "minutes", 0))));
        assertBroken("buffs[1].id", yaml -> yaml.set("recipes.a.buffs", java.util.List.of(java.util.Map.of("minutes", 5))));
        assertBroken("알 수 없는 키", yaml -> yaml.set("recipes.a.buffs",
                java.util.List.of(java.util.Map.of("id", "extra_wood_35", "minute", 5))));
        assertBroken("uses", yaml -> yaml.set("recipes.a.buffs",
                java.util.List.of(java.util.Map.of("id", "extra_farm_35", "minutes", 5, "uses", 0))));
        assertBroken("두 번", yaml -> yaml.set("recipes.a.buffs", java.util.List.of(
                java.util.Map.of("id", "extra_wood_35", "minutes", 5), java.util.Map.of("id", "extra_wood_35", "minutes", 6))));
        assertBroken("buff-minutes", yaml -> yaml.set("recipes.a.buff-minutes", 5));
        assertBroken("eating.bowl-return-percent", yaml -> yaml.set("eating.bowl-return-percent", 101));
        assertBroken("grade-seconds", yaml -> yaml.set("grade-seconds.grade_2", 0));
        assertBroken("experience-limit", yaml -> yaml.set("experience-limit.grade_2", 0));
        assertBroken("hunger", yaml -> yaml.set("recipes.a.hunger", 1.5));
    }

    private static void assertBroken(String expectedInMessage, java.util.function.Consumer<YamlConfiguration> breaker) {
        var yaml = new YamlConfiguration();
        yaml.set("certificate-item", "shktown:cooking_license");
        yaml.set("recipes.a.station", "cooking_pot");
        yaml.set("recipes.a.inputs.shktown:farming_potato", 1);
        yaml.set("recipes.a.outputs.shktown:cooking_steamed_potato", 1);
        breaker.accept(yaml);
        var error = assertThrows(IllegalArgumentException.class, () -> CookingConfig.load(yaml));
        assertTrue(error.getMessage().contains(expectedInMessage), error.getMessage());
    }
}
