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
    void aLapsedPremiumEndsTheShiftOnlyPastTheNormalLimit() {
        // 개발자 결정 2026-12-18: 근무 중 프리미엄이 만료되면 그 시점에 반영한다.
        assertFalse(pay.endsWhenPremiumLapses(6), "1시간째 만료: 일반 근무(3시간)로 이어 간다");
        assertFalse(pay.endsWhenPremiumLapses(17), "일반 한도 직전 만료: 마지막 일반 급여까지 일한다");
        assertTrue(pay.endsWhenPremiumLapses(18), "3시간을 채운 뒤 만료: 그 자리에서 퇴근");
        assertTrue(pay.endsWhenPremiumLapses(30), "5시간째 만료: 6시간까지 잇지 않는다");
        // 일반 근무로 바뀐 뒤 17번 받은 근무는 18번째(3시간)까지만 받는다
        assertTrue(pay.due(Duration.ofHours(3), 17, false));
        assertFalse(pay.due(Duration.ofMinutes(190), 18, false));
    }

    @Test
    void premiumChangeDuringAShift() {
        // 목적: 근무 틱의 프리미엄 판정 (⑥ 만료 즉시 반영, 일반 한도에서 늘리기). PartTimeShifts.tick이 이 판정만 따른다.
        // 잡는 버그: 만료를 무시하고 6시간까지 받는 것, 3시간 전에 만료됐는데 바로 퇴근시키는 것, 한도 전에 6시간으로 늘리는 것.
        assertEquals(PartTimePay.PremiumChange.TO_REGULAR, pay.premiumChange(true, false, 0), "첫 지급 전 만료");
        assertEquals(PartTimePay.PremiumChange.TO_REGULAR, pay.premiumChange(true, false, 17));
        assertEquals(PartTimePay.PremiumChange.END, pay.premiumChange(true, false, 18), "3시간을 채운 뒤 만료");
        assertEquals(PartTimePay.PremiumChange.NONE, pay.premiumChange(true, true, 25), "프리미엄 유지");
        assertEquals(PartTimePay.PremiumChange.NONE, pay.premiumChange(false, true, 17), "한도 전에는 늘리지 않는다");
        assertEquals(PartTimePay.PremiumChange.EXTEND, pay.premiumChange(false, true, 18), "한도에서 프리미엄이면 늘린다");
        assertEquals(PartTimePay.PremiumChange.NONE, pay.premiumChange(false, false, 18), "일반 근무는 한도에서 끝난다");
    }

    @Test
    void lapsedPremiumShiftFollowsTheRegularLimitAndARepurchaseExtendsAgain() {
        // 목적: 1시간째 만료 → 일반 근무로 3시간에 끝나는 흐름, 그 사이 다시 구매하면 3시간에서 6시간으로 늘어나는 흐름을 틱 순서대로 본다.
        int paid = 0;
        boolean shiftPremium = true;
        for (int minute = 1; minute <= 400; minute++) {
            boolean premiumNow = minute < 60 || minute >= 150; // 59분까지 프리미엄, 60~149분 만료, 150분에 재구매
            var change = pay.premiumChange(shiftPremium, premiumNow, paid);
            if (change == PartTimePay.PremiumChange.END) {
                break;
            }
            if (change == PartTimePay.PremiumChange.TO_REGULAR) {
                shiftPremium = false;
            }
            if (pay.due(Duration.ofMinutes(minute), paid, shiftPremium)) {
                paid++;
                if (pay.premiumChange(shiftPremium, premiumNow, paid) == PartTimePay.PremiumChange.EXTEND) {
                    shiftPremium = true;
                }
                if (paid >= pay.maxPeriods(shiftPremium)) {
                    break;
                }
            }
        }
        assertEquals(36, paid, "재구매로 일반 한도(18회)에서 늘어나 6시간(36회)까지 받는다");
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
