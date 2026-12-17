package kr.shkworld.shktown.core.repair;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

/** repair.md 1.3~1.4의 표와 예시를 그대로 옮긴 검증. 숫자는 기획서 값이며 코드에서 가져오지 않는다. */
class RepairProfileTest {
    private static final Map<RepairTier, Long> STATION_FEES = Map.of(RepairTier.GREEN, 1000L, RepairTier.YELLOW, 2500L,
            RepairTier.RED, 5000L, RepairTier.BLACK, 5000L);
    private static final Map<RepairTier, Long> MERCHANT_FEES = Map.of(RepairTier.GREEN, 2000L, RepairTier.YELLOW, 5000L,
            RepairTier.RED, 10000L, RepairTier.BLACK, 10000L);

    static RepairProfile station() {
        return new RepairProfile("station", 67, 34, STATION_FEES, 50, 1, 10, 1, true);
    }

    static RepairProfile merchant() {
        return new RepairProfile("merchant", 67, 34, MERCHANT_FEES, 50, 1, 10, 2, true);
    }

    // ---- 구간과 요금 (REPAIR-AC-001, REQ-021) ----

    @ParameterizedTest
    @CsvSource({
            // 현재, 최대, 구간
            "99,100,GREEN", "67,100,GREEN", "66,100,YELLOW", "34,100,YELLOW", "33,100,RED", "1,100,RED", "0,100,BLACK",
            // 반올림 전 비율: 66.67%(200/300)는 초록이 아니라 노랑 경계 바로 위. 2/3 = 66.666..% < 67%
            "200,300,YELLOW", "201,300,GREEN", "102,300,YELLOW", "101,300,RED",
            // REPAIR-REQ-021: 100/200 = 50% 노랑
            "100,200,YELLOW"})
    void tierUsesUnroundedRatio(long current, long max, RepairTier expected) {
        assertEquals(expected, RepairTier.of(current, max, 67, 34));
    }

    @Test
    void fullDurabilityIsNotRepairable() {
        assertNull(RepairTier.of(100, 100, 67, 34));
        assertNull(RepairTier.of(150, 100, 67, 34), "최대를 넘는 값도 대상이 아니다");
        assertNull(station().quote(100, 100, 0, false), "비용도 없다");
        assertThrows(IllegalArgumentException.class, () -> RepairTier.of(0, 0, 67, 34));
    }

    @Test
    void feesFollowTheTableForBothFacilities() {
        assertEquals(1000, station().quote(80, 100, 0, false).fee());
        assertEquals(2500, station().quote(50, 100, 0, false).fee());
        assertEquals(5000, station().quote(10, 100, 0, false).fee());
        assertEquals(5000, station().quote(0, 100, 0, false).fee());
        assertEquals(2000, merchant().quote(80, 100, 0, false).fee());
        assertEquals(5000, merchant().quote(100, 200, 0, false).fee(), "REPAIR-REQ-021 상인");
        assertEquals(2500, station().quote(100, 200, 0, false).fee(), "REPAIR-REQ-021 스테이션");
        assertEquals(10000, merchant().quote(10, 100, 0, false).fee());
        assertEquals(10000, merchant().quote(0, 100, 0, false).fee());
    }

    @Test
    void feeDoesNotDependOnCount() {
        assertEquals(station().quote(50, 100, 0, false).fee(), station().quote(50, 100, 990, false).fee());
    }

    // ---- 확률 (REPAIR-AC-002) ----

    /** 성공/보존/파괴(%)를 만분율로. 표의 50 / 49.5 / 0.5 -> 5000 / 4950 / 50 */
    private static void assertOdds(RepairQuote q, int success, int preserved, int destroy) {
        assertEquals(success, q.successBp(), "성공");
        assertEquals(preserved, q.preservedBp(), "보존");
        assertEquals(destroy, q.destroyBp(), "파괴");
        assertEquals(RepairProfile.SCALE, q.successBp() + q.preservedBp() + q.destroyBp(), "합은 100%");
    }

