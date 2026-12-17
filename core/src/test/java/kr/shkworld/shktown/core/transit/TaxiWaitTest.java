package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import kr.shkworld.shktown.core.transit.TaxiWait.Result;
import kr.shkworld.shktown.core.transit.TaxiWait.Spot;
import org.junit.jupiter.api.Test;

class TaxiWaitTest {
    private static final Spot HOME = new Spot("world", 10, 64, 10);

    private static TaxiWait wait(boolean cancelOnDamage) {
        return new TaxiWait(HOME, 60, 1.5, cancelOnDamage);
    }

    @Test
    void waitsUntilTheDurationPassesThenIsReady() {
        var wait = wait(true);
        assertEquals(Result.WAITING, wait.check(0, HOME, false, true, false));
        assertEquals(Result.WAITING, wait.check(59, HOME, false, true, false));
        assertEquals(Result.READY, wait.check(60, HOME, false, true, false));
        assertFalse(Result.READY.cancelled());
    }

    @Test
    void movingBeyondToleranceCancelsButSmallMovesAndJumpsDoNot() {
        var wait = wait(true);
        assertEquals(Result.WAITING, wait.check(10, new Spot("world", 10.5, 65.2, 10), false, true, false), "제자리 점프는 허용");
        assertEquals(Result.MOVED, wait.check(10, new Spot("world", 12, 64, 10), false, true, false));
        assertEquals(Result.MOVED, wait.check(10, new Spot("nether", 10, 64, 10), false, true, false), "월드가 바뀌면 이동");
    }

    @Test
    void movingOnTheLastTickStillCancels() {
        assertEquals(Result.MOVED, wait(true).check(60, new Spot("world", 20, 64, 10), false, true, false));
    }

    @Test
    void damageCancelsOnlyWhenConfigured() {
        assertEquals(Result.DAMAGED, wait(true).check(5, HOME, true, true, false));
        assertEquals(Result.WAITING, wait(false).check(5, HOME, true, true, false));
    }

    @Test
    void blockedStateAndLogoutCancelAndLogoutWinsOverEverything() {
        assertEquals(Result.BLOCKED, wait(true).check(5, HOME, false, true, true));
        assertEquals(Result.OFFLINE, wait(true).check(5, new Spot("world", 99, 64, 99), true, false, true));
        assertTrue(Result.OFFLINE.cancelled() && Result.MOVED.cancelled() && Result.DAMAGED.cancelled() && Result.BLOCKED.cancelled());
    }

    @Test
    void zeroDurationIsReadyImmediatelyAndRemainingSecondsRoundUp() {
        assertEquals(Result.READY, new TaxiWait(HOME, 0, 1.5, true).check(0, HOME, false, true, false));
        var wait = wait(true);
        assertEquals(3, wait.remainingSeconds(0));
        assertEquals(3, wait.remainingSeconds(1));
        assertEquals(1, wait.remainingSeconds(59));
        assertEquals(0, wait.remainingSeconds(60));
        assertEquals(60, wait.durationTicks());
    }
}
