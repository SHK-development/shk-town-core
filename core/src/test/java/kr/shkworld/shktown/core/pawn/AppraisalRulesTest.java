package kr.shkworld.shktown.core.pawn;

import kr.shkworld.shktown.core.pawn.AppraisalRules.Bundle;
import kr.shkworld.shktown.core.pawn.AppraisalRules.Odds;
import kr.shkworld.shktown.core.pawn.AppraisalRules.Verdict;
import kr.shkworld.shktown.core.pawn.PawnRules.Appraisal;
import kr.shkworld.shktown.core.pawn.PawnRules.Prize;
import kr.shkworld.shktown.core.pawn.PawnRules.Weighted;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import kr.shkworld.shktown.core.vitals.WorkBuffs.Part;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 감정 판정 (감정 라이센스 기획서 12-18 2.나·3.마·3.바, 전당포 기획서 12-18 3.라): 성공 여부 1회 → 성공이면 보상표, 실패면 대상·돋보기
 * 독립 파괴. 대리 감정은 기본 확률, 직접 감정은 등급 보너스. 경험치는 성공 시 대상별 한 번, 실패 시 1.
 */
class AppraisalRulesTest {
    private static final String MEDIUM = "shktown:theft_medium_goods";
    private static final Odds MEDIUM_ODDS = new Odds(60, 20, 40, 4);
    /** 중형: 2회 추첨, USB 100%. */
    private static final Appraisal USB_TWICE = new Appraisal(List.of(), 2, List.of(new Weighted<>(new Prize("usb", 1), 100)));
    private static final AppraisalRules RULES = new AppraisalRules("shktown:crafting_magnifier", 500, 3, 1,
            new Bundle(5, 1000), Map.of(MEDIUM, MEDIUM_ODDS));

    /** nextDouble()이 주어진 값을 차례로 돌려준다. */
    private static RandomGenerator rolls(double... values) {
        var queue = new ArrayDeque<Double>();
        for (double value : values) {
            queue.add(value);
        }
        return new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new AssertionError("nextDouble만 쓴다");
            }

