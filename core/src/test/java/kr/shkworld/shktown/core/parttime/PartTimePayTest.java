package kr.shkworld.shktown.core.parttime;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class PartTimePayTest {
    private final PartTimePay pay = new PartTimePay(9_000, 180);

    @Test
    void paysSixthOfHourlyWageAtMostEighteenTimes() {
        assertEquals(1_500, pay.perPeriod());
        assertEquals(18, pay.maxPeriods());
        assertFalse(pay.due(Duration.ofHours(10), 18), "최대 3시간을 넘겨 지급하지 않는다");
    }

    @Test
    void incompleteTenMinutesIsNotPaid() {
        assertFalse(pay.due(Duration.ofSeconds(599), 0));
        assertTrue(pay.due(Duration.ofMinutes(10), 0));
        assertFalse(pay.due(Duration.ofMinutes(19), 1));
    }

    @Test
    void wageMustBeMultipleOf600() {
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(9_100, 180));
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(0, 180));
    }
}
