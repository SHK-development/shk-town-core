package kr.shkworld.shktown.core.civil;

import kr.shkworld.shktown.core.civil.SprintTracker.Result;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 전력질주 입력·대기시간 (CIVIL-REQ-025): 속도 II 3초, 대기 30초, Shift 2번 0.5초 안 [임시]. 시각은 테스트가 정한다. */
class SprintTrackerTest {
    private static final PoliceRules.Sprint SPRINT = PoliceRules.defaults().sprint();
    private final SprintTracker tracker = new SprintTracker(SPRINT);
    private final UUID a = UUID.randomUUID();

    @Test
    void twoTapsInsideTheWindowActivate() {
        assertEquals(Result.COUNTED, tracker.tap(a, 1_000));
        assertEquals(Result.ACTIVATED, tracker.tap(a, 1_400));
        assertTrue(tracker.active(a, 1_400));
    }

    @Test
    void twoTapsFartherApartThanTheWindowDoNot() {
        assertEquals(Result.COUNTED, tracker.tap(a, 1_000));
        assertEquals(Result.COUNTED, tracker.tap(a, 1_501), "창을 넘긴 두 번째는 새 첫 번째가 된다");
        assertFalse(tracker.active(a, 1_501));
        assertEquals(Result.ACTIVATED, tracker.tap(a, 1_900), "그 두 번째와 다음 번이 창 안이면 발동");
    }

    @Test
    void theWindowEdgeCounts() {
        tracker.tap(a, 1_000);
        assertEquals(Result.ACTIVATED, tracker.tap(a, 1_500), "정확히 0.5초는 창 안");
    }

    @Test
    void effectLastsThreeSecondsAndTheCooldownRunsThirtySecondsAfterIt() {
        tracker.tap(a, 0);
        tracker.tap(a, 100); // 발동: 효과 3.1초까지, 다시 쓸 수 있는 때는 33.1초
        assertTrue(tracker.active(a, 3_099));
        assertFalse(tracker.active(a, 3_100));
        assertEquals(33_000, tracker.remainingMs(a, 100));
        assertEquals(1, tracker.remainingMs(a, 33_099));
        assertEquals(0, tracker.remainingMs(a, 33_100));
    }

    @Test
    void tappingDuringTheEffectOrCooldownDoesNotActivateAgain() {
        tracker.tap(a, 0);
        assertEquals(Result.ACTIVATED, tracker.tap(a, 100));
        assertEquals(Result.COUNTED, tracker.tap(a, 1_000));
        assertEquals(Result.COOLING, tracker.tap(a, 1_200), "횟수는 채웠지만 대기 중");
        assertEquals(Result.COUNTED, tracker.tap(a, 20_000));
        assertEquals(Result.COOLING, tracker.tap(a, 20_100));
        assertFalse(tracker.active(a, 20_100), "대기 중 입력이 효과 시간을 늘리지 않는다");
    }

    @Test
    void itActivatesAgainOnceTheCooldownIsOver() {
        tracker.tap(a, 0);
        tracker.tap(a, 100);
        assertEquals(Result.COUNTED, tracker.tap(a, 33_100));
        assertEquals(Result.ACTIVATED, tracker.tap(a, 33_200));
    }

    @Test
    void aHeldInputDoesNotChainActivations() {
        tracker.tap(a, 0);
        assertEquals(Result.ACTIVATED, tracker.tap(a, 100));
        assertEquals(Result.COUNTED, tracker.tap(a, 200), "채운 뒤에는 처음부터 센다");
    }

    @Test
    void playersAreIndependent() {
        var b = UUID.randomUUID();
        tracker.tap(a, 0);
        assertEquals(Result.COUNTED, tracker.tap(b, 100), "다른 사람의 입력은 합쳐지지 않는다");
        assertEquals(Result.ACTIVATED, tracker.tap(a, 200));
        assertFalse(tracker.active(b, 200));
    }

    @Test
    void stopEndsTheEffectButKeepsTheCooldown() {
        tracker.tap(a, 0);
        tracker.tap(a, 100);
        assertTrue(tracker.stop(a, 1_000), "효과가 남아 있었다");
        assertFalse(tracker.active(a, 1_000));
        assertFalse(tracker.stop(a, 1_001), "이미 끝났다");
        tracker.tap(a, 2_000);
        assertEquals(Result.COOLING, tracker.tap(a, 2_100), "퇴근·출근으로 대기시간을 건너뛰지 못한다");
    }

    @Test
    void stopForgetsHalfFinishedInput() {
        tracker.tap(a, 0);
        tracker.stop(a, 100);
        assertEquals(Result.COUNTED, tracker.tap(a, 200), "퇴근 전의 한 번은 이어지지 않는다");
    }

    @Test
    void releaseDropsFinishedStateButKeepsAnActiveCooldown() {
        tracker.tap(a, 0);
        tracker.tap(a, 100);
        tracker.release(a, 5_000);
        tracker.tap(a, 6_000);
        assertEquals(Result.COOLING, tracker.tap(a, 6_100), "접속을 끊었다 들어와도 대기시간은 이어진다");
        tracker.release(a, 100_000);
        tracker.tap(a, 100_000);
        assertEquals(Result.ACTIVATED, tracker.tap(a, 100_100));
    }

    @Test
    void settingsAreConfigurable() {
        var custom = new SprintTracker(new PoliceRules.Sprint("speed", 0, 5, 10, 3, 1_000));
        assertEquals(Result.COUNTED, custom.tap(a, 0));
        assertEquals(Result.COUNTED, custom.tap(a, 400));
        assertEquals(Result.ACTIVATED, custom.tap(a, 900));
        assertTrue(custom.active(a, 5_899));
        assertEquals(15_000, custom.remainingMs(a, 900));
    }

    @Test
    void newRulesApplyFromTheNextActivation() {
        tracker.tap(a, 0);
        tracker.tap(a, 100);
        tracker.rules(new PoliceRules.Sprint("speed", 0, 5, 0, 2, 500));
        assertEquals(33_000, tracker.remainingMs(a, 100), "이미 걸린 대기시간은 그대로");
        tracker.tap(a, 40_000);
        assertEquals(Result.ACTIVATED, tracker.tap(a, 40_100));
        assertEquals(5_000, tracker.remainingMs(a, 40_100));
    }
}
