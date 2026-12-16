package kr.shkworld.shktown.core.parttime;

import java.time.Duration;

/**
 * 잠수 알바 급여 규칙 (아르바이트 기획서 3다): 현실 시간 {@code periodMinutes}(기본 10분)을 채울 때마다 시급의
 * periodMinutes/60을 지급하고, 최대 연속 근무에 도달하면 마지막 급여를 지급한 뒤 퇴근한다. 시급은 {@code wageUnit}
 * (기본 600원) 단위다. 한 번 지급액이 원 단위로 나누어떨어지지 않는 조합은 거부한다 (반올림으로 급여가 바뀌지 않게).
 */
public record PartTimePay(long hourlyWage, int maxMinutes, int periodMinutes, long wageUnit) {
    public static final int DEFAULT_PERIOD_MINUTES = 10;
    public static final long DEFAULT_WAGE_UNIT = 600;

    /** 기획서 기본 주기(10분)·단위(600원). */
    public PartTimePay(long hourlyWage, int maxMinutes) {
        this(hourlyWage, maxMinutes, DEFAULT_PERIOD_MINUTES, DEFAULT_WAGE_UNIT);
    }

    public PartTimePay {
        if (periodMinutes < 1 || periodMinutes > 60 || 60 % periodMinutes != 0) {
            throw new IllegalArgumentException("급여 주기는 60을 나누는 1~60분이어야 합니다: " + periodMinutes);
        }
        if (wageUnit < 1) {
            throw new IllegalArgumentException("시급 단위는 1원 이상이어야 합니다: " + wageUnit);
        }
        if (hourlyWage <= 0 || hourlyWage % wageUnit != 0) {
            throw new IllegalArgumentException("시급은 " + wageUnit + "원 단위의 양수여야 합니다: " + hourlyWage);
        }
        if (hourlyWage * periodMinutes % 60 != 0) {
            throw new IllegalArgumentException("시급 " + hourlyWage + "원을 " + periodMinutes + "분 단위로 나누면 원 단위가 맞지 않습니다.");
        }
        if (maxMinutes < periodMinutes) {
            throw new IllegalArgumentException("최대 근무 시간은 급여 주기(" + periodMinutes + "분) 이상이어야 합니다: " + maxMinutes);
        }
    }

    public Duration period() {
        return Duration.ofMinutes(periodMinutes);
    }

    public long perPeriod() {
        return hourlyWage * periodMinutes / 60;
    }

    /** 한 번의 근무에서 지급하는 최대 횟수. */
    public int maxPeriods() {
        return maxMinutes / periodMinutes;
    }

    /** {@code paid}번 지급한 근무가 {@code elapsed}만큼 지났을 때 다음 급여를 줄 차례인지. */
    public boolean due(Duration elapsed, int paid) {
        return paid < maxPeriods() && elapsed.compareTo(period().multipliedBy(paid + 1L)) >= 0;
    }
}
