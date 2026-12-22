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
    private static final BusSchedule LOOP = new BusSchedule(new BusRoute("r", "r", List.of("hall", "a", "b")));

    @Test
    void stopsTwoSecondsThenMovesThree() {
        assertEquals(new BusSchedule.Phase(0, true, 40), LOOP.at(0));
        assertEquals(new BusSchedule.Phase(0, true, 1), LOOP.at(39));
        assertEquals(new BusSchedule.Phase(0, false, 60), LOOP.at(40));
        assertEquals(new BusSchedule.Phase(1, true, 40), LOOP.at(100));
    }

    @Test
    void loopReturnsToTheFirstStopAndNorthLapIs25Seconds() {
        assertEquals(List.of("hall", "a", "b", "hall"), IntStream.range(0, 4).mapToObj(LOOP::stopOf).toList());
        var north = new BusSchedule(new BusRoute("n", "n", List.of("hall", "1", "2", "3", "4")));
        assertEquals(25 * 20, north.ticksUntil(0, north.nextLeg(1, "hall")), "북부 한 바퀴 25초 (REQ-052)");
    }

    @Test
    void shuttleComesBackThroughTheSameStops() {
        var shuttle = new BusSchedule(new BusRoute("s", "", "s", List.of("a", "b", "c"), false, Optional.empty(), 3, 2,
                Optional.empty()));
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
    void tripGetsOffAtTheDestinationAndNeverSkipsAStop() {
        var trip = new BusTrip(new BusRoute("r", "r", List.of("hall", "a", "b")), 0, "b");
        assertTrue(trip.advance(99).isEmpty());
        assertEquals(new BusTrip.Arrival("a", false), trip.advance(230).orElseThrow(), "렉으로 두 정류장을 지나도 하나씩");
        assertEquals(new BusTrip.Arrival("b", true), trip.advance(230).orElseThrow());
        assertTrue(trip.advance(230).isEmpty());
    }

    @Test
    void bellGetsOffAtTheNextStopAndCanBeCancelled() {
        var trip = new BusTrip(new BusRoute("r", "r", List.of("hall", "a", "b")), 0, "b");
        assertFalse(trip.canAlightNow(10), "탄 정류장에서는 바로 내리지 않는다");
        assertTrue(trip.toggleBell());
        assertFalse(trip.toggleBell());
        assertTrue(trip.toggleBell());
        assertTrue(trip.advance(100).orElseThrow().alight());
        assertTrue(trip.canAlightNow(110));
        assertFalse(trip.canAlightNow(140), "이동 중");
    }

    @Test
    void oneFareIsOneLapAtMost() {
        var trip = new BusTrip(new BusRoute("r", "r", List.of("hall", "a", "b")), 1, "b");
        assertEquals("b", trip.advance(200).orElseThrow().stopId());
        assertFalse(trip.redirect("b"), "이미 지난 정류장");
        assertTrue(trip.redirect("hall"));
        assertEquals("hall", trip.destination());
        assertFalse(trip.redirect("elsewhere"));
        assertTrue(trip.advance(300).orElseThrow().alight());
        assertEquals(new BusTrip.Arrival("a", true), trip.advance(400).orElseThrow(), "탄 곳으로 돌아오면 끝");
    }

    @Test
    void viewShowsTheRideAndIsEmptyOffTheBus() {
        var stops = List.of(TransitTestNetwork.nav("hall", "world", 0, 64, 0), TransitTestNetwork.nav("a", "world", 1, 64, 0),
                TransitTestNetwork.nav("b", "world", 2, 64, 0));
        var route = new BusRoute("r", "01", "북부 순환", List.of("hall", "a", "b"), true, Optional.empty(), 3, 2, Optional.empty());
        var view = Optional.of(new BusView(BusView.State.MOVING, route, "hall", "a", 3, "a", true, stops));

        assertEquals("moving", BusView.value("bus_state", view));
        assertEquals("01", BusView.value("bus_number", view));
        assertEquals("hall", BusView.value("bus_current", view));
        assertEquals("3", BusView.value("bus_eta", view));
        assertEquals("yes", BusView.value("bus_bell", view));
        assertEquals("current", BusView.value("bus_stop_1_mark", view));
        assertEquals("dest", BusView.value("bus_stop_2_mark", view), "내릴 곳이 다음 정류장보다 먼저");
        assertEquals("", BusView.value("bus_stop_4_name", view));
        assertEquals("none", BusView.value("bus_state", Optional.empty()));
        assertEquals("", BusView.value("bus_stop_1_id", Optional.empty()));
        assertEquals(null, BusView.value("bus_stop_0_id", view));
        assertEquals(null, BusView.value("bus_nope", view));
    }
}
