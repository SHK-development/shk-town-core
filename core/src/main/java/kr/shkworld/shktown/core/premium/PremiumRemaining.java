package kr.shkworld.shktown.core.premium;

import java.time.Duration;

/** 프리미엄 남은 기간 (PREMIUM-REQ-008 표시용). 분 아래는 버린다. 지났거나 음수면 0. */
public record PremiumRemaining(long days, long hours, long minutes) {
    public static PremiumRemaining of(Duration left) {
        long total = left.isNegative() ? 0 : left.toMinutes();
        return new PremiumRemaining(total / (24 * 60), total / 60 % 24, total % 60);
    }
}
