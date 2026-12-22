package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class RideWaitTest {
    private static final RideWait.Spot ORIGIN = new RideWait.Spot("world", 10, 64, 10);

    @Test
    void anyMoveCancelsWhenTheSpotIsFixed() {
        var wait = new RideWait(ORIGIN, RideWait.STILL);
        assertEquals(Optional.empty(), wait.check(ORIGIN, false));
        assertEquals(Optional.of(RideWait.Cancel.MOVED), wait.check(new RideWait.Spot("world", 10.2, 64, 10), false));
        assertEquals(Optional.of(RideWait.Cancel.MOVED), wait.check(new RideWait.Spot("other", 10, 64, 10), false));
        assertEquals(Optional.of(RideWait.Cancel.BLOCKED), wait.check(ORIGIN, true));
    }

    @Test
    void movingInsideTheStandRangeIsAllowed() {
        var wait = new RideWait(ORIGIN, 4);
        assertEquals(Optional.empty(), wait.check(new RideWait.Spot("world", 13.5, 64, 10), false));
        assertEquals(Optional.of(RideWait.Cancel.MOVED), wait.check(new RideWait.Spot("world", 14.1, 64, 10), false));
    }
}