            @Override
            public double nextDouble() {
                return queue.remove();
            }
        };
    }

    @Test
    void successDrawsRewardTableAndGivesXpOnce() {
        // 기획서 3.마.f: 중형 성공 후 USB가 두 번 → USB 2개, 경험치 4 한 번
        var verdict = AppraisalRules.judge(MEDIUM_ODDS, USB_TWICE, 0, WorkBuffs.NONE, rolls(0.59, 0.5, 0.5));
        assertEquals(new Verdict.Success(Map.of("usb", 2)), verdict);
        assertEquals(4, RULES.experience(MEDIUM, verdict));
    }

    @Test
    void emptyRewardIsStillSuccess() {
        // 소형 꽝: 성공으로 처리, 파괴 판정 없음, 성공 경험치
        var dud = new Appraisal(List.of(), 1, List.of(new Weighted<>(null, 100)));
        var verdict = AppraisalRules.judge(new Odds(65, 15, 35, 3), dud, 0, WorkBuffs.NONE, rolls(0.1, 0.3));
        assertEquals(new Verdict.Success(Map.of()), verdict);
    }

    @Test
    void failureRollsTargetAndMagnifierIndependently() {
        // 실패(0.60 ≥ 60%) 뒤 대상 0.19 < 20% 파괴, 돋보기 0.40 ≥ 40% 반환
        assertEquals(new Verdict.Failure(true, false), AppraisalRules.judge(MEDIUM_ODDS, USB_TWICE, 0, WorkBuffs.NONE, rolls(0.60, 0.19, 0.40)));
        assertEquals(new Verdict.Failure(false, true), AppraisalRules.judge(MEDIUM_ODDS, USB_TWICE, 0, WorkBuffs.NONE, rolls(0.99, 0.20, 0.39)));
        var verdict = AppraisalRules.judge(MEDIUM_ODDS, USB_TWICE, 0, WorkBuffs.NONE, rolls(0.99, 0.0, 0.0));
        assertEquals(new Verdict.Failure(true, true), verdict);
        assertEquals(1, RULES.experience(MEDIUM, verdict));
    }

    @Test
    void gradeBonusRaisesSuccessOnlyForDirectAppraisal() {
        // 2급 직접 +3%p → 63%. 0.62는 대리(60%)면 실패, 직접이면 성공
        assertEquals(63, MEDIUM_ODDS.success(3), 1e-9);
        assertInstanceOf(Verdict.Failure.class, AppraisalRules.judge(MEDIUM_ODDS, USB_TWICE, 0, WorkBuffs.NONE, rolls(0.62, 0.5, 0.5)));
        assertInstanceOf(Verdict.Success.class, AppraisalRules.judge(MEDIUM_ODDS, USB_TWICE, 3, WorkBuffs.NONE, rolls(0.62, 0.5, 0.5)));
        assertEquals(100, new Odds(99, 0, 0, 1).success(3), 1e-9);
    }

    @Test
    void distributionMatchesDesignTable() {
        // 기획서 3.바.d: 중형 기본 확률에서 실패 40%, 그중 모두 파괴 8% → 전체의 3.2%
        var random = new SplittableRandom(18);
        int n = 200_000, failures = 0, both = 0;
        for (int i = 0; i < n; i++) {
            if (AppraisalRules.judge(MEDIUM_ODDS, USB_TWICE, 0, WorkBuffs.NONE, random) instanceof Verdict.Failure f) {
                failures++;
                if (f.targetDestroyed() && f.magnifierDestroyed()) {
                    both++;
                }
            }
        }
        assertEquals(0.40, failures / (double) n, 0.005);
        assertEquals(0.032, both / (double) n, 0.002);
    }

    @Test
    void rejectsInvalidValuesAndMismatchedTargets() {
        assertThrows(IllegalArgumentException.class, () -> new Odds(101, 0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Odds(50, -1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Odds(50, 0, 0, -1));
        assertThrows(IllegalArgumentException.class, () -> new Bundle(0, 1000));
        assertThrows(IllegalArgumentException.class, () -> new AppraisalRules("m", 0, 3, 1, new Bundle(5, 1000), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new AppraisalRules("m", 500, 0, 1, new Bundle(5, 1000), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> RULES.requireSameTargets(Map.of("other", USB_TWICE)));
        assertDoesNotThrow(() -> RULES.requireSameTargets(Map.of(MEDIUM, USB_TWICE)));
    }

    @Test
    void buffsAddToSuccessAndReduceDestruction() {
        var success = WorkBuffs.of(Map.of(Part.SUCCESS, 5.0));
        assertInstanceOf(Verdict.Success.class, AppraisalRules.judge(MEDIUM_ODDS, USB_TWICE, 3, success, rolls(0.67, 0.5, 0.5)),
                "60% + 등급 3%p + 버프 5%p = 68%");
        var protect = WorkBuffs.of(Map.of(Part.PROTECT, 5.0, Part.PROTECT_TOOL, 10.0));
        assertEquals(new Verdict.Failure(false, false),
                AppraisalRules.judge(MEDIUM_ODDS, USB_TWICE, 0, protect, rolls(0.99, 0.15, 0.30)), "20% − 5%p, 40% − 10%p");
    }

    @Test
    void extraGoesToOneKindAndDoublingToEach() {
        var buffs = WorkBuffs.of(Map.of(Part.EXTRA, 100.0, Part.DOUBLE, 100.0));
        var verdict = AppraisalRules.judge(new Odds(100, 0, 0, 1), USB_TWICE, 0, buffs, new SplittableRandom(3));
        assertEquals(new Verdict.Success(Map.of("usb", 6)), verdict, "(2 + 1) × 2");
        var dud = new Appraisal(List.of(), 1, List.of(new Weighted<>(null, 100)));
        assertEquals(new Verdict.Success(Map.of()),
                AppraisalRules.judge(new Odds(100, 0, 0, 1), dud, 0, buffs, new SplittableRandom(3)), "꽝은 늘어나지 않는다");
    }
}
