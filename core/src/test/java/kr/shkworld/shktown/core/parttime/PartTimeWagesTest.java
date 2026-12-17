package kr.shkworld.shktown.core.parttime;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 시급 변경은 월요일 00:01부터, 그 뒤 처음 오는 지급에 적용한다 (아르바이트 기획서 3다 e). */
class PartTimeWagesTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final PartTimePay pay = new PartTimePay(9_000, 180);

    private static java.time.Instant at(String time) {
        return LocalDateTime.parse(time).atZone(SEOUL).toInstant();
    }

    @Test
    void changeAppliesFromMondayOneMinutePastMidnight() {
        // 2026-12-28은 월요일
        var wages = new PartTimeWages(pay, List.of(PartTimeWages.onMonday(LocalDate.of(2026, 12, 28), 9_600, SEOUL)));
        assertEquals(9_000, wages.hourlyAt(at("2026-12-27T23:59:59")));
        assertEquals(9_000, wages.hourlyAt(at("2026-12-28T00:00:59")), "00:00에는 아직 옛 시급");
        assertEquals(9_600, wages.hourlyAt(at("2026-12-28T00:01")));
        assertEquals(1_600, wages.perPeriodAt(at("2026-12-28T00:05")), "그 뒤 처음 오는 지급부터 10분당 100원 오른다");
        assertEquals(1_500, wages.perPeriodAt(at("2026-12-28T00:00:30")));
    }

    @Test
    void laterChangesReplaceEarlierOnesInOrder() {
        var wages = new PartTimeWages(pay, List.of(
                PartTimeWages.onMonday(LocalDate.of(2027, 1, 4), 8_400, SEOUL),
                PartTimeWages.onMonday(LocalDate.of(2026, 12, 28), 9_600, SEOUL)));
        assertEquals(9_600, wages.hourlyAt(at("2027-01-03T12:00")));
        assertEquals(8_400, wages.hourlyAt(at("2027-01-04T00:01")), "내릴 수도 있다");
        assertEquals(9_000, PartTimeWages.fixed(pay).hourlyAt(at("2030-01-01T00:00")));
    }

    @Test
    void rejectsNonMondayBadUnitAndDuplicateTime() {
        assertThrows(IllegalArgumentException.class,
                () -> PartTimeWages.onMonday(LocalDate.of(2026, 12, 29), 9_600, SEOUL), "화요일");
        var monday = LocalDate.of(2026, 12, 28);
        assertThrows(IllegalArgumentException.class,
                () -> new PartTimeWages(pay, List.of(PartTimeWages.onMonday(monday, 9_100, SEOUL))), "600원 단위가 아니다");
        assertThrows(IllegalArgumentException.class, () -> new PartTimeWages(pay, List.of(
                PartTimeWages.onMonday(monday, 9_600, SEOUL), PartTimeWages.onMonday(monday, 10_200, SEOUL))));
    }
}
