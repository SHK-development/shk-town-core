package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;

/** 재활용 보상표 판정 (재활용 기획서 바: 독립 판정, P최종 = min(100, P기본 + B), 판정 성공마다 1개). */
class RewardRollTest {
    /** 고장난 시계(준2급): 고철 80%×3, 구리주괴 5%, 스프링 5%, 톱니바퀴 1%. */
    private static final Recipe BROKEN_CLOCK = new Recipe("broken_clock", "고장난 시계", "recycling", 4,
            Map.of("broken_clock", 1, "hammer_c", 1), Map.of(), 15, 100, 3, 3, List.of(), 100, Optional.empty(), true,
            List.of(new Recipe.Reward("scrap", 80, 3), new Recipe.Reward("copper", 5, 1),
                    new Recipe.Reward("spring", 5, 1), new Recipe.Reward("gear", 1, 1)));

    /** 정해진 값을 차례로 돌려주는 난수원 ([0,1)). 판정 순서 = 보상 순서 × 판정 횟수. */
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
    void anyRewardRateIsTheChanceOfGettingAtLeastOne() {
        // 80%를 세 번, 5% 두 번, 1% 한 번 모두 놓칠 확률의 나머지
        assertEquals(100 * (1 - 0.2 * 0.2 * 0.2 * 0.95 * 0.95 * 0.99), CraftRoll.anyRewardRate(BROKEN_CLOCK, 0), 1e-9);
        assertEquals(100, CraftRoll.anyRewardRate(BROKEN_CLOCK, 20), 1e-9);
    }

    @Test
    void eachRollIsIndependentAndBonusIsAddedToEveryChance() {
        // 준2급 보너스 +1%p: 고철 81%, 구리 6%, 스프링 6%, 톱니 2% (기획서 아 f 예시)
        // 고철 3회 = 0.805(성공) 0.81(실패: 81 미만이 아님) 0.10(성공), 구리 0.059(성공), 스프링 0.06(실패), 톱니 0.019(성공)
        var got = CraftRoll.rollRewards(BROKEN_CLOCK, 1, sequence(0.805, 0.81, 0.10, 0.059, 0.06, 0.019));
        assertEquals(Map.of("scrap", 2, "copper", 1, "gear", 1), got);
    }

    @Test
    void withoutBonusTheSameDrawsFailAtTheEdge() {
        // 보너스 0이면 같은 0.059는 구리 5%를 넘어 실패, 0.019는 톱니 1%를 넘어 실패
        var got = CraftRoll.rollRewards(BROKEN_CLOCK, 0, sequence(0.805, 0.81, 0.10, 0.059, 0.06, 0.019));
        assertEquals(Map.of("scrap", 1), got);
    }

    @Test
    void allRollsFailingMeansNothingAndChanceIsCappedAt100() {
        var none = CraftRoll.rollRewards(BROKEN_CLOCK, 0, sequence(0.99, 0.99, 0.99, 0.99, 0.99, 0.99));
        assertTrue(none.isEmpty(), "모든 판정 실패 = 재활용 실패(결과 없음)");
        // 보너스가 커도 100%를 넘지 않는다: 0.999는 100% 미만이라 성공, 음수 확률도 생기지 않는다
        var all = CraftRoll.rollRewards(BROKEN_CLOCK, 500, sequence(0.999, 0.999, 0.999, 0.999, 0.999, 0.999));
        assertEquals(Map.of("scrap", 3, "copper", 1, "spring", 1, "gear", 1), all);
    }

    @Test
    void maxOutputsSumsRollsPerItemForTheSpaceCheck() {
        assertEquals(Map.of("scrap", 3, "copper", 1, "spring", 1, "gear", 1), BROKEN_CLOCK.maxOutputs());
        var twice = new Recipe("r", null, "recycling", 5, Map.of("x", 1), Map.of(), 10, 100, 2, 2, List.of(), 0,
                Optional.empty(), true, List.of(new Recipe.Reward("a", 50, 2), new Recipe.Reward("a", 10, 1)));
        assertEquals(Map.of("a", 3), twice.maxOutputs());
    }

    @Test
    void invalidRewardTablesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Recipe.Reward("a", 101, 1));
        assertThrows(IllegalArgumentException.class, () -> new Recipe.Reward("a", -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Recipe.Reward("a", 50, 0));
        // 보상표와 고정 결과물·실패 결과를 섞으면 어느 규칙인지 모호하다
        assertThrows(IllegalArgumentException.class, () -> new Recipe("r", null, "recycling", 5, Map.of("x", 1),
                Map.of("y", 1), 10, 100, 2, 2, List.of(), 0, Optional.empty(), true, List.of(new Recipe.Reward("a", 5, 1))));
        assertThrows(IllegalArgumentException.class, () -> new Recipe("r", null, "recycling", 5, Map.of("x", 1),
                Map.of(), 10, 100, 2, 2, List.of(), 0, Optional.empty(), true, List.of()));
    }
}
