package kr.shkworld.shktown.core.health;

import kr.shkworld.shktown.core.health.HealthRules.FaintBlock;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 공통 체력 규칙: 기절 시간표(의료대원 기획서 3.바 f 예시), 자연 회복 상한(정리표 회복 시트), 피해 환산. */
class HealthRulesTest {
    private static final long MIN = 60_000;
    private static final FaintRules FAINT = new FaintRules(20, 10 * MIN, 5 * MIN, MIN);

    @Test
    void resumedFaintKeepsSavedRemainingTimeAndIsNotShortenedAgain() {
        // 서버 정지·크래시 뒤: 남은 3분을 지금부터 다시 센다 (꺼져 있던 시간은 빼지 않는다, PM 판단 2026-12-16)
        var clock = FaintClock.resume(FAINT, 1_000_000, 3 * MIN);
        assertEquals(3 * MIN, clock.remainingMillis(1_000_000));
        clock.medicsGone(1_000_000 + MIN); // 이미 반영된 값이라 다시 줄이지 않는다
        assertEquals(2 * MIN, clock.remainingMillis(1_000_000 + MIN));
        assertTrue(FaintClock.resume(FAINT, 0, -5).expired(0), "음수는 0 = 바로 만료");
    }

    @Test
    void faintTimeDependsOnActiveMedics() {
        assertEquals(10 * MIN, FaintClock.start(FAINT, 0, 1).limitMillis());
        assertEquals(5 * MIN, FaintClock.start(FAINT, 0, 0).limitMillis());
    }

    @Test
    void medicsLeavingShortensFromFaintStartWithOneMinuteGrace() {
        // 기획서 표: 2분 경과 시 모두 퇴근 → 남은 3분, 4분 30초 → 1분, 7분 → 1분
        assertEquals(3 * MIN, remainingAfterMedicsLeave(2 * MIN));
        assertEquals(MIN, remainingAfterMedicsLeave(4 * MIN + 30_000));
        assertEquals(MIN, remainingAfterMedicsLeave(7 * MIN));
    }

    @Test
    void shortClockIsNeverExtendedAndShorteningHappensOnce() {
        var clock = FaintClock.start(FAINT, 0, 0);
        clock.medicsGone(MIN); // 5분으로 시작한 기절은 바뀌지 않는다 (구급대원이 와도 늘리지 않음)
        assertEquals(5 * MIN, clock.limitMillis());

        var reduced = FaintClock.start(FAINT, 0, 2);
        reduced.medicsGone(9 * MIN);           // 9분 경과: 1분 유예 → 제한 10분
        reduced.medicsGone(9 * MIN + 59_000);  // 다시 와도 또 줄이거나 늘리지 않는다
        assertEquals(10 * MIN, reduced.limitMillis());
        assertFalse(reduced.expired(10 * MIN - 1));
        assertTrue(reduced.expired(10 * MIN));
    }

    @Test
    void naturalRegenStopsAtThirtyPercent() {
        var rules = rules(0.5);
        assertEquals(10.5, rules.regenerate(10, 1));
        assertEquals(30, rules.regenerate(29.8, 1));
        assertEquals(50, rules.regenerate(50, 1), "상한보다 높으면 깎지 않는다");
    }

    @Test
    void healItemsStopAtTheirCap() {
        var bandage = new HealRule(0.7, 20, 10);
        assertEquals(70, HealRule.heal(60, 20, bandage.cap(100)));
        assertEquals(80, HealRule.heal(80, 20, bandage.cap(100)));
        assertEquals(100, HealRule.heal(50, 60, new HealRule(1, 60, 0).cap(100)));
    }

    @Test
    void vanillaDamageIsScaled() {
        assertEquals(15, rules(0.5).scale(3));
        assertEquals(0, rules(0.5).scale(-1));
    }

    @Test
    void invalidValuesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new FaintRules(20, MIN, 5 * MIN, MIN));
        assertThrows(IllegalArgumentException.class, () -> new FaintRules(0, 10 * MIN, 5 * MIN, MIN));
        assertThrows(IllegalArgumentException.class, () -> new HealRule(1.5, 20, 10));
        assertThrows(IllegalArgumentException.class, () -> new HealthRules(100, 5, new HealRule(0.3, -1, 0), 0.5, "hunger",
                FAINT, 101, EnumSet.noneOf(FaintBlock.class), Map.of()));
    }

    private static long remainingAfterMedicsLeave(long elapsed) {
        var clock = FaintClock.start(FAINT, 0, 1);
        clock.medicsGone(elapsed);
        return clock.remainingMillis(elapsed);
    }

    private static HealthRules rules(double perSecond) {
        return new HealthRules(100, 5, new HealRule(0.3, -1, 0), perSecond, "hunger", FAINT, 30,
                EnumSet.of(FaintBlock.CHAT), Map.of("bandage", new HealRule(0.7, 20, 10)));
    }
    /** 응급구조(AED) 중에는 기절 시간 차감이 멈추고, 멈춘 만큼 끝이 늦춰진다 (의료대원 기획서 3.바 e, 아). */
    @Test
    void pausedFaintClockDoesNotCountDown() {
        var clock = FaintClock.start(FAINT, 0, 1);
        clock.pause(MIN);
        assertTrue(clock.paused());
        assertEquals(9 * MIN, clock.remainingMillis(MIN + 10_000), "멈춘 동안 그대로");
        clock.unpause(MIN + 10_000);
        assertEquals(9 * MIN, clock.remainingMillis(MIN + 10_000));
        assertFalse(clock.expired(10 * MIN + 9_999), "멈춘 10초만큼 늦게 끝난다");
        assertTrue(clock.expired(10 * MIN + 10_000));
    }

    /** 구급대원이 모두 사라져 5분으로 줄일 때 멈춘 시간은 흐른 시간에 넣지 않는다. */
    @Test
    void pausedTimeIsNotCountedWhenMedicsLeave() {
        var clock = FaintClock.start(FAINT, 0, 1);
        clock.pause(0);
        clock.unpause(2 * MIN);
        clock.medicsGone(4 * MIN); // 실제로 흐른 시간 2분
        assertEquals(3 * MIN, clock.remainingMillis(4 * MIN));
    }

    /** 난이도 보정 피해를 보통 기준으로 되돌린다: 몹 피해 3은 어느 난이도에서도 3 → 가상 15 (개발자 결정 2026-12-17). */
    @Test
    void difficultyScaledDamageIsNormalized() {
        for (double d : new double[]{0.5, 1, 2, 3, 6, 10.5}) {
            double easy = Math.min(d / 2 + 1, d);
            assertEquals(d, HealthRules.normalDifficulty(easy, HealthRules.Difficulty.EASY), 1e-9, "easy " + d);
            assertEquals(d, HealthRules.normalDifficulty(d * 1.5, HealthRules.Difficulty.HARD), 1e-9, "hard " + d);
            assertEquals(d, HealthRules.normalDifficulty(d, HealthRules.Difficulty.NORMAL), 1e-9);
        }
        assertEquals(0, HealthRules.normalDifficulty(0, HealthRules.Difficulty.PEACEFUL));
    }
}
