package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** 올려놓은 재료로 레시피를 고르고, 안 될 때 이유를 알려 주는 진단 (COOK-REQ-011·012). */
class BenchDiagnosisTest {
    private static final String COAL = "coal";

    private static Recipe recipe(String id, int rank, Map<String, Integer> inputs) {
        return new Recipe(id, id + "-name", "cooking", rank, inputs, Map.of("out_" + id, 1), 7, 70, 2, 1, List.of(), 0,
                Optional.empty(), true);
    }

    /** 입력 순서를 지키는 맵 (안내 문구가 레시피 재료 순서를 따르는지 확인한다). */
    private static Map<String, Integer> of(Object... pairs) {
        var map = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], (Integer) pairs[i + 1]);
        }
        return map;
    }

    private static final Recipe CARROT = recipe("grilled_carrot", 3, of("carrot", 1, COAL, 1));
    private static final Recipe SOUP = recipe("soup", 3, of("tomato", 2, "water", 1, COAL, 1));
    private static final Recipe STEAK = recipe("steak", 2, of("beef", 1, "salt", 1, COAL, 1)); // 2급부터
    private static final List<Recipe> ALL = List.of(CARROT, SOUP, STEAK);
    private static final Predicate<Recipe> GRADE_3 = r -> r.unlockRank() >= 3; // 번호가 클수록 낮은 등급

    private static BenchDiagnosis diagnose(Map<String, Integer> provided) {
        return BenchDiagnosis.diagnose(ALL, provided, GRADE_3);
    }

    @Test
    void nothingPlacedIsEmpty() {
        assertInstanceOf(BenchDiagnosis.Empty.class, diagnose(Map.of()));
        assertInstanceOf(BenchDiagnosis.Empty.class, diagnose(of("carrot", 0)), "0개는 없는 것");
    }

    @Test
    void sameKindsAndEnoughAmountIsReady() {
        var d = assertInstanceOf(BenchDiagnosis.Ready.class, diagnose(of("carrot", 1, COAL, 1)));
        assertEquals("grilled_carrot", d.recipe().id());
        assertInstanceOf(BenchDiagnosis.Ready.class, diagnose(of("carrot", 5, COAL, 3)), "남는 수량은 다음 회차");
    }

    @Test
    void missingCoalIsReportedAsTheOnlyMissingItem() {
        var d = assertInstanceOf(BenchDiagnosis.NeedMore.class, diagnose(of("carrot", 1)));
        assertEquals("grilled_carrot", d.recipe().id());
        assertEquals(Map.of(COAL, 1), d.missing());
    }

    @Test
    void shortQuantityReportsHowManyMore() {
        var d = assertInstanceOf(BenchDiagnosis.NeedMore.class, diagnose(of("tomato", 1, "water", 1, COAL, 1)));
        assertEquals("soup", d.recipe().id());
        assertEquals(Map.of("tomato", 1), d.missing());
    }

    @Test
    void closestRecipeIsTheOneMissingTheFewestItems() {
        var d = assertInstanceOf(BenchDiagnosis.NeedMore.class, diagnose(of(COAL, 1)));
        assertEquals("grilled_carrot", d.recipe().id(), "석탄만 올렸다면 가장 적게 모자란 레시피를 알려 준다");
        assertEquals(Map.of("carrot", 1), d.missing());
    }

    @Test
    void lockedRecipeIsReportedAsLockedNotAsMissingItems() {
        var matched = assertInstanceOf(BenchDiagnosis.Locked.class, diagnose(of("beef", 1, "salt", 1, COAL, 1)));
        assertEquals("steak", matched.recipe().id());
        var partial = assertInstanceOf(BenchDiagnosis.Locked.class, diagnose(of("beef", 1)),
                "재료가 모자란 잠긴 레시피는 재료를 더 넣으라고 안내하지 않는다");
        assertEquals("steak", partial.recipe().id());
    }

    @Test
    void extraKindWhoseRemovalMakesARecipeIsSurplus() {
        var d = assertInstanceOf(BenchDiagnosis.Surplus.class, diagnose(of("carrot", 1, COAL, 1, "salt", 1)));
        assertEquals("grilled_carrot", d.recipe().id());
        assertEquals(Set.of("salt"), d.extra());
    }

    @Test
    void unrelatedIngredientsHaveNoRecipe() {
        assertInstanceOf(BenchDiagnosis.NoRecipe.class, diagnose(of("carrot", 1, "beef", 1)));
        assertInstanceOf(BenchDiagnosis.NoRecipe.class, diagnose(of("rock", 3)));
    }

    @Test
    void disabledRecipeIsNeverSuggested() {
        var off = new Recipe("off", "off", "cooking", 3, of("corn", 1, COAL, 1), Map.of("o", 1), 7, 70, 2, 1, List.of(), 0,
                Optional.empty(), false);
        assertInstanceOf(BenchDiagnosis.NoRecipe.class,
                BenchDiagnosis.diagnose(List.of(off), of("corn", 1, COAL, 1), r -> true));
        assertInstanceOf(BenchDiagnosis.NoRecipe.class, BenchDiagnosis.diagnose(List.of(off), of("corn", 1), r -> true));
    }
}
