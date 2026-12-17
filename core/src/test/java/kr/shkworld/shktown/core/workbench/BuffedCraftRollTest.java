package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;

/** 파괴 방지 버프 (COOK-REQ-042): 기존 낱개 파괴 확률에서 차감, 하한 0%, 낱개 판정 유지. */
class BuffedCraftRollTest {
    private static Recipe steel(double unitDestroy) {
        var inputs = new LinkedHashMap<String, Integer>();
        inputs.put("coal", 4);
        inputs.put("iron", 1);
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
    void protectionLowersEachUnitsDestroyChance() {
        // 20% - 5%p = 15%: 0.17은 기존이면 파괴(0.17<0.2)지만 방지가 있으면 반환
        var failure = assertInstanceOf(CraftRoll.Outcome.Failure.class,
                CraftRoll.roll(steel(20), 90, 5, fixed(0.95, 0.14, 0.17, 0.5, 0.5, 0.149)));
        assertEquals(Map.of("coal", 1, "iron", 1), failure.destroy(), "낱개 판정은 그대로: 0.14 석탄 1개, 마지막 철만 0.149 < 0.15");
    }

    @Test
    void zeroProtectionMatchesTheExistingRoll() {
        var rolls = new double[]{0.95, 0.1, 0.5, 0.19, 0.9, 0.05};
        assertEquals(CraftRoll.roll(steel(20), 90, fixed(rolls)), CraftRoll.roll(steel(20), 90, 0, fixed(rolls)));
    }

    @Test
    void protectionAtOrAboveDestroyChanceKeepsEverythingWithoutRolling() {
        // 성공 판정 한 번(0.95 = 실패)만 뽑고 낱개 판정은 하지 않는다: 큐에 하나뿐이라 더 뽑으면 예외
        var failure = assertInstanceOf(CraftRoll.Outcome.Failure.class, CraftRoll.roll(steel(20), 90, 25, fixed(0.95)));
        assertTrue(failure.destroy().isEmpty(), "하한 0%: 아무것도 파괴되지 않는다");
    }

    @Test
    void protectionDoesNotTouchSuccessOrFailureTables() {
        var table = new Recipe("r", "r", "smelting", 5, Map.of("a", 2), Map.of("b", 1), 5, 90, 5, 0,
                List.of(new Recipe.FailureRule(100, Map.of("a", 1))), 0, Optional.empty(), true);
        var failure = assertInstanceOf(CraftRoll.Outcome.Failure.class, CraftRoll.roll(table, 90, 50, fixed(0.95, 0.5)));
        assertEquals(Map.of("a", 1), failure.destroy(), "실패표(unitDestroy 0) 레시피는 방지의 영향이 없다");
        assertInstanceOf(CraftRoll.Outcome.Success.class, CraftRoll.roll(steel(20), 90, 25, fixed(0.5)));
    }
}
