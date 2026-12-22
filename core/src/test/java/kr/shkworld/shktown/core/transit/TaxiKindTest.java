package kr.shkworld.shktown.core.transit;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaxiKindTest {
    private static Station at(String id, double x, double y, double z) {
        return new Station(id, TransitMode.TAXI, id, "island1", "world", x, y, z, 90, 0, Optional.empty());
    }

    private static TaxiPlan plan(long base, int perSecond) {
        return new TaxiPlan(new TransitConfig.TaxiProvisional(base, BigDecimal.TEN, 0, BigDecimal.ZERO, 0, 1_000_000),
                0, 3, perSecond, List.of());
    }

    /** 기획서 3장 아.d의 요금·이동시간 표. */
    @Test
    void faresAndRideSecondsMatchTheTableInThePlan() {
        int[][] rows = {{49, 4990, 3, 6990, 3}, {50, 5000, 4, 7000, 3}, {99, 5490, 4, 7490, 3}, {100, 5500, 5, 7500, 4},
                {650, 11000, 16, 13000, 9}, {1500, 19500, 33, 21500, 18}};
        var normal = plan(4500, 50);
        var vip = plan(6500, 100);
        var from = at("from", 0.5, 64, 0.5);
        for (var row : rows) {
            var to = at("to", row[0] + 0.5, 80, 0.5);
            assertEquals(row[1], TaxiFare.fare(normal.fare(), TransitNetwork.empty(), from, to), row[0] + "m 일반 요금");
            assertEquals(row[2], normal.rideSeconds(TaxiFare.distance(from, to)), row[0] + "m 일반 시간");
            assertEquals(row[3], TaxiFare.fare(vip.fare(), TransitNetwork.empty(), from, to), row[0] + "m VIP 요금");
            assertEquals(row[4], vip.rideSeconds(TaxiFare.distance(from, to)), row[0] + "m VIP 시간");
        }
    }

    @Test
    void distanceCountsBlocksSoTheFareMatchesTheShownDistance() {
        assertEquals(650, TaxiFare.distance(at("from", -119.7, 64, 80.2), at("to", 130.9, 64, -319.1)));
    }

    @Test
    void cellsRepeatTheStepBetweenTheFirstTwoAndWrapIntoTheSecondRow() {
        var cells = TaxiCells.of(at("cell", 10.5, 50, 20.5), Optional.of(at("b", 16.2, 50, 20.9)),
                Optional.of(at("c", 10.1, 50, 30.8)), 6, 3);

        assertEquals(List.of("cell#1 10.5 20.5", "cell#2 16.5 20.5", "cell#3 22.5 20.5", "cell#4 10.5 30.5",
                        "cell#5 16.5 30.5", "cell#6 22.5 30.5"),
                cells.stream().map(cell -> cell.id() + " " + cell.x() + " " + cell.z()).toList());
    }

    @Test
    void cellsThatCannotBePlacedAreLeftOut() {
        var first = at("cell", 0, 50, 0);

        assertEquals(1, TaxiCells.of(first, Optional.empty(), Optional.empty(), 20, 20).size());
        assertEquals(10, TaxiCells.of(first, Optional.of(at("b", 5, 50, 0)), Optional.empty(), 20, 10).size());
    }

    @Test
    void theLastCellGoesToOneCallerAndKindsAreSeparate() {
        var slots = new TaxiSlots();
        var cells = List.of(at("cell#1", 0, 0, 0));
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();

        assertTrue(slots.take(first, TaxiKind.NORMAL, cells).isPresent());
        assertTrue(slots.take(second, TaxiKind.NORMAL, cells).isEmpty(), "예약한 칸은 다른 사람이 쓰지 못한다");
        assertEquals(0, slots.free(TaxiKind.NORMAL, cells));
        assertEquals(1, slots.free(TaxiKind.VIP, cells));
        assertTrue(slots.take(second, TaxiKind.VIP, cells).isPresent());

        slots.release(first);
        assertEquals(1, slots.free(TaxiKind.NORMAL, cells));
    }

    @Test
    void trainsLeaveOnTheMinute() {
        var clock = new TrainClock(60);
        long at0742 = (14 * 60 + 7) * 60_000L + 42_000;

        assertEquals((14 * 60 + 8) * 60_000L, clock.nextDeparture(at0742));
        assertEquals(18, TrainClock.secondsUntil(clock.nextDeparture(at0742), at0742));
        assertEquals(60_000, clock.nextDeparture(0), "정각에 신청하면 다음 기차를 탄다");
    }
}
