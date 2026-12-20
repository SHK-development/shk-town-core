package kr.shkworld.shktown.config.workbench;

import kr.shkworld.shktown.config.cooking.CookingConfig;
import kr.shkworld.shktown.core.workbench.BenchDiagnosis;
import kr.shkworld.shktown.core.workbench.BenchSlots;
import kr.shkworld.shktown.core.workbench.Recipe;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 배포 설정(workbench.yml·cooking.yml)으로 만든 요리 조리대 화면이 모든 레시피를 담을 수 있는지 (COOK-REQ-011·012). */
class CookingBenchBundledTest {
    private static YamlConfiguration bundled(String name) {
        var stream = Objects.requireNonNull(CookingBenchBundledTest.class.getResourceAsStream("/" + name), name);
        return YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    private static final CookingConfig COOKING = CookingConfig.load(bundled("cooking.yml"));
    private static final BenchConfig BENCH = BenchConfig.load(bundled("workbench.yml"));

    private static List<Recipe> recipes(String station) {
        var ids = COOKING.stationRecipes().getOrDefault(station, java.util.Set.of());
        return COOKING.profession().recipes().stream().filter(r -> ids.contains(r.id())).collect(Collectors.toList());
    }

    private static BenchSlots.Rules rules(String station) {
        return BenchSlots.forRecipes(BENCH.kind(station).orElseThrow(), recipes(station), BENCH.coalItem(), BENCH.bowlItem());
    }

    @Test
    void benchStationsAreTheFiveTimedCookingStations() {
        assertEquals(java.util.Set.of("cooking_oven", "cooking_pan", "cooking_pot", "cooking_blender", "cooking_stove"),
                BENCH.stations().keySet());
        assertEquals(BenchSlots.Kind.ASSEMBLY, BENCH.kind("cooking_stove").orElseThrow());
        for (var id : List.of("cooking_oven", "cooking_pan", "cooking_pot", "cooking_blender")) {
            assertEquals(BenchSlots.Kind.FURNACE, BENCH.kind(id).orElseThrow(), id);
        }
        BENCH.stations().keySet().forEach(id -> assertFalse(recipes(id).isEmpty(), id + " 레시피 없음"));
    }

    @Test
    void clickStationsKeepTheirOwnFlow() {
        assertTrue(BENCH.kind("cooking_cutting_board").isEmpty(), "도마는 클릭 조리 (COOK-REQ-010)");
        assertTrue(BENCH.kind("cooking_mixing_bowl").isEmpty());
    }

    @Test
    void coalAndBowlMatchTheCookingConfig() {
        assertEquals(COOKING.eating().bowlItem(), BENCH.bowlItem(), "그릇 아이템이 cooking.yml과 달라지면 안 된다");
    }

    @Test
    void everyRecipeFitsItsStationLayoutAndCanBeSelectedByItsOwnIngredients() {
        for (var station : BENCH.stations().keySet()) {
            var rules = rules(station);
            var slots = rules.slots();
            var all = recipes(station);
            for (var recipe : all) {
                for (var id : recipe.inputs().keySet()) {
                    assertFalse(rules.slotsAccepting(id).isEmpty(), station + " " + recipe.id() + ": " + id + "을(를) 놓을 칸이 없다");
                }
                long ingredients = recipe.inputs().keySet().stream().filter(id -> rules.slots().role(
                        rules.slotsAccepting(id).get(0)) == BenchSlots.Role.INGREDIENT).count();
                assertTrue(ingredients <= slots.ingredients().size(), station + " " + recipe.id() + " 재료 칸 부족");
                var diagnosis = BenchDiagnosis.diagnose(all, recipe.inputs(), r -> true);
                var ready = assertInstanceOf(BenchDiagnosis.Ready.class, diagnosis, station + " " + recipe.id());
                assertEquals(recipe.inputs().keySet(), ready.recipe().inputs().keySet(),
                        station + " " + recipe.id() + ": 같은 재료 조합을 다른 레시피가 가로챈다");
            }
        }
    }

    @Test
    void coalSlotExistsOnlyWhereRecipesUseCoal() {
        for (var station : List.of("cooking_oven", "cooking_pan", "cooking_pot")) {
            assertTrue(rules(station).slots().hasFuel(), station + " 석탄 칸");
        }
        assertFalse(rules("cooking_blender").slots().hasFuel(), "믹서기는 석탄을 쓰지 않는다");
        assertTrue(recipes("cooking_blender").stream().noneMatch(r -> r.inputs().containsKey(BENCH.coalItem())));
    }

    @Test
    void stoveHasOneBowlSlotAndTwoResultSlots() {
        var slots = rules("cooking_stove").slots();
        assertEquals(BenchSlots.Role.BOWL, slots.role(BenchSlots.FUEL));
        assertEquals(2, slots.results().size(), "완성 세트와 돌려받는 그릇");
        assertTrue(recipes("cooking_stove").stream().anyMatch(r -> !r.returns().isEmpty()), "그릇을 돌려주는 정식이 있다");
    }
}
