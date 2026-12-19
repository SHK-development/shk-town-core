package kr.shkworld.shktown.core.cityhall;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 시청 주간 안내 기록 (시청 기획서 2.바, {@code /시청 주간 기록}): 심화 튜토리얼 이동 총건수, 이동 사유별 건수, 직원 이름별
 * 안내 지연 누적 횟수. 한 주는 월요일 0시부터 일요일 24시까지다(상점 주간 집계와 같다, 일요일에 그 주 기록을 올린다).
 */
public final class WeeklyArrivals {
    private WeeklyArrivals() {}

    /** @param fromMillis 이상, {@code toMillis} 미만 */
    public record Week(LocalDate start, long fromMillis, long toMillis) {
        /** {@code weeksAgo}: 0이면 이번 주, 1이면 지난주. */
        public static Week of(long now, int weeksAgo, ZoneId zone) {
            if (weeksAgo < 0) {
                throw new IllegalArgumentException("weeksAgo는 0 이상입니다: " + weeksAgo);
            }
            var start = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                    .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(weeksAgo);
            return new Week(start, start.atStartOfDay(zone).toInstant().toEpochMilli(),
                    start.plusWeeks(1).atStartOfDay(zone).toInstant().toEpochMilli());
        }

        /** 일요일. */
        public LocalDate end() {
            return start.plusDays(6);
        }
    }

    /** @param count 이번 주 누적 횟수 */
    public record Delay(String name, int count) {}

    /**
     * @param byReason 사유별 건수. 없는 사유는 0
     * @param delays   직원별 안내 지연, 많은 순(같으면 이름순)
     */
    public record Report(Map<Arrival.AdvanceReason, Integer> byReason, List<Delay> delays) {
        public Report {
            var copy = new EnumMap<Arrival.AdvanceReason, Integer>(Arrival.AdvanceReason.class);
            for (var reason : Arrival.AdvanceReason.values()) {
                copy.put(reason, byReason.getOrDefault(reason, 0));
            }
            byReason = Collections.unmodifiableMap(copy);
            delays = List.copyOf(delays);
        }

        public int total() {
            return byReason.values().stream().mapToInt(Integer::intValue).sum();
        }
    }
}
