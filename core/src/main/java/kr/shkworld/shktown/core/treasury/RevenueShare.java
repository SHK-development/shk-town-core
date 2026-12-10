package kr.shkworld.shktown.core.treasury;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.TreeMap;

/**
 * 거래 수입 중 국고로 귀속되는 몫의 계산 (S14). 비율은 기본 0%이며 설정으로만 켠다 (세율은 미확정 정책).
 * 금액은 원 단위 내림이다: 국고가 실제 출금액보다 많이 받을 수 없다.
 */
public final class RevenueShare {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private final Map<String, BigDecimal> percentBySource;

    public RevenueShare(Map<String, BigDecimal> percentBySource) {
        var copy = new TreeMap<String, BigDecimal>();
        percentBySource.forEach((source, percent) -> {
            if (percent == null || percent.signum() < 0 || percent.compareTo(HUNDRED) > 0) {
                throw new IllegalArgumentException("국고 귀속 비율은 0~100이어야 합니다: " + source + "=" + percent);
            }
            copy.put(source, percent);
        });
        this.percentBySource = Map.copyOf(copy);
    }

    public static RevenueShare none() {
        return new RevenueShare(Map.of());
    }

    /** 이 수입원의 국고 귀속액. 비율이 없거나 0이면 0. */
    public long amount(String source, BigDecimal paid) {
        var percent = percentBySource.get(source);
        if (percent == null || percent.signum() == 0 || paid == null || paid.signum() <= 0) {
            return 0;
        }
        return paid.multiply(percent).divide(HUNDRED, 0, RoundingMode.DOWN).longValueExact();
    }

    public Map<String, BigDecimal> percents() {
        return percentBySource;
    }
}
