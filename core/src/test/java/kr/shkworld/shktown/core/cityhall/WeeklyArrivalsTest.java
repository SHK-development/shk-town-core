package kr.shkworld.shktown.core.cityhall;

import kr.shkworld.shktown.core.cityhall.Arrival.AdvanceReason;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 시청 주간 안내 기록 규칙 (시청 기획서 2.바, T-CORE-041): 이동 사유, 지연 직원 판정, 주 경계. */
class WeeklyArrivalsTest {
    private static final long MIN = 60_000;
    private static final long WAIT = 5 * MIN;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final UUID player = UUID.randomUUID();

    @Test
    void waitingThatRunsOutIsATimeoutEvenWithNoStaffLeft() {
        var waiting = Arrival.start(player, 1, 0);
        assertEquals(AdvanceReason.NO_STAFF_WHILE_WAITING, waiting.advanceReason(WAIT - 1, WAIT), "5분 전에 직원 0명");
        assertEquals(AdvanceReason.TIMEOUT, waiting.advanceReason(WAIT, WAIT), "5분이 지나면 직원 수와 관계없이 경과");
    }

    @Test
    void reasonKeysMatchMessageKeys() {
        assertEquals("no-staff-at-start", AdvanceReason.NO_STAFF_AT_START.key());
        assertEquals("handover-failed", AdvanceReason.HANDOVER_FAILED.key());
    }

    @Test
    void onlyStaffOnDutyForTheWholeWaitAreDelayed() {
        var watch = new DutyWatch();
        var early = UUID.randomUUID();
        var late = UUID.randomUUID();
        var left = UUID.randomUUID();
        watch.observe(Map.of(early, "가", left, "다"), 0);
        // 대기 시작 1_000. late는 대기 중 출근, left는 대기 중 퇴근
        watch.observe(Map.of(early, "가", late, "나", left, "다"), 2 * MIN);
        watch.observe(Map.of(early, "가", late, "나"), 3 * MIN);
        assertEquals(List.of(new DutyWatch.Staff(early, "가")), watch.continuousSince(1_000));
    }

    @Test
    void comingBackOnDutyStartsTheCountAgain() {
        var watch = new DutyWatch();
        var staff = UUID.randomUUID();
        watch.observe(Map.of(staff, "가"), 0);
        watch.observe(Map.of(), MIN);
        watch.observe(Map.of(staff, "가"), 2 * MIN);
        assertEquals(List.of(), watch.continuousSince(1_000), "퇴근했다 다시 출근하면 대기 중 출근과 같다");
        assertEquals(1, watch.continuousSince(2 * MIN).size(), "같은 시각에 본 직원은 든다");
    }

    @Test
    void theNameIsTheLatestSeen() {
        var watch = new DutyWatch();
        var staff = UUID.randomUUID();
        watch.observe(Map.of(staff, "옛이름"), 0);
        watch.observe(Map.of(staff, "새이름"), MIN);
        assertEquals("새이름", watch.continuousSince(0).get(0).name());
    }

    @Test
    void aWeekRunsFromMondayMidnightToSundayInSeoul() {
        // 2026-12-20은 일요일
        long sundayNight = ZonedDateTime.of(2026, 12, 20, 23, 59, 0, 0, SEOUL).toInstant().toEpochMilli();
        var week = WeeklyArrivals.Week.of(sundayNight, 0, SEOUL);
        assertEquals(LocalDate.of(2026, 12, 14), week.start());
        assertEquals(LocalDate.of(2026, 12, 20), week.end());
        assertEquals(ZonedDateTime.of(2026, 12, 14, 0, 0, 0, 0, SEOUL).toInstant().toEpochMilli(), week.fromMillis());
        assertEquals(ZonedDateTime.of(2026, 12, 21, 0, 0, 0, 0, SEOUL).toInstant().toEpochMilli(), week.toMillis());

        long mondayMidnight = week.toMillis();
        assertEquals(LocalDate.of(2026, 12, 21), WeeklyArrivals.Week.of(mondayMidnight, 0, SEOUL).start());
        assertEquals(LocalDate.of(2026, 12, 14), WeeklyArrivals.Week.of(mondayMidnight, 1, SEOUL).start(), "지난주");
        assertThrows(IllegalArgumentException.class, () -> WeeklyArrivals.Week.of(0, -1, SEOUL));
    }

    @Test
    void aReportFillsMissingReasonsWithZero() {
        var report = new WeeklyArrivals.Report(Map.of(AdvanceReason.TIMEOUT, 2, AdvanceReason.NO_STAFF_AT_START, 1),
                List.of());
        assertEquals(0, report.byReason().get(AdvanceReason.HANDOVER_FAILED));
        assertEquals(3, report.total());
    }
}