    @Test
    void stationOddsFollowTheTable() {
        var s = station();
        assertOdds(s.quote(50, 100, 0, false), 5000, 4950, 50);
        assertOdds(s.quote(50, 100, 9, false), 5000, 4950, 50);
        assertOdds(s.quote(50, 100, 10, false), 5000, 4900, 100);
        assertOdds(s.quote(50, 100, 19, false), 5000, 4900, 100);
        assertOdds(s.quote(50, 100, 20, false), 5000, 4850, 150);
        assertOdds(s.quote(50, 100, 489, false), 5000, 2550, 2450, 49);
        assertOdds(s.quote(50, 100, 490, false), 5000, 2500, 2500);
        assertOdds(s.quote(50, 100, 989, false), 5000, 50, 4950, 99);
        assertOdds(s.quote(50, 100, 990, false), 5000, 0, 5000);
        assertOdds(s.quote(50, 100, 5000, false), 5000, 0, 5000);
    }

    @Test
    void merchantOddsFollowTheTable() {
        var m = merchant();
        assertOdds(m.quote(50, 100, 0, false), 5000, 4900, 100);
        assertOdds(m.quote(50, 100, 9, false), 5000, 4900, 100);
        assertOdds(m.quote(50, 100, 10, false), 5000, 4800, 200);
        assertOdds(m.quote(50, 100, 19, false), 5000, 4800, 200);
        assertOdds(m.quote(50, 100, 20, false), 5000, 4700, 300);
        assertOdds(m.quote(50, 100, 489, false), 5000, 100, 4900, 98);
        assertOdds(m.quote(50, 100, 490, false), 5000, 0, 5000);
        assertOdds(m.quote(50, 100, 499, false), 5000, 0, 5000);
        assertOdds(m.quote(50, 100, 990, false), 5000, 0, 5000);
    }

    private static void assertOdds(RepairQuote q, int success, int preserved, int destroy, int percent) {
        assertOdds(q, success, preserved, destroy);
        assertEquals(percent, q.destroyPercent());
    }

    @Test
    void destroyPercentIsCappedAtHundredAndFailureAlwaysDestroys() {
        assertEquals(100, merchant().destroyPercent(490), "상인 p=100% (REPAIR-REQ-033)");
        assertEquals(98, merchant().destroyPercent(489));
        assertEquals(100, station().destroyPercent(990));
        assertEquals(99, station().destroyPercent(989));
        assertEquals(100, merchant().destroyPercent(Long.MAX_VALUE / 4), "아주 큰 값도 넘치지 않고 100");
        assertThrows(IllegalArgumentException.class, () -> station().destroyPercent(-1));
        // p=100%: 실패하는 모든 난수 값이 파괴 판정이다
        var q = merchant().quote(50, 100, 490, false);
        for (int roll = q.successBp(); roll < RepairProfile.SCALE; roll++) {
            assertEquals(RepairOutcome.DESTROYED, q.resolve(roll));
        }
    }

    // ---- 설정값이 곧 규칙이다 (하드코딩 금지) ----

    @Test
    void numbersComeFromTheProfile() {
        var custom = new RepairProfile("x", 80, 40, STATION_FEES, 60, 2, 5, 3, false);
        // 파괴 p = 3 * (2 + 12/5) = 12 (정수 나눗셈 12/5=2), 실패 40% 중 12%
        var q = custom.quote(50, 100, 12, false);
        assertEquals(RepairTier.YELLOW, q.tier());
        assertEquals(12, q.destroyPercent());
        assertOdds(q, 6000, 3520, 480);
        assertEquals(RepairTier.GREEN, custom.quote(80, 100, 0, false).tier());
        assertEquals(RepairTier.YELLOW, custom.quote(79, 100, 0, false).tier());
    }

    @Test
    void successPercentExtremes() {
        var never = new RepairProfile("x", 67, 34, STATION_FEES, 0, 1, 10, 1, false);
        assertOdds(never.quote(10, 100, 0, false), 0, 9900, 100);
        var always = new RepairProfile("x", 67, 34, STATION_FEES, 100, 1, 10, 1, false);
        assertOdds(always.quote(10, 100, 990, false), 10000, 0, 0);
    }

