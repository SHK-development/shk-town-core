package kr.shkworld.shktown.core.transit;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 택시 요금 (TRANSIT-DEC-003 임시 결정 2026-12-18, 원문 미정; POL-104 개발자 확정 2026-12-20). 미터 요금은
 * {@code 기본요금 + 블록당 요금 x 거리}를 올림해 최소·최대 요금 사이로 맞춘 값이다. 같은 월드는 직선 거리로 계산한다.
 *
 * <p>월드가 다르면(2섬행) 좌표 거리가 의미 없으므로 [임시 해석] 다음을 거리로 본다: 출발지에서 출발 월드의 섬 연결 지점
 * (그 월드에서 가장 가까운 기차역)까지 + 섬 간 기준 거리({@code inter-island-distance}) + 도착 월드의 섬 연결 지점에서
 * 목적지까지. 기차역이 없는 월드는 그쪽 구간을 0으로 본다. 이 거리로 구한 미터 요금에 시외할증
 * ({@code cross-world-surcharge-percent})을 붙인다. 값은 transit.yml의 {@code taxi.provisional}이며 요금은 언제나
 * 1원 이상이다.
 */
public final class TaxiFare {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private TaxiFare() {
    }

    public static long fare(TransitConfig.TaxiProvisional values, TransitNetwork network, Station from, Station to) {
        boolean crossWorld = !from.world().equals(to.world());
        double distance = crossWorld ? crossWorldDistance(values, network, from, to) : distance(from, to);
        var raw = values.perBlock().multiply(BigDecimal.valueOf(distance)).add(BigDecimal.valueOf(values.baseFare()));
        var metered = Math.max(values.minFare(), Math.min(values.maxFare(), raw.setScale(0, RoundingMode.CEILING).longValue()));
        if (crossWorld) {
            // 시외할증: 미터 요금(최소·최대 적용 뒤)에 비율을 더해 올림
            metered = BigDecimal.valueOf(metered).multiply(HUNDRED.add(values.crossWorldSurchargePercent()))
                    .divide(HUNDRED, 0, RoundingMode.CEILING).longValue();
        }
        return Math.max(1, metered);
    }

    /** 다른 월드로 갈 때 요금에 쓰는 거리(블록): 출발 월드 안의 구간 + 섬 간 기준 거리 + 도착 월드 안의 구간. */
    public static double crossWorldDistance(TransitConfig.TaxiProvisional values, TransitNetwork network, Station from,
                                            Station to) {
        return distanceToGateway(network, from) + values.interIslandDistance() + distanceToGateway(network, to);
    }

    /** 같은 월드의 3차원 직선 거리(블록). */
    public static double distance(Station from, Station to) {
        double dx = from.x() - to.x();
        double dy = from.y() - to.y();
        double dz = from.z() - to.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** 그 월드의 섬 연결 지점(기차역) 중 가장 가까운 곳까지의 거리. 기차역이 없는 월드는 0. */
    private static double distanceToGateway(TransitNetwork network, Station station) {
        double best = Double.POSITIVE_INFINITY;
        for (var gateway : network.stations(TransitMode.TRAIN)) {
            if (gateway.world().equals(station.world())) {
                best = Math.min(best, distance(station, gateway));
            }
        }
        return Double.isInfinite(best) ? 0 : best;
    }
}
