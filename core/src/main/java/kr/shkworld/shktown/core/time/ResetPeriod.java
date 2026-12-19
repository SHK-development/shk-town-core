package kr.shkworld.shktown.core.time;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 일일 퀘스트(납품 등)의 리셋 주기 (time.yml {@code reset.daily-quest}). 24시간(그리고 그 배수)은 시간대의 자정 경계이고,
 * 하루를 나누는 주기(1h 등)는 그 시간대의 정시 경계다.
 *
 * <p>기간 번호로 {@link #periodStart}, 곧 이 주기가 시작된 시각(epoch 초)을 쓴다. 주기를 바꿔도 번호가 같은 단위(시각)라서
 * 이미 저장된 번호와 충돌하지 않는다: 저장된 번호 이상이면 "이번 주기에 이미 했다"는 비교가 24h에서 1h로, 1h에서 24h로 바꿔도
 * 그대로 맞다. (옛 epochDay 값은 훨씬 작아 "하지 않음"으로 읽힌다.)
 */
public final class ResetPeriod {
    private static final long DAY_SECONDS = 86_400;

    /** 정식 값 24시간. */
    public static final ResetPeriod DAILY = new ResetPeriod(DAY_SECONDS);

    private final long seconds;

    private ResetPeriod(long seconds) {
        this.seconds = seconds;
    }

    /** {@code 24h}·{@code 1h}·{@code 30m}·{@code 2d}처럼 읽는다. 하루를 나누어떨어지거나 하루의 배수여야 한다. */
    public static ResetPeriod parse(String text) {
        if (text == null || text.length() < 2) {
            throw new IllegalArgumentException("주기는 24h, 1h, 30m처럼 적어야 합니다: " + text);
        }
        var trimmed = text.trim().toLowerCase(java.util.Locale.ROOT);
        long amount;
        try {
            amount = Long.parseLong(trimmed.substring(0, trimmed.length() - 1));
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("주기는 24h, 1h, 30m처럼 적어야 합니다: " + text);
        }
        long unit = switch (trimmed.charAt(trimmed.length() - 1)) {
            case 'm' -> 60;
            case 'h' -> 3_600;
            case 'd' -> DAY_SECONDS;
            default -> throw new IllegalArgumentException("주기 단위는 m, h, d 중 하나입니다: " + text);
        };
        return of(Duration.ofSeconds(Math.multiplyExact(amount, unit)));
    }

    public static ResetPeriod of(Duration period) {
        long seconds = period.getSeconds();
        if (seconds <= 0 || period.getNano() != 0) {
            throw new IllegalArgumentException("주기는 1초 이상의 정수 초여야 합니다: " + period);
        }
        if (seconds % DAY_SECONDS != 0 && DAY_SECONDS % seconds != 0) {
            throw new IllegalArgumentException("주기는 하루를 나누어떨어지거나 하루의 배수여야 합니다 (경계가 정시·자정이 되도록): " + period);
        }
        return new ResetPeriod(seconds);
    }

    public Duration duration() {
        return Duration.ofSeconds(seconds);
    }

    /** {@code now}가 속한 주기의 시작 시각(epoch 초). 같은 주기 안에서는 같고, 경계를 지나면 커진다. */
    public long periodStart(Instant now, ZoneId zone) {
        if (seconds % DAY_SECONDS == 0) {
            long days = seconds / DAY_SECONDS;
            long firstDay = Math.floorDiv(LocalDate.ofInstant(now, zone).toEpochDay(), days) * days;
            return LocalDate.ofEpochDay(firstDay).atStartOfDay(zone).toEpochSecond();
        }
        long offset = zone.getRules().getOffset(now).getTotalSeconds();
        return Math.floorDiv(now.getEpochSecond() + offset, seconds) * seconds - offset;
    }
}
