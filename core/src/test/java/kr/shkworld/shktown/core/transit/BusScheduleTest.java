package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class BusScheduleTest {
    /** 정차 2초 + 이동 3초 = 한 구간 100틱. */
    private static final BusSchedule LOOP = new BusSchedule(TransitTestNetwork.loop("hall", "a", "b"));

    @Test
    void stopsTwoSecondsThenMovesThree() {
        assertEquals(new BusSchedule.Phase(0, true, 40), LOOP.at(0));
        assertEquals(new BusSchedule.Phase(0, true, 1), LOOP.at(39));
        assertEquals(new BusSchedule.Phase(0, false, 60), LOOP.at(40));
        assertEquals(new BusSchedule.Phase(1, true, 40), LOOP.at(100));
    }

    @Test
    void loopReturnsToTheFirstStopAndNorthLapIs30Seconds() {
        assertEquals(List.of("hall", "a", "b", "hall"), IntStream.range(0, 4).mapToObj(LOOP::stopOf).toList());
        var north = new BusSchedule(TransitTestNetwork.loop("hall", "1", "2", "3", "4", "5"));
        assertEquals(30 * 20, north.ticksUntil(0, north.nextLeg(1, "hall")), "북부 한 바퀴 30초 (REQ-052)");
    }

    @Test
    void shuttleComesBackThroughTheSameStops() {
        var shuttle = new BusSchedule(TransitTestNetwork.route(BusRoute.Mode.SHUTTLE, "a", "b", "c"));
        assertEquals(List.of("a", "b", "c", "b", "a"), IntStream.range(0, 5).mapToObj(shuttle::stopOf).toList());
        assertEquals(4, shuttle.lap());
    }

    @Test
    void boardingUsesTheStoppedBusButNotOneThatJustLeft() {
        assertEquals(0, LOOP.boardingLeg(39, "hall"), "정차 중이면 지금 버스");
        assertEquals(3, LOOP.boardingLeg(40, "hall"), "떠난 뒤면 다음 바퀴");
        assertEquals(1, LOOP.boardingLeg(40, "a"));
        assertEquals(-1, LOOP.boardingLeg(0, "elsewhere"));
        assertEquals(60, LOOP.ticksUntil(40, 1));
        assertEquals(0, LOOP.ticksUntil(110, 1));
        assertEquals(3, BusSchedule.seconds(41));
    }

    @Test
    void withoutBellOrReservationTheRiderStaysOnPastAWholeLap() {
        var trip = new BusTrip(TransitTestNetwork.loop("hall", "a", "b"), 0);
        assertTrue(trip.advance(99).isEmpty());
        for (int leg = 1; leg <= 7; leg++) {
            assertFalse(trip.advance(700).orElseThrow().alight(), "렉으로 여러 정류장을 지나도 하나씩, 내리지 않는다");
        }
        assertEquals("a", trip.currentStop());
        assertTrue(trip.advance(700).isEmpty());
    }

    @Test
    void bellWhileMovingGetsOffAtTheNextStopAndCannotBeCancelled() {
        var trip = new BusTrip(TransitTestNetwork.loop("hall", "a", "b"), 0);
        assertFalse(trip.ring(50));
        assertFalse(trip.ring(60));
        assertTrue(trip.bell());
        assertEquals(new BusTrip.Arrival("a", true), trip.advance(100).orElseThrow());
    }

    @Test
    void bellWhileStoppedGetsOffRightThere() {
        var trip = new BusTrip(TransitTestNetwork.loop("hall", "a", "b"), 0);
        assertTrue(trip.ring(39), "탄 정류장에서도 정차 중이면 바로 내린다");
        assertFalse(trip.bell());
        assertFalse(trip.ring(110), "도착 처리가 아직이면 그 도착에서 내린다");
        assertEquals(new BusTrip.Arrival("a", true), trip.advance(110).orElseThrow());
    }

    @Test
    void whenGettingOffFailsTheRiderGetsOffAtTheNextStop() {
        var trip = new BusTrip(TransitTestNetwork.loop("a", "b", "c"), 0);
        trip.alightAtNextStop();
        assertTrue(trip.advance(100).orElseThrow().alight());
    }

    @Test
    void reservationGetsOffOnlyThereAndPickingItAgainCancels() {
        var trip = new BusTrip(TransitTestNetwork.loop("hall", "a", "b"), 0);
        assertFalse(trip.reserve("elsewhere"));
        assertTrue(trip.reserve("b"));
        assertEquals("b", trip.destination());
        assertFalse(trip.advance(200).orElseThrow().alight());
        assertTrue(trip.advance(200).orElseThrow().alight());
        assertTrue(trip.reserve("b"));
        assertEquals("", trip.destination());
    }

    @Test
    void viewShowsTheRideAndIsEmptyOffTheBus() {
        var stops = List.of(TransitTestNetwork.stop("hall", "world", 0), TransitTestNetwork.stop("a", "world", 1),
                TransitTestNetwork.stop("b", "world", 2));
        var view = Optional.of(new BusView(false, TransitTestNetwork.loop("hall", "a", "b"), "hall", "a", 3, "a", true, true, stops));

        assertEquals("moving", BusView.value("bus_state", view));
        assertEquals("01", BusView.value("bus_number", view));
        assertEquals("hall", BusView.value("bus_current", view));
        assertEquals("3", BusView.value("bus_eta", view));
        assertEquals("yes", BusView.value("bus_bell", view));
        assertEquals("yes", BusView.value("bus_premium", view));
        assertEquals("a", BusView.value("bus_dest_id", view));
        assertEquals("current", BusView.value("bus_stop_1_mark", view));
        assertEquals("dest", BusView.value("bus_stop_2_mark", view), "내릴 곳이 다음 정류장보다 먼저");
        assertEquals("", BusView.value("bus_stop_4_name", view));
        assertEquals("none", BusView.value("bus_state", Optional.empty()));
        assertEquals("", BusView.value("bus_stop_1_id", Optional.empty()));
        assertEquals(null, BusView.value("bus_stop_0_id", view));
        assertEquals(null, BusView.value("bus_nope", view));
    }
}
