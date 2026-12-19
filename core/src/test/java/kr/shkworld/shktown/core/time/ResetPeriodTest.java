package kr.shkworld.shktown.core.time;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResetPeriodTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private static Instant seoul(int month, int day, int hour, int minute, int second) {
        return LocalDateTime.of(2026, month, day, hour, minute, second).atZone(SEOUL).toInstant();
    }

    @Test
    void twentyFourHoursSwitchesAtSeoulMidnight() {
        var daily = ResetPeriod.parse("24h");

        long before = daily.periodStart(seoul(12, 20, 23, 59, 59), SEOUL);
        long after = daily.periodStart(seoul(12, 21, 0, 0, 0), SEOUL);

        // 자정 1초 전과 자정은 다른 기간, 하루 안에서는 같다
        assertNotEquals(before, after);
        assertEquals(before, daily.periodStart(seoul(12, 20, 0, 0, 0), SEOUL));
        assertEquals(after, daily.periodStart(seoul(12, 21, 23, 59, 59), SEOUL));
        // 기간 번호는 그 자정의 시각이다 (KST 자정 = 전날 15:00 UTC)
        assertEquals(seoul(12, 21, 0, 0, 0).getEpochSecond(), after);
    }

    @Test
    void twentyFourHoursMatchesTheLocalDateBoundaryOfTheOldEpochDayComparison() {
        var daily = ResetPeriod.DAILY;
        var start = seoul(12, 1, 0, 0, 0);
        // 한 달 동안 30분 간격으로 보아도 "날짜가 같다"와 "기간 번호가 같다"가 항상 같다
        for (int i = 0; i < 31 * 48; i++) {
            var a = start.plusSeconds(i * 1800L);
            var b = a.plusSeconds(1800);
            boolean sameDate = a.atZone(SEOUL).toLocalDate().equals(b.atZone(SEOUL).toLocalDate());
            assertEquals(sameDate, daily.periodStart(a, SEOUL) == daily.periodStart(b, SEOUL));
        }
    }

    @Test
    void oneHourSwitchesAtTheTopOfTheHour() {
        var hourly = ResetPeriod.parse("1h");

        long before = hourly.periodStart(seoul(12, 20, 10, 59, 59), SEOUL);
        long after = hourly.periodStart(seoul(12, 20, 11, 0, 0), SEOUL);

        assertNotEquals(before, after);
        assertEquals(before, hourly.periodStart(seoul(12, 20, 10, 0, 0), SEOUL));
        assertEquals(after, hourly.periodStart(seoul(12, 20, 11, 59, 59), SEOUL));
        assertEquals(seoul(12, 20, 11, 0, 0).getEpochSecond(), after);
    }

    @Test
    void halfHourZoneOffsetsStillSplitOnTheLocalHour() {
        // 인도(+5:30)에서도 정시는 현지 정시다
        var india = ZoneId.of("Asia/Kolkata");
        var hourly = ResetPeriod.parse("1h");
        var at = LocalDateTime.of(2026, 12, 20, 10, 30).atZone(india).toInstant();

        assertEquals(LocalDateTime.of(2026, 12, 20, 10, 0).atZone(india).toEpochSecond(), hourly.periodStart(at, india));
    }

    @Test
    void multiplesOfADayAlsoBreakAtMidnight() {
        var twoDays = ResetPeriod.parse("48h");

        long a = twoDays.periodStart(seoul(12, 20, 12, 0, 0), SEOUL);
        long b = twoDays.periodStart(seoul(12, 21, 12, 0, 0), SEOUL);
        long c = twoDays.periodStart(seoul(12, 22, 12, 0, 0), SEOUL);

        // 이틀 중 어느 날이든 같은 기간이고, 그다음 날 자정부터 다음 기간 (둘 중 한 경계는 20/21일 사이 또는 21/22일 사이)
        assertTrue(a == b || b == c);
        assertNotEquals(a, c);
        assertEquals(0, Math.floorMod(a - seoul(12, 20, 0, 0, 0).getEpochSecond(), 86_400));
    }

    @Test
    void periodNumbersStayComparableWhenThePeriodIsChanged() {
        var daily = ResetPeriod.parse("24h");
        var hourly = ResetPeriod.parse("1h");
        var delivered = seoul(12, 20, 14, 30, 0);

        // 24h로 납품한 기록(그날 자정)은 1h 주기로 바꾼 뒤 같은 시각의 주기 번호보다 작아 "다시 가능"이고,
        long storedByDaily = daily.periodStart(delivered, SEOUL);
        assertTrue(storedByDaily < hourly.periodStart(delivered, SEOUL));
        // 1h로 납품한 기록(14:00)을 24h로 되돌려도 그날 자정(번호)보다 크거나 같아 같은 날에는 "완료"이며 영원히 막히지 않는다.
        long storedByHourly = hourly.periodStart(delivered, SEOUL);
        assertTrue(storedByHourly >= daily.periodStart(delivered, SEOUL));
        assertTrue(storedByHourly < daily.periodStart(seoul(12, 21, 0, 0, 0), SEOUL));
        // 옛 epochDay 값(수만)은 어느 번호보다 작아 "하지 않음"으로 읽힌다
        assertTrue(20_807 < storedByDaily);
    }

    @Test
    void twoHourBoundaryIsExactlyAtTheEvenHourInSeoul() {
        var twoHours = ResetPeriod.parse("2h");

        long before = twoHours.periodStart(seoul(12, 20, 1, 59, 59), SEOUL);
        long after = twoHours.periodStart(seoul(12, 20, 2, 0, 0), SEOUL);

        assertNotEquals(before, after);
        assertEquals(seoul(12, 20, 0, 0, 0).getEpochSecond(), before);
        assertEquals(seoul(12, 20, 2, 0, 0).getEpochSecond(), after);
        assertEquals(before, twoHours.periodStart(seoul(12, 20, 0, 0, 0), SEOUL));
        assertEquals(after, twoHours.periodStart(seoul(12, 20, 3, 59, 59), SEOUL));
        // 하루 12번, 자정에도 짝수 시각에 맞물린다
        assertEquals(seoul(12, 21, 0, 0, 0).getEpochSecond(), twoHours.periodStart(seoul(12, 21, 0, 0, 1), SEOUL));
        assertEquals(seoul(12, 20, 22, 0, 0).getEpochSecond(), twoHours.periodStart(seoul(12, 20, 23, 59, 59), SEOUL));
    }

    @Test
    void sameInstantAlwaysGivesTheSamePeriodSoARestartChangesNothing() {
        var twoHours = ResetPeriod.parse("2h");
        var at = seoul(12, 20, 5, 17, 3);
        // 메모리 상태 없이 시각만으로 정해진다: 새 객체로 다시 만들어도 같다
        assertEquals(twoHours.periodStart(at, SEOUL), ResetPeriod.parse("2h").periodStart(at, SEOUL));
        assertEquals(twoHours.nextStart(at, SEOUL), ResetPeriod.parse("2h").nextStart(at, SEOUL));
    }

    @Test
    void nextStartIsTheExclusiveEndOfThePeriod() {
        var twoHours = ResetPeriod.parse("2h");
        assertEquals(seoul(12, 20, 2, 0, 0), twoHours.nextStart(seoul(12, 20, 1, 59, 59), SEOUL));
        assertEquals(seoul(12, 20, 4, 0, 0), twoHours.nextStart(seoul(12, 20, 2, 0, 0), SEOUL));
        assertEquals(seoul(12, 21, 0, 0, 0), ResetPeriod.parse("24h").nextStart(seoul(12, 20, 12, 0, 0), SEOUL));
        // 이틀 주기는 epoch 날짜에 맞춰 끊기므로 첫날을 periodStart로 구한다: 그 이틀 뒤 자정
        var twoDays = ResetPeriod.parse("48h");
        var firstDay = Instant.ofEpochSecond(twoDays.periodStart(seoul(12, 20, 12, 0, 0), SEOUL)).atZone(SEOUL).toLocalDate();
        assertEquals(firstDay.plusDays(2).atStartOfDay(SEOUL).toInstant(), twoDays.nextStart(seoul(12, 20, 12, 0, 0), SEOUL));
        assertEquals(seoul(12, 20, 11, 0, 0), ResetPeriod.parse("1h").nextStart(seoul(12, 20, 10, 59, 59), SEOUL));
    }

    @Test
    void resetTextReadsNaturallyAtEveryPeriod() {
        var noon = seoul(12, 20, 12, 0, 0);
        assertEquals("00:00", ResetPeriod.parse("24h").resetText(noon, SEOUL), "24h는 자정");
        assertEquals("14:00", ResetPeriod.parse("2h").resetText(noon, SEOUL));
        assertEquals("13:00", ResetPeriod.parse("1h").resetText(noon, SEOUL));
        assertEquals("12:30", ResetPeriod.parse("30m").resetText(seoul(12, 20, 12, 15, 0), SEOUL));
        var twoDays = ResetPeriod.parse("48h");
        var firstDay = Instant.ofEpochSecond(twoDays.periodStart(noon, SEOUL)).atZone(SEOUL).toLocalDate();
        var nextDay = firstDay.plusDays(2);
        assertEquals(nextDay.getMonthValue() + "/" + nextDay.getDayOfMonth() + " 00:00",
                twoDays.resetText(firstDay.atTime(12, 0).atZone(SEOUL).toInstant(), SEOUL), "24시간보다 멀면 날짜도 보인다");
    }

    @Test
    void lengthTextNamesThePeriod() {
        assertEquals("하루", ResetPeriod.parse("24h").lengthText());
        assertEquals("2일", ResetPeriod.parse("48h").lengthText());
        assertEquals("2시간", ResetPeriod.parse("2h").lengthText());
        assertEquals("1시간", ResetPeriod.parse("1h").lengthText());
        assertEquals("30분", ResetPeriod.parse("30m").lengthText());
        assertEquals("1시간 30분", ResetPeriod.parse("90m").lengthText());
    }

    @Test
    void rejectsPeriodsThatWouldNotLandOnMidnightOrTheHour() {
        assertThrows(IllegalArgumentException.class, () -> ResetPeriod.parse("5h"));
        assertThrows(IllegalArgumentException.class, () -> ResetPeriod.parse("36h"));
        assertThrows(IllegalArgumentException.class, () -> ResetPeriod.parse("0h"));
        assertThrows(IllegalArgumentException.class, () -> ResetPeriod.parse("-1h"));
        assertThrows(IllegalArgumentException.class, () -> ResetPeriod.parse("abc"));
        assertThrows(IllegalArgumentException.class, () -> ResetPeriod.parse("24x"));
        assertThrows(IllegalArgumentException.class, () -> ResetPeriod.parse(null));
        assertThrows(IllegalArgumentException.class, () -> ResetPeriod.of(Duration.ofMillis(1500)));
        assertEquals(Duration.ofMinutes(30), ResetPeriod.parse("30m").duration());
        assertEquals(Duration.ofDays(2), ResetPeriod.parse("2d").duration());
    }
}
