package kr.shkworld.shktown.config.cooking;

import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.Recipe;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** 2단계 조리대(도마·믹싱볼 클릭 조리 COOK-REQ-010, 취사용 스토브 COOK-REQ-012)의 배포 설정. */
class CookingActiveStationsTest {
    private static final String BOWL = "shktown:crafting_ceramic_bowl"; // 도자기그릇 (ITEM_050, 12-18 빈 그릇 통합)
    private static final String COAL = "shktown:mining_coal";

    private static YamlConfiguration bundled(String name) {
        var stream = Objects.requireNonNull(CookingActiveStationsTest.class.getResourceAsStream("/" + name), name);
        return YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    private static WorkbenchConfig workbench(CookingConfig cooking) {
        return WorkbenchConfig.load(bundled("workbench.yml")).withRecipes("cooking", cooking.stationRecipes());
    }

    private static Set<Recipe> at(CookingConfig cooking, String station) {
        var ids = cooking.stationRecipes().getOrDefault(station, Set.of());
        return cooking.profession().recipes().stream().filter(r -> ids.contains(r.id())).collect(Collectors.toSet());
    }

    @Test
    void cuttingBoardAndMixingBowlAreFiveClickStationsFromPreGrade2() {
        var cooking = CookingConfig.load(bundled("cooking.yml"));
        var config = workbench(cooking);
        for (var id : Set.of("cooking_cutting_board", "cooking_mixing_bowl")) {
            var station = config.station(id).orElseThrow().station();
            assertTrue(station.clickCooking(), id);
            assertEquals(5, station.activeClicks(), id + " 5번째 좌클릭에 판정 (COOK-REQ-010)");
            var recipes = at(cooking, id);
            assertFalse(recipes.isEmpty(), id);
            recipes.forEach(r -> {
                assertTrue(r.enabled(), r.id());
                assertTrue(r.unlockRank() <= ProfessionalGrade.PRE_GRADE_2.number(),
                        r.id() + " 준2급 이상부터 연다 (등급 번호는 작을수록 높다)");
                assertTrue(station.offers(r), r.id());
            });
        }
    }

    @Test
    void stoveIsATimedStationWithOneBowlAndNoCoal() {
        var cooking = CookingConfig.load(bundled("cooking.yml"));
        var config = workbench(cooking);
        var stove = config.station("cooking_stove").orElseThrow().station();
        assertFalse(stove.clickCooking(), "스토브는 시간제다");
        var recipes = at(cooking, "cooking_stove");
        assertEquals(15, recipes.size());
        for (var r : recipes) {
            assertEquals(ProfessionalGrade.GRADE_2.number(), r.unlockRank(), r.id() + " 2급부터");
            assertEquals(1, r.inputs().get(BOWL), r.id() + " 새 도자기그릇 1개");
            assertFalse(r.inputs().containsKey(COAL), r.id() + " 석탄 없음");
            assertEquals(1, r.outputs().size(), r.id());
            assertEquals(1, r.outputs().values().iterator().next(), r.id() + " 산출은 항상 1");
            assertTrue(r.inputs().size() >= 3 && r.inputs().size() <= 4, r.id() + " 메인 + 곁들임 1~2 + 그릇");
            assertTrue(stove.offers(r), r.id());
        }
        // 2급은 6초(COOK-REQ-011), 7초 기본값은 레시피 데이터
        var any = recipes.iterator().next();
        assertEquals(120, stove.cycleTicks(cooking.profession().seconds(ProfessionalGrade.GRADE_2, any)));
    }

    @Test
    void stoveReturnsTheBowlsAttachedToMainAndSide() {
        var cooking = CookingConfig.load(bundled("cooking.yml"));
        var all = cooking.profession().recipes();
        // 그릇이 붙어 나오는 재료 = 그릇을 쓰는 레시피의 결과물
        var bowlProducts = all.stream().filter(r -> r.inputs().containsKey(BOWL))
                .flatMap(r -> r.outputs().keySet().stream()).collect(Collectors.toSet());
        int withReturn = 0;
        for (var r : at(cooking, "cooking_stove")) {
            int expected = (int) r.inputs().keySet().stream().filter(bowlProducts::contains).count();
            assertEquals(expected == 0 ? Map.of() : Map.of(BOWL, expected), r.returns(), r.id() + " 반환 그릇 수");
            assertTrue(r.returns().getOrDefault(BOWL, 0) <= 2, r.id());
            if (expected > 0) {
                withReturn++;
            }
            // 새 그릇 1개는 재료로 소모되어 정식에 붙고, 반환은 그와 별개다
            assertEquals(1, r.inputs().get(BOWL), r.id());
        }
        assertEquals(12, withReturn, "15개 중 12개 정식에 반환 그릇이 있다");
        // 반환은 스토브 레시피에만 있다
        var stoveIds = cooking.stationRecipes().get("cooking_stove");
        all.stream().filter(r -> !r.returns().isEmpty()).forEach(r -> assertTrue(stoveIds.contains(r.id()), r.id()));
    }
}
