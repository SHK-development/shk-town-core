package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class TaxiFareTest {
    /** 기본 500, 블록당 2, 섬 간 기준 거리 500, 시외할증 50%, 최소 600, 최대 3000. */
    private static final TransitConfig.TaxiProvisional VALUES =
            new TransitConfig.TaxiProvisional(500, BigDecimal.valueOf(2), 500, BigDecimal.valueOf(50), 600, 3000);
    private static final TransitNetwork NO_STATIONS = TransitNetwork.empty();

    private static Station at(String world, double x, double y, double z) {
        return new Station("s", TransitMode.TAXI, "s", world, x, y, z, 0, 0, Optional.empty());
    }

    /** world의 기차역은 (0,64,300), world_country의 기차역은 (50,64,0) (TransitTestNetwork). */
    private static TransitNetwork network() {
        return TransitTestNetwork.config(Map.of()).network();
    }

    @Test
    void sameWorldFareIsBasePlusDistanceRoundedUp() {
        // 거리 10.5 -> 500 + 2 * 10.5 = 521 이지만 최소 600으로 올린다
        assertEquals(600, TaxiFare.fare(VALUES, NO_STATIONS, at("w", 0, 0, 0), at("w", 10.5, 0, 0)));
        // 거리 100 -> 700
        assertEquals(700, TaxiFare.fare(VALUES, NO_STATIONS, at("w", 0, 0, 0), at("w", 100, 0, 0)));
        // 거리 sqrt(2) * 100 = 141.42... -> 500 + 282.84.. = 782.84 -> 783
        assertEquals(783, TaxiFare.fare(VALUES, NO_STATIONS, at("w", 0, 0, 0), at("w", 100, 0, 100)));
    }

    @Test
    void verticalDistanceCountsAndFareIsClampedToMax() {
        assertEquals(700, TaxiFare.fare(VALUES, NO_STATIONS, at("w", 0, 0, 0), at("w", 0, 100, 0)));
        assertEquals(3000, TaxiFare.fare(VALUES, NO_STATIONS, at("w", 0, 0, 0), at("w", 5000, 0, 0)));
    }

    @Test
    void sameWorldFareIgnoresTheSurchargeAndTheStations() {
        assertEquals(700, TaxiFare.fare(VALUES, network(), at("world", 0, 64, 0), at("world", 100, 64, 0)));
    }

    @Test
    void crossWorldDistanceIsTheLegToEachGatewayPlusTheIslandDistance() {
        // 출발 (0,64,0) -> 같은 월드 기차역 (0,64,300) = 300, 도착 (50,64,40) -> 기차역 (50,64,0) = 40, 섬 사이 500
        var from = at("world", 0, 64, 0);
        var to = at("world_country", 50, 64, 40);

        assertEquals(840, TaxiFare.crossWorldDistance(VALUES, network(), from, to), 1e-9);
    }

    @Test
    void crossWorldFareIsTheMeteredFareOfThatDistancePlusTheSurcharge() {
        // 거리 840 -> 500 + 2 * 840 = 2180, 시외할증 50% -> 3270 (최대 요금 3000은 미터 요금에만 적용되므로 할증 뒤에 넘을 수 있다)
        assertEquals(3270, TaxiFare.fare(VALUES, network(), at("world", 0, 64, 0), at("world_country", 50, 64, 40)));
        // 반대 방향도 같은 거리
        assertEquals(3270, TaxiFare.fare(VALUES, network(), at("world_country", 50, 64, 40), at("world", 0, 64, 0)));
    }

    @Test
    void crossWorldFareGrowsWithTheDistanceInsideTheIslands() {
        var near = TaxiFare.fare(VALUES, network(), at("world", 0, 64, 290), at("world_country", 50, 64, 0));
        var far = TaxiFare.fare(VALUES, network(), at("world", 0, 64, 100), at("world_country", 50, 64, 0));

        // 가까운 쪽: 거리 10 + 500 = 510 -> 500 + 1020 = 1520 -> x1.5 = 2280
        assertEquals(2280, near);
        // 먼 쪽: 거리 200 + 500 = 700 -> 1900 -> x1.5 = 2850
        assertEquals(2850, far);
    }

    @Test
    void crossWorldMeteredFareIsClampedToMaxBeforeTheSurcharge() {
        // 거리 5300 + 500 -> 미터 요금은 최대 3000으로 줄고, 그 위에 50%가 붙는다
        assertEquals(4500, TaxiFare.fare(VALUES, network(), at("world", 0, 64, -5000), at("world_country", 50, 64, 0)));
    }

    @Test
    void aWorldWithoutAGatewayCountsThatLegAsZero() {
        // 기차역이 없는 설정: 거리 = 섬 사이 500만 -> 500 + 1000 = 1500 -> x1.5 = 2250
        assertEquals(2250, TaxiFare.fare(VALUES, NO_STATIONS, at("w", 0, 0, 0), at("other", 999, 0, 0)));
    }

    @Test
    void aZeroSurchargeLeavesTheMeteredFareAndTheSurchargeRoundsUp() {
        var none = new TransitConfig.TaxiProvisional(500, BigDecimal.valueOf(2), 500, BigDecimal.ZERO, 600, 3000);
        assertEquals(1500, TaxiFare.fare(none, NO_STATIONS, at("w", 0, 0, 0), at("other", 0, 0, 0)));
        // 1500 x 1.255 = 1882.5 -> 올림 1883
        var odd = new TransitConfig.TaxiProvisional(500, BigDecimal.valueOf(2), 500, new BigDecimal("25.5"), 600, 3000);
        assertEquals(1883, TaxiFare.fare(odd, NO_STATIONS, at("w", 0, 0, 0), at("other", 0, 0, 0)));
    }

    @Test
    void fareIsNeverBelowOneWon() {
        var zero = new TransitConfig.TaxiProvisional(0, BigDecimal.ZERO, 0, BigDecimal.ZERO, 0, 0);
        assertEquals(1, TaxiFare.fare(zero, NO_STATIONS, at("w", 0, 0, 0), at("w", 9, 0, 0)));
        assertEquals(1, TaxiFare.fare(zero, NO_STATIONS, at("w", 0, 0, 0), at("other", 9, 0, 0)));
    }
}
