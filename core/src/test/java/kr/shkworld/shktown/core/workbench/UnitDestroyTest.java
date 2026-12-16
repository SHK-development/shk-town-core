package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;

/** 목공·제련 개정(D-007): 실패 시 투입 재료 개당 독립 20% 파괴, 나머지 80%는 그대로 남는다. */
class UnitDestroyTest {
    private static Recipe steel(double unitDestroy) {
        var inputs = new LinkedHashMap<String, Integer>();
        inputs.put("coal", 4);
        inputs.put("copper", 1);
        inputs.put("iron", 1);
        inputs.put("aluminum", 1);
        return new Recipe("steel", "강철주괴", "smelting", 5, inputs, Map.of("steel", 1), 5, 90, 5, 0, List.of(), 0,
                Optional.empty(), true, List.of(), unitDestroy);
    }

    private static RandomGenerator fixed(double... values) {
        var queue = new ArrayList<Double>();
        Arrays.stream(values).forEach(queue::add);
        return new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new UnsupportedOperationException();
            }

            @Override
            public double nextDouble() {
                return queue.removeFirst();
            }
        };
    }

    @Test
    void eachInputUnitIsRolledOnceOnFailure() {
        // 성공 판정 0.95 (90% 실패), 이어서 석탄 4개·구리·철·알루미늄 순서로 1개씩: 석탄 2개와 철만 20% 안쪽
        var outcome = CraftRoll.roll(steel(20), 90, fixed(0.95, 0.1, 0.5, 0.19, 0.9, 0.3, 0.05, 0.2));
        var failure = assertInstanceOf(CraftRoll.Outcome.Failure.class, outcome);
        assertEquals(Map.of("coal", 2, "iron", 1), failure.destroy(), "0.2는 20% 경계 밖(반환)");
    }

    @Test
    void successConsumesNothingExtraAndDoesNotRollUnits() {
        assertInstanceOf(CraftRoll.Outcome.Success.class, CraftRoll.roll(steel(20), 90, fixed(0.5)));
    }

    @Test
    void averageLossIsTwentyPercentOfInputs() {
        var recipe = steel(20);
        var random = new SplittableRandom(11);
        long lost = 0;
        int failures = 0;
        for (int i = 0; i < 20_000; i++) {
            if (CraftRoll.roll(recipe, 0, random) instanceof CraftRoll.Outcome.Failure failure) {
                failures++;
                lost += failure.destroy().values().stream().mapToInt(Integer::intValue).sum();
            }
        }
        assertEquals(20_000, failures);
        assertEquals(7 * 0.2, (double) lost / failures, 0.03, "재료 7개 중 평균 1.4개 파괴");
    }

    @Test
    void unitDestroyCannotBeMixedWithFailureListsOrBeOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> steel(101));
        assertThrows(IllegalArgumentException.class, () -> steel(-1));
        assertThrows(IllegalArgumentException.class, () -> new Recipe("x", "x", "smelting", 5, Map.of("a", 1),
                Map.of("b", 1), 5, 50, 1, 0, List.of(new Recipe.FailureRule(100, Map.of("a", 1))), 0, Optional.empty(),
                true, List.of(), 20));
    }
}
