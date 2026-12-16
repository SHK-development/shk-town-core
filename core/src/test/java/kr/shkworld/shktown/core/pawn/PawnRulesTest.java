package kr.shkworld.shktown.core.pawn;

import kr.shkworld.shktown.core.pawn.PawnRules.Appraisal;
import kr.shkworld.shktown.core.pawn.PawnRules.CashKind;
import kr.shkworld.shktown.core.pawn.PawnRules.Independent;
import kr.shkworld.shktown.core.pawn.PawnRules.Prize;
import kr.shkworld.shktown.core.pawn.PawnRules.Weighted;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;

class PawnRulesTest {
    /** nextDouble이 정해진 순서로 값을 내는 난수. */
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
    void sellListKeepsConfigOrder() {
        // 판매 화면은 prices 순서로 칸을 채운다. 설정 순서가 흐트러지면 기획서와 다른 순서로 보인다 (런타임 20261216-171233).
        var prices = new java.util.LinkedHashMap<String, Long>();
        for (var id : List.of("x:battery", "x:usb", "x:flashlight", "x:clock", "x:powerbank", "x:walkie", "x:phone", "x:camera")) {
            prices.put(id, 1_000L);
        }
        var rules = new PawnRules(prices, Map.of(), Map.of());
        assertEquals(List.copyOf(prices.keySet()), List.copyOf(rules.prices().keySet()));
        assertThrows(UnsupportedOperationException.class, () -> rules.prices().put("x:other", 1L));
    }

    @Test
    void payoutIsEightyPercentRoundedDown() {
        var kind = new CashKind(List.of(new Weighted<>(250_000L, 100)), 80);
        assertEquals(200_000, kind.payout(250_000));
        assertEquals(50_000, kind.fee(250_000));
        assertEquals(7, new CashKind(List.of(new Weighted<>(9L, 100)), 80).payout(9), "원 단위 내림");
    }

    @Test
    void principalIsPickedByCumulativePercent() {
        var kind = new CashKind(List.of(new Weighted<>(100_000L, 20), new Weighted<>(150_000L, 80)), 80);
        assertEquals(100_000, kind.roll(fixed(0.0)));
        assertEquals(100_000, kind.roll(fixed(0.1999)));
        assertEquals(150_000, kind.roll(fixed(0.2)));
        assertEquals(150_000, kind.roll(fixed(0.99999999)));
    }

    @Test
    void tablesMustSumToHundredAndValuesMustBeSane() {
        assertThrows(IllegalArgumentException.class, () -> new CashKind(List.of(new Weighted<>(1L, 99)), 80));
        assertThrows(IllegalArgumentException.class, () -> new CashKind(List.of(new Weighted<>(0L, 100)), 80));
        assertThrows(IllegalArgumentException.class, () -> new CashKind(List.of(new Weighted<>(1L, 100)), 101));
        assertThrows(IllegalArgumentException.class, () -> new Weighted<>(1L, -1));
        assertThrows(IllegalArgumentException.class, () -> new Appraisal(List.of(), 1,
                List.of(new Weighted<>(new Prize("a", 1), 50))));
        assertThrows(IllegalArgumentException.class, () -> new Appraisal(List.of(), 0, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PawnRules(Map.of("a", 0L), Map.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new PawnRules(Map.of("a", 1L),
                Map.of("a", new CashKind(List.of(new Weighted<>(1L, 100)), 80)), Map.of()), "판매와 뒷거래 동시 불가");
    }

    @Test
    void independentPartsRollEachTimeAndDrawsPickFromTheTable() {
        var bag = new Appraisal(List.of(new Independent("can", 60, 3, 1), new Independent("cash", 10, 1, 1)), 0, List.of());
        // 캔 3회: 성공·실패·성공, 현금 1회: 실패
        assertEquals(Map.of("can", 2), bag.roll(fixed(0.1, 0.7, 0.59, 0.5)));
        var medium = new Appraisal(List.of(), 2, List.of(new Weighted<>(new Prize("food", 5), 50),
                new Weighted<>(null, 50)));
        assertEquals(Map.of("food", 10), medium.roll(fixed(0.1, 0.2)), "2회 모두 당첨되면 합친다");
        assertEquals(Map.of(), medium.roll(fixed(0.6, 0.9)), "꽝");
        assertEquals(2, medium.maxKinds());
        assertEquals(List.of("food"), medium.items());
    }

    @Test
    void vinylBagAverageMatchesThePlan() {
        // 절도 기획서 바: 19회 판정, 평균 기대 획득 수량 6.7개
        var bag = new Appraisal(List.of(new Independent("a", 60, 3, 1), new Independent("b", 30, 3, 1),
                new Independent("c", 30, 3, 1), new Independent("d", 20, 3, 1), new Independent("e", 40, 3, 1),
                new Independent("f", 40, 3, 1), new Independent("g", 10, 1, 1)), 0, List.of());
        var random = new SplittableRandom(7);
        long total = 0;
        int n = 20_000;
        for (int i = 0; i < n; i++) {
            total += bag.roll(random).values().stream().mapToInt(Integer::intValue).sum();
        }
        assertEquals(6.7, (double) total / n, 0.05);
    }
}