    @Test
    void invalidConfigurationIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new RepairProfile("x", 34, 67, STATION_FEES, 50, 1, 10, 1, false));
        assertThrows(IllegalArgumentException.class, () -> new RepairProfile("x", 67, 34, STATION_FEES, 101, 1, 10, 1, false));
        assertThrows(IllegalArgumentException.class, () -> new RepairProfile("x", 67, 34, STATION_FEES, 50, 1, 0, 1, false));
        assertThrows(IllegalArgumentException.class, () -> new RepairProfile("x", 67, 34, Map.of(RepairTier.GREEN, 1L), 50, 1, 10, 1, false));
        assertThrows(IllegalArgumentException.class, () -> new RepairProfile("x", 67, 34,
                Map.of(RepairTier.GREEN, -1L, RepairTier.YELLOW, 1L, RepairTier.RED, 1L, RepairTier.BLACK, 1L), 50, 1, 10, 1, false));
    }

    // ---- 판정 (REQ-035, 040~042) ----

    @Test
    void rollBoundariesSplitIntoThreeBands() {
        var q = station().quote(50, 100, 0, false); // 5000 / 4950 / 50
        assertEquals(RepairOutcome.SUCCESS, q.resolve(0));
        assertEquals(RepairOutcome.SUCCESS, q.resolve(4999));
        assertEquals(RepairOutcome.PRESERVED, q.resolve(5000));
        assertEquals(RepairOutcome.PRESERVED, q.resolve(9949));
        assertEquals(RepairOutcome.DESTROYED, q.resolve(9950));
        assertEquals(RepairOutcome.DESTROYED, q.resolve(9999));
        assertThrows(IllegalArgumentException.class, () -> q.resolve(10_000));
        assertThrows(IllegalArgumentException.class, () -> q.resolve(-1));
    }

    @Test
    void protectionTurnsOnlyDestroyIntoProtected() {
        var q = station().quote(50, 100, 0, true);
        assertTrue(q.protectionUsed());
        assertEquals(1, q.ticketsRequired());
        assertEquals(RepairOutcome.SUCCESS, q.resolve(0));
        assertEquals(RepairOutcome.PRESERVED, q.resolve(5000));
        assertEquals(RepairOutcome.PROTECTED, q.resolve(9950), "파괴 판정에서만 보호권");
        assertEquals(RepairOutcome.PROTECTED, q.resolve(9999));
        assertEquals(0, station().quote(50, 100, 0, false).ticketsRequired());
    }

    @Test
    void protectionWorksAtHundredPercentDestroy() {
        var q = merchant().quote(50, 100, 490, true);
        assertEquals(RepairOutcome.PROTECTED, q.resolve(9999));
        assertEquals(RepairOutcome.PROTECTED, q.resolve(5000));
    }

    @Test
    void protectionIgnoredWhenFacilityDoesNotAllowIt() {
        var noProtection = new RepairProfile("agency", 67, 34, STATION_FEES, 50, 1, 10, 1, false);
        var q = noProtection.quote(50, 100, 0, true);
        assertFalse(q.protectionUsed(), "R-3: 기관 NPC는 보호권 미적용");
        assertEquals(RepairOutcome.DESTROYED, q.resolve(9999));
    }

    @Test
    void sampledFrequenciesMatchTheTable() {
        // 같은 견적으로 실제 난수를 굴려 표시한 확률과 어긋나지 않는지 본다 (REQ-011). 고정 시드라 재현된다.
        var q = merchant().quote(50, 100, 20, false); // 50 / 47 / 3
        var random = new SplittableRandom(20261217L);
        int n = 400_000, success = 0, preserved = 0, destroyed = 0;
        for (int i = 0; i < n; i++) {
            switch (q.roll(random)) {
                case SUCCESS -> success++;
                case PRESERVED -> preserved++;
                case DESTROYED -> destroyed++;
                default -> fail();
            }
        }
        assertEquals(0.50, success / (double) n, 0.005);
        assertEquals(0.47, preserved / (double) n, 0.005);
        assertEquals(0.03, destroyed / (double) n, 0.003);
    }

    // ---- 결과 반영 (REQ-030~032, 041) ----

    @Test
    void resolutionAppliesEachOutcome() {
        var success = RepairResolution.of(RepairOutcome.SUCCESS, 3, 100, 9);
        assertEquals(new RepairResolution(100, 10, false, 0), success);
        assertEquals(new RepairResolution(3, 9, false, 0), RepairResolution.of(RepairOutcome.PRESERVED, 3, 100, 9));
        assertTrue(RepairResolution.of(RepairOutcome.DESTROYED, 3, 100, 9).destroyed());
        var protectedOne = RepairResolution.of(RepairOutcome.PROTECTED, 3, 100, 9);
        assertEquals(new RepairResolution(3, 9, false, 1), protectedOne, "장비·내구도·횟수 유지, 보호권 1장");
        assertEquals(0, RepairResolution.of(RepairOutcome.SUCCESS, 0, 100, 0).tickets());
    }
}
