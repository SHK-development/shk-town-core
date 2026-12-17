package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class TaxiFareTest {
    private static final TransitConfig.TaxiProvisional VALUES =
            new TransitConfig.TaxiProvisional(500, BigDecimal.valueOf(2), 5000, 600, 3000);

    private static Station at(String world, double x, double y, double z) {
        return new Station("s", TransitMode.TAXI, "s", world, x, y, z, 0, 0, Optional.empty());
    }

    @Test
    void sameWorldFareIsBasePlusDistanceRoundedUp() {
        // 거리 10.5 -> 500 + 2 * 10.5 = 521 이지만 최소 600으로 올린다
        assertEquals(600, TaxiFare.fare(VALUES, at("w", 0, 0, 0), at("w", 10.5, 0, 0)));
        // 거리 100 -> 700
        assertEquals(700, TaxiFare.fare(VALUES, at("w", 0, 0, 0), at("w", 100, 0, 0)));
        // 거리 sqrt(2) * 100 = 141.42... -> 500 + 282.84.. = 782.84 -> 783
        assertEquals(783, TaxiFare.fare(VALUES, at("w", 0, 0, 0), at("w", 100, 0, 100)));
    }

    @Test
    void verticalDistanceCountsAndFareIsClampedToMax() {
        assertEquals(700, TaxiFare.fare(VALUES, at("w", 0, 0, 0), at("w", 0, 100, 0)));
        assertEquals(3000, TaxiFare.fare(VALUES, at("w", 0, 0, 0), at("w", 5000, 0, 0)));
    }

    @Test
    void differentWorldsUseTheFixedCrossWorldFareEvenAboveMax() {
        assertEquals(5000, TaxiFare.fare(VALUES, at("w", 0, 0, 0), at("other", 1, 0, 0)), "월드 간 요금은 거리와 무관하며 최대 요금으로 줄이지 않는다");
    }

    @Test
    void fareIsNeverBelowOneWon() {
        var zero = new TransitConfig.TaxiProvisional(0, BigDecimal.ZERO, 0, 0, 0);
        assertEquals(1, TaxiFare.fare(zero, at("w", 0, 0, 0), at("w", 9, 0, 0)));
        assertEquals(1, TaxiFare.fare(zero, at("w", 0, 0, 0), at("other", 9, 0, 0)));
    }
}
