package kr.shkworld.shktown.core.parttime;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class PartTimePayTest {
    private final PartTimePay pay = new PartTimePay(9_000, 180);

    @Test
    void paysSixthOfHourlyWageAtMostEighteenTimes() {
        assertEquals(1_500, pay.perPeriod());
        assertEquals(18, pay.maxPeriods(false));
        assertTrue(pay.due(Duration.ofHours(3), 17, false), "3시간째 마지막(18번째) 급여");
        assertFalse(pay.due(Duration.ofHours(10), 18, false), "최대 3시간을 넘겨 지급하지 않는다");
    }

    @Test
    void premiumWorksSixHoursAtTheSameWage() {
        assertEquals(360, pay.maxMinutes(true), "기획서 3나: 프리미엄 6시간");
        assertEquals(36, pay.maxPeriods(true));
        assertTrue(pay.due(Duration.ofMinutes(190), 18, true), "프리미엄은 3시간 뒤에도 계속 받는다");
        assertFalse(pay.due(Duration.ofHours(10), 36, true), "6시간(54,000원)을 넘겨 지급하지 않는다");
        assertEquals(54_000, pay.perPeriod() * pay.maxPeriods(true));
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(9_000, 180, 120, 10, 600),
                "프리미엄 한도가 일반보다 짧다");
    }

    @Test
    void incompleteTenMinutesIsNotPaid() {
        assertFalse(pay.due(Duration.ofSeconds(599), 0, false));
        assertTrue(pay.due(Duration.ofMinutes(10), 0, false));
        assertFalse(pay.due(Duration.ofMinutes(19), 1, false));
    }

    @Test
    void periodAndUnitAreConfigurableButMustPayWholeWon() {
        var five = new PartTimePay(9_000, 180, 360, 5, 600);
        assertEquals(750, five.perPeriod());
        assertEquals(36, five.maxPeriods(false));
        assertTrue(five.due(Duration.ofMinutes(5), 0, false));
        // 7분은 60을 나누지 않고, 시급 1,000원·단위 1,000원을 7분·9분으로 나누면 원 단위가 맞지 않는다
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(9_000, 180, 360, 7, 600));
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(1_000, 180, 360, 4, 1_000));
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(9_000, 180, 360, 0, 600));
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(9_000, 5, 360, 10, 600), "최대 근무가 주기보다 짧다");
        assertEquals(new PartTimePay(9_000, 180), new PartTimePay(9_000, 180, 360, 10, 600), "기본값은 기획서 10분·600원·6시간");
    }

    @Test
    void wageMustBeMultipleOf600() {
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(9_100, 180));
        assertThrows(IllegalArgumentException.class, () -> new PartTimePay(0, 180));
        assertEquals(1_600, pay.perPeriod(9_600), "시급 600원 변경 = 10분당 100원");
    }
}
