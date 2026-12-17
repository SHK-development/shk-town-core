package kr.shkworld.shktown.core.parttime;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 시급 변경 일정 (아르바이트 기획서 3다 c·e): 바뀐 시급은 월요일 00시 01분부터 적용하고, 그 시각 뒤에 처음 오는 급여 지급에
 * 새 시급을 쓴다. 이미 근무 중인 사람도 다음 지급부터 새 시급을 받는다.
 * 변경을 정하는 절차(대통령)는 대통령 기획서에서 다룬다. 그 전까지는 운영진이 설정에 적는다 [임시].
 *
 * @param pay     기본 시급·단위 규칙
 * @param changes 적용 시각 순서의 변경 (같은 시각은 하나만)
 */
public record PartTimeWages(PartTimePay pay, List<Change> changes) {
    /** 변경 시급 적용 시각 (월요일). */
    public static final LocalTime APPLY_TIME = LocalTime.of(0, 1);

    /** @param from 적용 시각 (월요일 00:01) */
    public record Change(Instant from, long hourlyWage) {}

    public PartTimeWages {
        var sorted = new ArrayList<>(changes);
        sorted.sort(Comparator.comparing(Change::from));
        for (int i = 0; i < sorted.size(); i++) {
            pay.checkWage(sorted.get(i).hourlyWage());
            if (i > 0 && sorted.get(i - 1).from().equals(sorted.get(i).from())) {
                throw new IllegalArgumentException("같은 시각에 시급 변경이 두 개 있습니다: " + sorted.get(i).from());
            }
        }
        changes = List.copyOf(sorted);
    }

    /** 변경이 없는 일정. */
    public static PartTimeWages fixed(PartTimePay pay) {
        return new PartTimeWages(pay, List.of());
    }

    /** {@code monday} 00:01({@code zone})에 적용하는 변경. 월요일이 아니면 거부한다. */
    public static Change onMonday(LocalDate monday, long hourlyWage, ZoneId zone) {
        if (monday.getDayOfWeek() != DayOfWeek.MONDAY) {
            throw new IllegalArgumentException("시급 변경은 월요일부터 적용합니다: " + monday + " (" + monday.getDayOfWeek() + ")");
        }
        return new Change(monday.atTime(APPLY_TIME).atZone(zone).toInstant(), hourlyWage);
    }

    /** {@code now}에 적용 중인 시급. */
    public long hourlyAt(Instant now) {
        long wage = pay.hourlyWage();
        for (var change : changes) {
            if (now.isBefore(change.from())) {
                break;
            }
            wage = change.hourlyWage();
        }
        return wage;
    }

    /** {@code now}에 지급하는 한 번 지급액. */
    public long perPeriodAt(Instant now) {
        return pay.perPeriod(hourlyAt(now));
    }
}
