package kr.shkworld.shktown.core.vitals;

import org.junit.jupiter.api.Test;

import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;

/** 버프 값을 판정 수치에 반영하는 순수 계산 (버프 통합표 2026-12-23). 경계: 0, 합산, 하한 0, 상한 100. */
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
    void timeSubtractsSecondsThenDividesByOnePlusRate() {
        assertEquals(294, BuffMath.reducedTicks(400, 3, 15), "버프 통합표 예시: (20초 − 3초) ÷ 1.15 = 14.7초");
        assertEquals(400, BuffMath.reducedTicks(400, 0, 0));
        assertEquals(388, BuffMath.reducedTicks(400, 0, 3), "20 ÷ 1.03 = 19.41… → 19.4초");
        assertEquals(200, BuffMath.reducedTicks(400, 0, 100), "100%는 절반");
        assertEquals(125, BuffMath.reducedTicks(125, 0, 0), "버프가 없으면 0.1초 단위로 버리지 않는다");
        assertEquals(340, BuffMath.reducedTicks(400, 3, 0), "고정 감소만");
    }

    @Test
    void timeNeverReachesZeroAndGrowsOnlyByPenalty() {
        assertEquals(2, BuffMath.reducedTicks(400, 20, 0), "고정 감소가 기본 시간 이상이어도 0.1초는 남는다");
        assertEquals(2, BuffMath.reducedTicks(400, 50, 300));
        assertEquals(1, BuffMath.reducedTicks(1, 0, 10), "기본 시간보다 길어지지 않는다");
        assertEquals(420, BuffMath.reducedTicks(400, -5, -5), "감소율이 음수면(개조 페널티) 길어지고, 고정 감소는 음수를 쓰지 않는다");
    }

    @Test
    void relativeIncreaseMultipliesOnceAndFloors() {
        assertEquals(16, BuffMath.increased(13, 10 + 15), "버프 통합표 예시: EXP 13 × 1.25 = 16.25 → 16");
        assertEquals(110, BuffMath.increased(100, 10), "딱 떨어지는 값이 109로 버려지지 않는다");
        assertEquals(13, BuffMath.increased(13, 0));
        assertEquals(1200, BuffMath.scaledChance(1000, 20), "버프 통합표 예시: 10% × 1.2 = 12%");
    }

    @Test
    void damageAddsThenFloors() {
        assertEquals(4, BuffMath.damage(1, 3), "버프 통합표 예시: 맨손 1 + 3");
        assertEquals(60, BuffMath.damage(10, 2) * 5, "버프 통합표 예시: 총기 (10 + 2) × 5발");
        assertEquals(3, BuffMath.damage(1.5, 2), "소수점 이하는 버린다");
        assertEquals(1.5, BuffMath.damage(1.5, 0), "버프가 없으면 기존 피해 그대로");
    }

    @Test
    void repairSuccessAddsToBase() {
        assertEquals(70, BuffMath.successRate(60, 10), 1e-9, "버프 통합표 예시: 의류·악세사리 기본 60% + 10%p");
        assertEquals(3, (100 - BuffMath.successRate(60, 10)) * 0.1, 1e-9, "의류 내구도 감소 확률 3%");
        assertEquals(6, (100 - BuffMath.successRate(60, 10)) * 0.2, 1e-9, "악세사리 내구도 감소 확률 6%");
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
