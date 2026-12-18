package kr.shkworld.shktown.core.parttime;

import java.time.Duration;

/**
 * 잠수 알바 급여 규칙 (아르바이트 기획서 3나·3다): 현실 시간 {@code periodMinutes}(기본 10분)을 채울 때마다 그때 적용 중인
 * 시급의 periodMinutes/60을 지급하고, 최대 연속 근무(일반 {@code maxMinutes}·프리미엄 {@code premiumMaxMinutes})에
 * 도달하면 마지막 급여를 지급한 뒤 퇴근한다. 일반과 프리미엄의 시급은 같다. 시급은 {@code wageUnit}(기본 600원) 단위다.
 * 한 번 지급액이 원 단위로 나누어떨어지지 않는 조합은 거부한다 (반올림으로 급여가 바뀌지 않게).
 *
 * @param hourlyWage 기본 시급 (시급 변경 일정이 없을 때). 변경은 {@link PartTimeWages}
 */
public record PartTimePay(long hourlyWage, int maxMinutes, int premiumMaxMinutes, int periodMinutes, long wageUnit) {
    public static final int DEFAULT_PERIOD_MINUTES = 10;
    public static final long DEFAULT_WAGE_UNIT = 600;
    /** 기획서 3나: 프리미엄 1회 최대 6시간 (PREMIUM-REQ-009). */
    public static final int DEFAULT_PREMIUM_MAX_MINUTES = 360;

    /** 기획서 기본 주기(10분)·단위(600원)·프리미엄 6시간. */
    public PartTimePay(long hourlyWage, int maxMinutes) {
        this(hourlyWage, maxMinutes, DEFAULT_PREMIUM_MAX_MINUTES, DEFAULT_PERIOD_MINUTES, DEFAULT_WAGE_UNIT);
    }

    public PartTimePay {
        if (periodMinutes < 1 || periodMinutes > 60 || 60 % periodMinutes != 0) {
            throw new IllegalArgumentException("급여 주기는 60을 나누는 1~60분이어야 합니다: " + periodMinutes);
        }
        if (wageUnit < 1) {
            throw new IllegalArgumentException("시급 단위는 1원 이상이어야 합니다: " + wageUnit);
        }
        checkWage(hourlyWage, periodMinutes, wageUnit);
        if (maxMinutes < periodMinutes) {
            throw new IllegalArgumentException("최대 근무 시간은 급여 주기(" + periodMinutes + "분) 이상이어야 합니다: " + maxMinutes);
        }
        if (premiumMaxMinutes < maxMinutes) {
            throw new IllegalArgumentException("프리미엄 최대 근무 시간은 일반(" + maxMinutes + "분) 이상이어야 합니다: "
                    + premiumMaxMinutes);
        }
    }

    private static void checkWage(long hourlyWage, int periodMinutes, long wageUnit) {
        if (hourlyWage <= 0 || hourlyWage % wageUnit != 0) {
            throw new IllegalArgumentException("시급은 " + wageUnit + "원 단위의 양수여야 합니다: " + hourlyWage);
        }
        if (hourlyWage * periodMinutes % 60 != 0) {
            throw new IllegalArgumentException("시급 " + hourlyWage + "원을 " + periodMinutes + "분 단위로 나누면 원 단위가 맞지 않습니다.");
        }
    }

    /** 바뀐 시급도 기본 시급과 같은 규칙(단위·원 단위 지급액)을 지켜야 한다. */
    public void checkWage(long hourlyWage) {
        checkWage(hourlyWage, periodMinutes, wageUnit);
    }

    public Duration period() {
        return Duration.ofMinutes(periodMinutes);
    }

    /** 기본 시급의 한 번 지급액. */
    public long perPeriod() {
        return perPeriod(hourlyWage);
    }

    /** {@code hourlyWage}를 적용할 때 한 번 지급액. */
    public long perPeriod(long hourlyWage) {
        return hourlyWage * periodMinutes / 60;
    }

    public int maxMinutes(boolean premium) {
        return premium ? premiumMaxMinutes : maxMinutes;
    }

    /** 한 번의 근무에서 지급하는 최대 횟수. */
    public int maxPeriods(boolean premium) {
        return maxMinutes(premium) / periodMinutes;
    }

    /**
     * 6시간(프리미엄) 근무 중 프리미엄이 만료됐을 때 그 근무를 끝내야 하는지 (개발자 결정 2026-12-18 ⑥: 만료 시점에 바로 반영).
     * 이미 일반 한도만큼 급여를 받았으면(일반 한도를 넘겨 일하는 중) 끝낸다. 아니면 일반 근무로 바꿔 일반 한도까지 잇는다
     * [구현 판단]. 끝낼 때 정산은 조기 종료와 같다: 받은 급여는 유지하고 주기를 못 채운 시간은 버린다.
     */
    public boolean endsWhenPremiumLapses(int paid) {
        return paid >= maxPeriods(false);
    }

    /** 근무 중 프리미엄 상태가 바뀔 때 할 일 ({@link #premiumChange}). */
    public enum PremiumChange {
        /** 그대로 둔다. */
        NONE,
        /** 프리미엄 근무를 일반 근무로 바꿔 일반 한도까지 잇는다. */
        TO_REGULAR,
        /** 프리미엄이 만료됐고 일반 한도를 이미 채웠으니 그 자리에서 끝낸다. */
        END,
        /** 일반 한도에 닿았을 때 프리미엄이면 6시간 근무로 늘린다 (근무 중 구매·접속 직후 캐시 로딩 전 시작 보정). */
        EXTEND
    }

    /**
     * 근무의 프리미엄 여부({@code shiftPremium})와 지금의 프리미엄 여부({@code premiumNow}), 받은 횟수로 할 일을 정한다.
     * 근무 틱마다 한 번, 급여를 준 직후 한 번 부른다. 만료는 언제든 바로 반영하고(⑥), 늘리기는 일반 한도에 닿았을 때만 한다.
     */
    public PremiumChange premiumChange(boolean shiftPremium, boolean premiumNow, int paid) {
        if (shiftPremium && !premiumNow) {
            return endsWhenPremiumLapses(paid) ? PremiumChange.END : PremiumChange.TO_REGULAR;
        }
        if (!shiftPremium && premiumNow && paid >= maxPeriods(false)) {
            return PremiumChange.EXTEND;
        }
        return PremiumChange.NONE;
    }

    /** {@code paid}번 지급한 근무가 {@code elapsed}만큼 지났을 때 다음 급여를 줄 차례인지. */
    public boolean due(Duration elapsed, int paid, boolean premium) {
        return paid < maxPeriods(premium) && elapsed.compareTo(period().multipliedBy(paid + 1L)) >= 0;
    }
}
