package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;

class WorkbenchEngineTest {
    private static final Recipe COPPER = new Recipe("copper_ingot", "구리주괴", "smelting", 5,
            Map.of("coal", 2, "copper_ore", 1), Map.of("copper_ingot", 1), 5, 70, 2, 0,
            List.of(new Recipe.FailureRule(70, Map.of("coal", 1)), new Recipe.FailureRule(30, Map.of("copper_ore", 1))),
            0, Optional.empty(), true);
    private static final Station FURNACE = new Station("furnace", "공용 용광로", "smelting", 0, Recipe.ANY_RANK, 0, 1,
            Set.of());

    /** 정해진 값을 차례로 돌려주는 난수원 ([0,1)). */
    private static RandomGenerator sequence(double... values) {
        return new RandomGenerator() {
            int next;

            @Override
            public long nextLong() {
                throw new UnsupportedOperationException();
            }

            @Override
            public double nextDouble() {
                return values[next++];
            }
        };
    }

    @Test
    void successRateAddsGradeAndStationBonusAndIsClamped() {
        assertEquals(71, CraftRoll.successRate(COPPER, 1, FURNACE));
        var improved = new Station("improved", null, "smelting", 0, 3, 50, 1, Set.of());
        assertEquals(100, CraftRoll.successRate(COPPER, 1, improved));
    }

    @Test
    void rollPicksSuccessThenFailureRuleByCumulativeChance() {
        assertInstanceOf(CraftRoll.Outcome.Success.class, CraftRoll.roll(COPPER, 70, sequence(0.699)));
        assertEquals(new CraftRoll.Outcome.Failure(Map.of("coal", 1)), CraftRoll.roll(COPPER, 70, sequence(0.70, 0.699)));
        assertEquals(new CraftRoll.Outcome.Failure(Map.of("copper_ore", 1)),
                CraftRoll.roll(COPPER, 70, sequence(0.70, 0.70)));
    }

    @Test
    void failureWithoutMatchingRuleDestroysNothing() {
        var lenient = new Recipe("clay", null, "smelting", Recipe.ANY_RANK, Map.of("coal", 4, "mud", 1),
                Map.of("clay", 2), 5, 70, 0, 0, List.of(new Recipe.FailureRule(70, Map.of("coal", 1))), 0,
                Optional.empty(), true);
        assertEquals(new CraftRoll.Outcome.Failure(Map.of()), CraftRoll.roll(lenient, 70, sequence(0.9, 0.8)));
        assertTrue(lenient.unlockedFor(5));
    }

    @Test
    void invalidRecipesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Recipe("x", null, "p", 5, Map.of("a", 1), Map.of("b", 1),
                5, 70, 0, 0, List.of(new Recipe.FailureRule(60, Map.of()), new Recipe.FailureRule(50, Map.of())), 0,
                Optional.empty(), true), "확률 합 100 초과");
        assertThrows(IllegalArgumentException.class, () -> new Recipe("x", null, "p", 5, Map.of("a", 1), Map.of("b", 1),
                5, 70, 0, 0, List.of(new Recipe.FailureRule(50, Map.of("a", 2))), 0, Optional.empty(), true),
                "재료보다 많이 파괴");
        assertThrows(IllegalArgumentException.class, () -> new Recipe("x", null, "p", 5, Map.of("a", 1), Map.of("b", 1),
                0, 70, 0, 0, List.of(), 0, Optional.empty(), true), "생산 시간 0");
    }

    @Test
    void unlockAndStationRankUseLowerNumberIsHigherGrade() {
        assertTrue(COPPER.unlockedFor(5));
        assertTrue(COPPER.unlockedFor(3));
        var steel = new Recipe("steel", null, "smelting", 3, Map.of("a", 1), Map.of("b", 1), 5, 70, 5, 0, List.of(), 0,
                Optional.empty(), true);
        assertFalse(steel.unlockedFor(4), "준2급은 2급 레시피 불가");
        var improved = new Station("improved", null, "woodworking", 0, 3, 0, 1, Set.of());
        assertFalse(improved.usableBy(4));
        assertTrue(improved.usableBy(3));
        assertTrue(FURNACE.offers(COPPER));
        assertFalse(new Station("w", null, "woodworking", 0, Recipe.ANY_RANK, 0, 1, Set.of()).offers(COPPER));
    }

    @Test
    void productionCompletesCyclesAndStopDiscardsPartialProgress() {
        var production = new Production();
        production.select(COPPER, FURNACE.cycleTicks(COPPER));
        assertEquals(100, production.cycleTicks());
        assertFalse(production.advance(2), "시작 전에는 진행하지 않음");
        production.start();
        for (int i = 0; i < 49; i++) {
            assertFalse(production.advance(2));
        }
        assertEquals(0.98, production.progress(), 1e-9);
        assertTrue(production.advance(2));
        production.completeCycle(true);
        assertEquals(1, production.produced());
        assertEquals(0, production.progress());
        production.advance(40);
        production.stop(StopReason.NO_MATERIALS);
        assertEquals(Production.State.STOPPED, production.state());
        assertEquals(Optional.of(StopReason.NO_MATERIALS), production.reason());
        assertEquals(0, production.elapsedTicks(), "진행 중이던 주기는 버린다");
        assertThrows(IllegalStateException.class, () -> {
            production.start();
            production.select(COPPER, 10);
        });
    }

    @Test
    void refusedStartKeepsReasonWithoutTouchingRunningProduction() {
        var production = new Production();
        production.select(COPPER, 10);
        production.refuse(StopReason.NO_SPACE);
        assertEquals(Production.State.STOPPED, production.state());
        assertEquals(Optional.of(StopReason.NO_SPACE), production.reason(), "화면이 거부 이유를 표시할 수 있다");
        production.start();
        production.refuse(StopReason.NO_MATERIALS);
        assertEquals(Production.State.RUNNING, production.state(), "진행 중이면 거부 기록으로 멈추지 않는다");
        assertEquals(Optional.empty(), production.reason());
    }

    @Test
    void stationSpeedShortensCycle() {
        var fast = new Station("fast", null, "smelting", 0, Recipe.ANY_RANK, 0, 2, Set.of());
        assertEquals(50, fast.cycleTicks(COPPER));
    }
}
