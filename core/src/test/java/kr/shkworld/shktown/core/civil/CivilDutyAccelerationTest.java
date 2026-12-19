package kr.shkworld.shktown.core.civil;

import kr.shkworld.shktown.core.time.TimeScale;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 알파 가속 POL-110: 유급 근무 1시간의 길이(time.yml scale.civil-duty)만 줄이고 시간당 지급액·세금·승인 흐름은 그대로여서
 * 총 급여는 같고 걸리는 시간만 준다. 배율이 근무 중에 바뀌어도 지급 기록(시간 번호)이 중복되지 않아야 한다.
 */
class CivilDutyAccelerationTest {
    private static final CivilRules.Duty DUTY = new CivilRules.Duty(3, 3, 50_000, 10, false, Duration.ofMinutes(5), true, 3,
            "medical", "119 공금", Set.of("chief"), Set.of("chief"), Set.of(), List.of(), false, false);
    private static final CivilRules.Rank GP = new CivilRules.Rank("gp", "일반의", 7, 120_000, 0);
    private static final long NORMAL = CivilRules.Duty.HOUR_SECONDS;

    /** time.yml에서 civil-duty만 {@code factor}로 둔 배율이 정하는 유급 1시간의 길이. */
    private static long hourSeconds(double factor) {
        return TimeScale.parse(Map.of("civil-duty", factor)).scale().seconds("civil-duty", NORMAL);
    }

    @Test
    void oneSixthFactorMakesAPaidHourTenMinutes() {
        // 목적: 알파 값 1/6이 유급 1시간 = 600초가 되고, 1.0이면 3600초 그대로, 키가 없으면 1.0.
        assertEquals(600, hourSeconds(1.0 / 6));
        assertEquals(600, hourSeconds(0.1667), "주석의 알파 값 0.1667도 600초");
        assertEquals(NORMAL, hourSeconds(1.0));
        assertEquals(NORMAL, TimeScale.NONE.seconds("civil-duty", NORMAL));
        assertEquals(1, hourSeconds(0.0001), "아무리 작아도 1초 아래로 내려가지 않는다");
    }

    @Test
    void basicAndOvertimeThirtyMinutesEarnTheSameAsThreePlusThreeHours() {
        // 목적: factor 1/6에서 기본 30분 + 추가 30분 근무의 세전·실수령 합계가 factor 1.0의 3시간 + 3시간과 같다.
        long unit = hourSeconds(1.0 / 6);

        int basic = DUTY.payableHours(30 * 60, false, unit);
        int all = DUTY.payableHours(60 * 60, true, unit);
        int basicNormal = DUTY.payableHours(3 * 3600, false, NORMAL);
        int allNormal = DUTY.payableHours(6 * 3600, true, NORMAL);

        assertEquals(3, basic);
        assertEquals(6, all);
        assertEquals(basicNormal, basic);
        assertEquals(allNormal, all);
        assertEquals(DUTY.paidNet(basicNormal, GP), DUTY.paidNet(basic, GP), "기본근무 실수령");
        assertEquals(DUTY.paidNet(allNormal, GP), DUTY.paidNet(all, GP), "기본+추가근무 실수령");
        assertEquals(grossSum(allNormal), grossSum(all), "세전 합계");
        assertEquals(3 * 120_000 + 3 * 50_000, grossSum(all));
    }

    private static long grossSum(int hours) {
        long total = 0;
        for (int hour = 1; hour <= hours; hour++) {
            total += DUTY.gross(hour, GP);
        }
        return total;
    }

    @Test
    void theTenMinuteBoundaryPaysAtExactlySixHundredSeconds() {
        // 목적: 599초는 아직 0시간, 600초에 1시간 (내림 경계). 정식 길이의 3599·3600과 같은 형태.
        assertEquals(0, DUTY.payableHours(599, false, 600));
        assertEquals(1, DUTY.payableHours(600, false, 600));
        assertEquals(1, DUTY.payableHours(1199, false, 600));
        assertEquals(2, DUTY.payableHours(1200, false, 600));
        assertEquals(0, DUTY.payableHours(3599, false, NORMAL));
        assertEquals(1, DUTY.payableHours(3600, false, NORMAL));
        // 승인 없는 근무는 기본 3시간(1800초)에서 멈추고, 승인되면 한도 6시간(3600초)까지
        assertEquals(3, DUTY.payableHours(5000, false, 600));
        assertEquals(6, DUTY.payableHours(5000, true, 600));
    }

    @Test
    void pendingOvertimeUsesThePaidHourLength() {
        // 목적: 승인 대기 초가 기본 시간(3 x 600 = 1800초)을 넘긴 만큼, 추가 한도(1800초)까지.
        assertEquals(0, DUTY.pendingOvertimeSeconds(1800, false, 600), "기본 시간까지는 대기 없음");
        assertEquals(1, DUTY.pendingOvertimeSeconds(1801, false, 600));
        assertEquals(599, DUTY.pendingOvertimeSeconds(1800 + 599, false, 600));
        assertEquals(600, DUTY.pendingOvertimeSeconds(1800 + 600, false, 600));
        assertEquals(1800, DUTY.pendingOvertimeSeconds(9999, false, 600), "추가근무 한도까지만");
        assertEquals(0, DUTY.pendingOvertimeSeconds(2400, true, 600), "승인되면 대기 없음");
        assertEquals(DUTY.basicSeconds(600), 1800);
        assertEquals(DUTY.overtimeSeconds(600), 1800);
        // 인자 없는 형태는 정식 길이 3600초다
        assertEquals(DUTY.pendingOvertimeSeconds(4 * 3600, false, NORMAL), DUTY.pendingOvertimeSeconds(4 * 3600, false));
        assertEquals(DUTY.payableHours(5 * 3600, true, NORMAL), DUTY.payableHours(5 * 3600, true));
    }

