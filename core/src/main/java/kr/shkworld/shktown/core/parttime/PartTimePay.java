package kr.shkworld.shktown.core.parttime;

import java.time.Duration;

/**
 * 잠수 알바 급여 규칙 (아르바이트 기획서 3다): 현실 시간 10분을 채울 때마다 시급의 1/6을 지급하고, 최대 연속 근무에
 * 도달하면 마지막 급여를 지급한 뒤 퇴근한다. 시급은 600원 단위다.
 */
public record PartTimePay(long hourlyWage, int maxMinutes) {
    public static final Duration PERIOD = Duration.ofMinutes(10);

    public PartTimePay {
        if (hourlyWage <= 0 || hourlyWage % 600 != 0) {
            throw new IllegalArgumentException("시급은 600원 단위의 양수여야 합니다: " + hourlyWage);
        }
        if (maxMinutes < PERIOD.toMinutes()) {
            throw new IllegalArgumentException("최대 근무 시간은 10분 이상이어야 합니다: " + maxMinutes);
        }
    }

    public long perPeriod() {
        return hourlyWage / 6;
    }

    /** 한 번의 근무에서 지급하는 최대 횟수. */
    public int maxPeriods() {
        return (int) (maxMinutes / PERIOD.toMinutes());
    }

    /** {@code paid}번 지급한 근무가 {@code elapsed}만큼 지났을 때 다음 급여를 줄 차례인지. */
    public boolean due(Duration elapsed, int paid) {
        return paid < maxPeriods() && elapsed.compareTo(PERIOD.multipliedBy(paid + 1L)) >= 0;
    }
}
