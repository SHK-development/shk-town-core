package kr.shkworld.shktown.core.transit;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 택시 요금 (TRANSIT-DEC-003 임시 결정 2026-12-18, 원문 미정). 같은 월드는 {@code 기본요금 + 블록당 요금 x 직선 거리}를
 * 올림해 최소·최대 요금 사이로 맞추고, 월드가 다르면 거리와 관계없이 월드 간 고정 요금이다. 값은 transit.yml의
 * {@code taxi.provisional}이며 요금은 언제나 1원 이상이다.
 */
public final class TaxiFare {
    private TaxiFare() {
    }

    public static long fare(TransitConfig.TaxiProvisional values, Station from, Station to) {
        if (!from.world().equals(to.world())) {
            return Math.max(1, values.crossWorldFare());
        }
        var raw = values.perBlock().multiply(BigDecimal.valueOf(distance(from, to))).add(BigDecimal.valueOf(values.baseFare()));
        var rounded = raw.setScale(0, RoundingMode.CEILING).longValue();
        return Math.max(1, Math.max(values.minFare(), Math.min(values.maxFare(), rounded)));
    }

    /** 같은 월드의 3차원 직선 거리(블록). */
    public static double distance(Station from, Station to) {
        double dx = from.x() - to.x();
        double dy = from.y() - to.y();
        double dz = from.z() - to.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
