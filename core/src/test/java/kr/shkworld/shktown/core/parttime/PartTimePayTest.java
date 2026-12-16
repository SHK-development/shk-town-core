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
    void periodAndUnitAreConfigurableButMustPayWholeWon() {
        var five = new PartTimePay(9_000, 180, 5, 600);
        assertEquals(750, five.perPeriod());
        assertEquals(36, five.maxPeriods());
        assertTrue(five.due(Duration.ofMinutes(5), 0));
        // 7분은 60을 나누지 않고, 시급 1,000원·단위 1,000원을 7분·9분으로 나누면 원 단위가 맞지 않는다
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(9_000, 180, 7, 600));
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(1_000, 180, 4, 1_000));
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(9_000, 180, 0, 600));
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(9_000, 5, 10, 600), "최대 근무가 주기보다 짧다");
        assertEquals(new PartTimePay(9_000, 180), new PartTimePay(9_000, 180, 10, 600), "기본값은 기획서 10분·600원");
    }

    @Test
    void wageMustBeMultipleOf600() {
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(9_100, 180));
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(0, 180));
    }
}
