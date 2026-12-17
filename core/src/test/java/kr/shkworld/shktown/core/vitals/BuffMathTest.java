package kr.shkworld.shktown.core.vitals;

import org.junit.jupiter.api.Test;

import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;

/** 버프 값을 판정 수치에 반영하는 순수 계산 (COOK-REQ-040~044). 경계: 0, 합산, 하한 0, 상한 100. */
class BuffMathTest {
    private static RandomGenerator intRoll(int value) {
        return new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new UnsupportedOperationException();
            }

            @Override
            public int nextInt(int bound) {
                return value;
            }
        };
    }

    @Test
    void basisPointsRoundToHundredthOfAPercent() {
        assertEquals(350, BuffMath.basisPoints(3.5));
        assertEquals(950, BuffMath.basisPoints(9.5));
        assertEquals(0, BuffMath.basisPoints(0));
        assertEquals(0, BuffMath.basisPoints(-2), "음수 버프는 확률을 깎지 않는다");
    }

    @Test
    void addingBuffToBaseProbabilitySums() {
        assertEquals(850, BuffMath.addBasisPoints(500, 3.5));
        assertEquals(500, BuffMath.addBasisPoints(500, 0), "버프 0이면 기존 확률 그대로");
    }

    @Test
    void chanceBoundaryIsExclusive() {
        assertTrue(BuffMath.chance(5, intRoll(499)));
        assertFalse(BuffMath.chance(5, intRoll(500)), "5%는 0~499만 당첨");
        assertFalse(BuffMath.chance(0, intRoll(0)), "0%는 난수 0이라도 실패");
    }

    @Test
    void chanceWithZeroDoesNotConsumeRandom() {
        var fail = new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new AssertionError("난수를 쓰면 안 된다");
            }

            @Override
            public int nextInt(int bound) {
                throw new AssertionError("난수를 쓰면 안 된다");
            }
        };
        assertFalse(BuffMath.chance(0, fail));
    }

    @Test
    void shortenedTicksFollowOneMinusPercent() {
        assertEquals(400, BuffMath.shortenedTicks(400, 0));
        assertEquals(388, BuffMath.shortenedTicks(400, 3), "3% 단축");
        assertEquals(380, BuffMath.shortenedTicks(400, 5));
        assertEquals(1, BuffMath.shortenedTicks(400, 100), "100%여도 최소 1틱");
        assertEquals(1, BuffMath.shortenedTicks(400, 250), "100% 초과는 100%로 자른다");
        assertEquals(400, BuffMath.shortenedTicks(400, -5), "음수는 단축 없음");
    }

    @Test
    void timeFactorIsClamped() {
        assertEquals(0.95, BuffMath.timeFactor(5), 1e-9);
        assertEquals(1.0, BuffMath.timeFactor(0), 1e-9);
        assertEquals(0.0, BuffMath.timeFactor(150), 1e-9);
    }

    @Test
    void successRateAddsAndClamps() {
        assertEquals(75, BuffMath.successRate(70, 5), 1e-9, "준2급+2 / 2급+3 동시 +5%p");
        assertEquals(70, BuffMath.successRate(70, 0), 1e-9);
        assertEquals(100, BuffMath.successRate(98, 5), 1e-9);
    }

    @Test
    void protectedDestroyFloorsAtZero() {
        assertEquals(17, BuffMath.protectedDestroy(20, 3), 1e-9);
        assertEquals(15, BuffMath.protectedDestroy(20, 5), 1e-9);
        assertEquals(0, BuffMath.protectedDestroy(20, 25), 1e-9, "하한 0%");
        assertEquals(20, BuffMath.protectedDestroy(20, 0), 1e-9);
        assertEquals(20, BuffMath.protectedDestroy(20, -3), 1e-9, "음수 보호는 파괴를 늘리지 않는다");
    }
}
