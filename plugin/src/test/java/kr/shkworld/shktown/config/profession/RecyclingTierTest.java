package kr.shkworld.shktown.config.profession;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.Recipe;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 배포되는 recycling.yml이 재활용 2차 기획(docs/specs/production/recycling-tier2.md)의 구조 규칙을 지키는지 확인한다.
 * 개별 수치는 {@link ProfessionConfigTest}가, 여기서는 "별개 아이템 ID·별개 보상표·등급별 규격"과 구매 선행 조건을 본다.
 */
class RecyclingTierTest {
    private static YamlConfiguration bundled() {
        var stream = Objects.requireNonNull(RecyclingTierTest.class.getResourceAsStream("/recycling.yml"));
        return YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    private static ProfessionConfig recycling() {
        return ProfessionConfig.load(LicenseType.RECYCLING, bundled());
    }

    /** 레시피의 대상 아이템 (망치를 뺀 입력). */
    private static String target(Recipe recipe) {
        var items = recipe.inputs().keySet().stream().filter(id -> !id.startsWith("shktown:crafting_hammer_"))
                .collect(Collectors.toList());
        assertEquals(1, items.size(), recipe.id() + ": 대상은 1종이어야 한다");
        assertEquals(1, recipe.inputs().get(items.get(0)), recipe.id() + ": 대상은 1개씩");
        return items.get(0);
    }

    @Test
    void tierSizesAndSpecsMatchPlan() {
        // 목적: 등급별 개수와 규격(망치·시간·XP)이 기획과 같다 (RECY-REQ-001~003). 한 레시피가 다른 등급 규격으로 새면 잡는다.
        var byRank = recycling().recipes().stream().collect(Collectors.groupingBy(Recipe::unlockRank));
        record Spec(int count, String hammer, double seconds, int xp) {}
        var expected = java.util.Map.of(
                ProfessionalGrade.GRADE_3.number(), new Spec(5, "shktown:crafting_hammer_d", 10, 2),
                ProfessionalGrade.PRE_GRADE_2.number(), new Spec(12, "shktown:crafting_hammer_c", 15, 3),
                ProfessionalGrade.GRADE_2.number(), new Spec(8, "shktown:crafting_hammer_b", 20, 5));
        assertEquals(expected.keySet(), byRank.keySet());
        expected.forEach((rank, spec) -> {
            var recipes = byRank.get(rank);
            assertEquals(spec.count(), recipes.size(), "rank " + rank);
            for (var r : recipes) {
                assertTrue(r.inputs().containsKey(spec.hammer()), r.id() + " 망치");
                assertEquals(1, r.inputs().get(spec.hammer()), r.id());
                assertEquals(spec.seconds(), r.seconds(), r.id());
                assertEquals(spec.xp(), r.successXp(), r.id());
                assertEquals(spec.xp(), r.failureXp(), r.id());
            }
        });
    }

    @Test
    void brokenAndNormalItemsAreSeparateAndNeverConvert() {
        // 목적: 고장난 제품(준2급)과 정상 제품(2급)은 아이템 ID와 보상표가 별개이고, 서로 변환되지 않는다 (RECY-REQ-003, 4장).
        var config = recycling();
        var targets = config.recipes().stream().map(RecyclingTierTest::target).collect(Collectors.toList());
        assertEquals(targets.size(), new HashSet<>(targets).size(), "대상 아이템이 두 레시피에 겹치면 안 된다");
        var broken = config.recipes().stream().filter(r -> r.id().startsWith("broken_")).collect(Collectors.toList());
        assertEquals(8, broken.size());
        for (var b : broken) {
            var normal = config.recipe(b.id().substring("broken_".length())).orElseThrow(
                    () -> new AssertionError(b.id() + "에 짝이 되는 정상 제품 레시피가 없다"));
            assertEquals(ProfessionalGrade.PRE_GRADE_2.number(), b.unlockRank(), b.id());
            assertEquals(ProfessionalGrade.GRADE_2.number(), normal.unlockRank(), normal.id());
            assertEquals("shktown:recycling_" + b.id(), target(b));
            assertEquals("shktown:recycling_" + normal.id(), target(normal));
            assertNotEquals(target(b), target(normal), "고장난 제품과 정상 제품은 같은 아이템이 아니다");
            // 보상표는 같은 값을 복사한 것이 아니라 각각 정의된 별개의 표다.
            assertNotEquals(b.rewards(), normal.rewards(), b.id() + " 보상표가 정상 제품과 같다");
            assertTrue(b.successXp() < normal.successXp());
        }
    }

    @Test
    void noRewardIsAnyRecycleTarget() {
        // 목적: 보상으로 대상 아이템(고장난·정상 제품 포함)이 나오면 재활용 고리가 생겨 서로 변환된다. 어떤 보상도 대상이 아니다.
        var config = recycling();
        Set<String> targets = config.recipes().stream().map(RecyclingTierTest::target).collect(Collectors.toSet());
        for (var recipe : config.recipes()) {
            assertFalse(recipe.rewards().isEmpty(), recipe.id());
            for (var reward : recipe.rewards()) {
                assertFalse(targets.contains(reward.item()), recipe.id() + " 보상이 재활용 대상이다: " + reward.item());
                assertFalse(reward.item().startsWith("shktown:recycling_broken_"), recipe.id() + ": 고장난 제품은 보상이 아니다");
            }
            assertTrue(recipe.outputs().isEmpty(), recipe.id() + ": 보상표 방식만 쓴다");
        }
    }

    @Test
    void purchaseRequiresCraftingHistory() {
        // 목적: 재활용 구매는 제작 취득 이력이 선행 조건이다 (RECY-REQ-008, LICENSE-REQ-022). 제작·다른 직업은 선행 조건이 없다.
        assertEquals(java.util.Optional.of(LicenseType.CRAFTING), recycling().purchase().orElseThrow().requiresHistory());
        for (var other : List.of("crafting.yml", "woodworking.yml", "smelting.yml")) {
            var stream = Objects.requireNonNull(RecyclingTierTest.class.getResourceAsStream("/" + other));
            var yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
            var type = LicenseType.byId(other.replace(".yml", "")).orElseThrow();
            assertTrue(ProfessionConfig.load(type, yaml).purchase().orElseThrow().requiresHistory().isEmpty(), other);
        }
    }

    @Test
    void badRequiresHistoryIsRejected() {
        // 실패 경로: 모르는 ID나 생활 라이센스를 선행 조건으로 적으면 조용히 무시하지 않고 설정 오류로 끈다.
        for (var bad : List.of("nonexistent", "mining")) {
            var yaml = bundled();
            yaml.set("license-purchase.requires-history", bad);
            assertThrows(IllegalArgumentException.class, () -> ProfessionConfig.load(LicenseType.RECYCLING, yaml), bad);
        }
    }
}