    @Test
    void hourLengthBelowOneSecondIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> DUTY.payableHours(100, true, 0));
        assertThrows(IllegalArgumentException.class, () -> DUTY.pendingOvertimeSeconds(100, false, -1));
    }

    @Test
    void hourLabelShowsTheRealLength() {
        assertEquals("1시간", CivilRules.hourLabel(3600));
        assertEquals("10분", CivilRules.hourLabel(600));
        assertEquals("90초", CivilRules.hourLabel(90));
        assertEquals("2시간", CivilRules.hourLabel(7200));
    }

    /**
     * 근무 초를 1초씩 쌓고 {@code payDue}와 같은 규칙(지급한 수 &lt; 지급 가능 수이면 다음 시간 번호를 하나씩 지급)으로 돌린다.
     * {@code unitAt}이 시각별 길이를 돌려준다 (/shktime reload로 바뀌는 상황).
     */
    private static List<Integer> simulate(long totalSeconds, boolean overtimeAllowed, java.util.function.LongUnaryOperator unitAt) {
        var paidHours = new ArrayList<Integer>();
        int paid = 0;
        for (long worked = 1; worked <= totalSeconds; worked++) {
            while (paid < DUTY.payableHours(worked, overtimeAllowed, unitAt.applyAsLong(worked))) {
                paid++;
                paidHours.add(paid); // markPaid(hour = paid): 직전 값 조건이라 같은 번호는 두 번 지급되지 않는다
            }
        }
        return paidHours;
    }

    @Test
    void changingTheScaleMidShiftNeverPaysTheSameHourTwice() {
        // 목적: 1.0 -> 1/6 (알파 켬): 쌓인 근무 초를 새 길이로 다시 세어 밀린 시간을 한 번씩만 따라잡는다.
        var paid = simulate(2 * 3600, true, worked -> worked <= 3000 ? NORMAL : 600);
        assertEquals(List.of(1, 2, 3, 4, 5, 6), paid, "7200초면 한도 6시간까지 번호 순서대로 한 번씩");

        // 목적: 1/6 -> 1.0 (알파 끔): 새 길이로 다시 세면 이미 받은 수보다 적어질 수 있으나 되돌리거나 다시 지급하지 않는다.
        var back = simulate(2 * 3600, true, worked -> worked <= 2000 ? 600 : NORMAL);
        assertEquals(List.of(1, 2, 3), back, "2000초에 3시간을 받았고, 정식 길이로는 7200초까지 2시간뿐이라 더 받지 않는다");
        var backLong = simulate(8 * 3600, true, worked -> worked <= 2000 ? 600 : NORMAL);
        assertEquals(List.of(1, 2, 3, 4, 5, 6), backLong, "정식 길이로 4시간째(10800초)부터 이어서");
    }

    @Test
    void reloadAtAnySecondKeepsThePaidHoursUniqueIncreasingAndWithinTheCap() {
        // 목적: 어느 시각에 배율이 바뀌어도 (시각 x 방향 전수) 지급 번호는 1부터 연속·중복 없음, 하루 한도(6) 이하.
        long[] units = {NORMAL, 600, 1, 1800, 7};
        for (boolean overtimeAllowed : new boolean[]{false, true}) {
            for (long before : units) {
                for (long after : units) {
                    for (long switchAt = 0; switchAt <= 7200; switchAt += 97) {
                        long b = before;
                        long a = after;
                        long at = switchAt;
                        var paid = simulate(2 * 3600, overtimeAllowed, worked -> worked <= at ? b : a);
                        for (int i = 0; i < paid.size(); i++) {
                            assertEquals(i + 1, paid.get(i).intValue(), () -> "번호가 연속이 아님: " + b + "->" + a + " @" + at);
                        }
                        assertTrue(paid.size() <= (overtimeAllowed ? 6 : 3));
                    }
                }
            }
        }
    }

    @Test
    void identityFactorKeepsEveryOriginalRule() {
        // 목적: factor 1.0이면 3인자 형태가 기존 2인자 형태와 모든 근무 초에서 같다 (기존 동작 불변).
        for (long worked = 0; worked <= 8 * 3600; worked += 61) {
            for (boolean allowed : new boolean[]{false, true}) {
                assertEquals(DUTY.payableHours(worked, allowed), DUTY.payableHours(worked, allowed, hourSeconds(1.0)));
                assertEquals(DUTY.pendingOvertimeSeconds(worked, allowed),
                        DUTY.pendingOvertimeSeconds(worked, allowed, hourSeconds(1.0)));
            }
        }
    }
}
