package kr.shkworld.shktown.core.transit;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 택시 요금 (TRANSIT-REQ-064). 미터 요금은
 * {@code 기본요금 + 블록당 요금 x 거리}를 올림해 최소·최대 요금 사이로 맞춘 값이다. 거리는 도로를 따라간 거리의
 * 근사값이다({@link #distance}).
 *
 * <p>섬 간 택시를 켰을 때({@code taxi.inter-island}) 다른 섬은 좌표 거리가 의미 없으므로 [임시 해석] 다음을 거리로 본다: 출발지에서 출발 섬의 섬 연결 지점
 * (그 섬에서 가장 가까운 기차역)까지 + 섬 간 기준 거리({@code inter-island-distance}) + 도착 섬의 섬 연결 지점에서
 * 목적지까지. 기차역이 없는 섬은 그쪽 구간을 0으로 본다. 이 거리로 구한 미터 요금에 시외할증
 * ({@code cross-world-surcharge-percent})을 붙인다. 값은 transit.yml의 {@code taxi.provisional}이며 요금은 언제나
 * 1원 이상이다.
 */
public final class TaxiFare {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private TaxiFare() {
    }

    public static long fare(TaxiRates values, TransitNetwork network, Station from, Station to) {
        boolean crossIsland = !from.island().equals(to.island());
        double distance = travelled(values, network, from, to);
        var raw = values.perBlock().multiply(BigDecimal.valueOf(distance)).add(BigDecimal.valueOf(values.baseFare()));
        var metered = Math.max(values.minFare(), Math.min(values.maxFare(), raw.setScale(0, RoundingMode.CEILING).longValue()));
        if (crossIsland) {
            // 시외할증: 미터 요금(최소·최대 적용 뒤)에 비율을 더해 올림
            metered = BigDecimal.valueOf(metered).multiply(HUNDRED.add(values.crossWorldSurchargePercent()))
                    .divide(HUNDRED, 0, RoundingMode.CEILING).longValue();
        }
        return Math.max(1, metered);
    }

    /** 요금과 이동 시간에 쓰는 거리(블록). */
    public static double travelled(TaxiRates values, TransitNetwork network, Station from, Station to) {
        return from.island().equals(to.island()) ? distance(from, to) : crossIslandDistance(values, network, from, to);
    }

    /** 다른 섬으로 갈 때 요금에 쓰는 거리(블록): 출발 섬 안의 구간 + 섬 간 기준 거리 + 도착 섬 안의 구간. */
    public static double crossIslandDistance(TaxiRates values, TransitNetwork network, Station from,
                                            Station to) {
        return distanceToGateway(network, from) + values.interIslandDistance() + distanceToGateway(network, to);
    }

    /**
     * 도로 거리의 근사값(블록): 동서로 간 거리 + 남북으로 간 거리. 도로망 정보가 없어 바둑판형 도로로 본다. 높이는 넣지 않는다.
     * 화면에 보이는 거리로 요금을 검산할 수 있게 선 블록끼리 재며, 블록 안의 위치(소수점)는 버린다 (TRANSIT-OPEN-012).
     */
    public static double distance(Station from, Station to) {
        return Math.abs(Math.floor(from.x()) - Math.floor(to.x())) + Math.abs(Math.floor(from.z()) - Math.floor(to.z()));
    }

    /** 그 섬의 연결 지점(기차역) 중 가장 가까운 곳까지의 거리. 기차역이 없는 섬은 0. */
    private static double distanceToGateway(TransitNetwork network, Station station) {
        double best = Double.POSITIVE_INFINITY;
        for (var gateway : network.stations(TransitMode.TRAIN)) {
            if (gateway.island().equals(station.island())) {
                best = Math.min(best, distance(station, gateway));
            }
        }
        return Double.isInfinite(best) ? 0 : best;
    }
}
