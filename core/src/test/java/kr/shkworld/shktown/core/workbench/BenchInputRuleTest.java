package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 진행 중에 재료 칸이 바뀌었을 때의 규칙 (COOK-REQ-011): 진행 시간만 잃고 재료·판정은 건드리지 않는다. */
class BenchInputRuleTest {
    private static Recipe recipe(String id) {
        return new Recipe(id, id, "cooking", 3, Map.of("a", 1, "coal", 1), Map.of("out", 1), 7, 70, 2, 1, List.of(), 0,
                Optional.empty(), true);
    }

    private static final Recipe CARROT = recipe("carrot");
    private static final Recipe CORN = recipe("corn");
    private static final long CYCLE = 140;

    private static BenchDiagnosis ready(Recipe r) {
        return new BenchDiagnosis.Ready(r);
    }

    /** 규칙이 정한 계획을 진행 상태에 적용한다 (화면·엔진이 하는 일과 같은 순서). */
    private static void apply(Production production, BenchInputRule.Plan plan) {
        if (plan.stop()) {
            production.stop(StopReason.STOPPED);
        }
        plan.select().ifPresent(r -> production.select(r, CYCLE));
        if (plan.start()) {
            production.start();
        }
    }

    private static Production running(Recipe recipe, long elapsed) {
        var production = new Production();
        production.select(recipe, CYCLE);
        production.start();
        production.advance(elapsed);
        return production;
    }

    @Test
    void sameRecipeStillMatchingKeepsTheProgress() {
        var production = running(CARROT, 60);
        var plan = BenchInputRule.plan(ready(CARROT), production.recipe(), true);
        assertEquals(BenchInputRule.Plan.NONE, plan);
        apply(production, plan);
        assertEquals(60, production.elapsedTicks(), "재료를 더 넣어도 진행이 처음으로 돌아가지 않는다");
        assertEquals(Production.State.RUNNING, production.state());
    }

    @Test
    void differentRecipeMatchingRestartsWithTheNewOne() {
        var production = running(CARROT, 60);
        var plan = BenchInputRule.plan(ready(CORN), production.recipe(), true);
        assertTrue(plan.stop());
        assertEquals(Optional.of(CORN), plan.select());
        assertTrue(plan.start());
        apply(production, plan); // select는 RUNNING이면 예외이므로 stop이 먼저여야 한다
        assertEquals("corn", production.recipe().orElseThrow().id());
        assertEquals(0, production.elapsedTicks());
        assertEquals(Production.State.RUNNING, production.state());
        assertEquals(0, production.produced() + production.failed(), "재료를 소모하거나 실패 판정을 하지 않는다");
    }

    @Test
    void noLongerMatchingStopsAndDropsOnlyTheProgress() {
        for (var diagnosis : List.<BenchDiagnosis>of(new BenchDiagnosis.Empty(), new BenchDiagnosis.NoRecipe(),
                new BenchDiagnosis.NeedMore(CARROT, Map.of("coal", 1)), new BenchDiagnosis.Surplus(CARROT, Set.of("x")),
                new BenchDiagnosis.Locked(CARROT))) {
            var production = running(CARROT, 100);
            var plan = BenchInputRule.plan(diagnosis, production.recipe(), true);
            assertTrue(plan.stop(), diagnosis.toString());
            assertFalse(plan.start());
            apply(production, plan);
            assertEquals(Production.State.STOPPED, production.state());
            assertEquals(0, production.elapsedTicks());
            assertEquals(0, production.produced());
            assertEquals(0, production.failed(), "중간에 멈춰도 실패로 세지 않는다");
        }
    }

    @Test
    void idleBenchStartsWhenARecipeBecomesReady() {
        var production = new Production();
        var plan = BenchInputRule.plan(ready(CARROT), production.recipe(), false);
        assertFalse(plan.stop());
        assertEquals(Optional.of(CARROT), plan.select());
        assertTrue(plan.start());
        apply(production, plan);
        assertEquals(Production.State.RUNNING, production.state());
    }

    @Test
    void stoppedBenchWithTheSameRecipeRestartsWithoutReselecting() {
        var production = running(CARROT, 30);
        production.stop(StopReason.NO_SPACE);
        var plan = BenchInputRule.plan(ready(CARROT), production.recipe(), false);
        assertEquals(Optional.empty(), plan.select(), "이미 고른 레시피는 다시 고르지 않는다 (집계를 지키지 않기 위해)");
        assertTrue(plan.start());
        apply(production, plan);
        assertEquals(Production.State.RUNNING, production.state());
    }

    @Test
    void idleBenchIgnoresUnmatchedChanges() {
        var production = new Production();
        assertEquals(BenchInputRule.Plan.NONE,
                BenchInputRule.plan(new BenchDiagnosis.NoRecipe(), production.recipe(), false));
        assertEquals(BenchInputRule.Plan.NONE, BenchInputRule.plan(new BenchDiagnosis.Empty(), production.recipe(), false));
    }
}
