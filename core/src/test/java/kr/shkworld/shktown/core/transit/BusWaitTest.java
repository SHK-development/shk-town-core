package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class BusWaitTest {
    @Test
    void theReservationIsShownUntilItEnds() {
        var route = TransitTestNetwork.config(Map.of("bus", Map.of("fare", 500, "routes", List.of(
                Map.of("id", "north", "name", "북부 순환", "number", "1", "stops", List.of("bus_a", "bus_b")))))).network().routes().getFirst();
        var waiting = Optional.of(new BusWait(route, false, 7, 1500));

        assertEquals("waiting", BusWait.value("wait_state", waiting));
        assertEquals("북부 순환", BusWait.value("wait_line", waiting));
        assertEquals("1", BusWait.value("wait_number", waiting));
        assertEquals("7", BusWait.value("wait_eta", waiting));
        assertEquals("1,500", BusWait.value("wait_fare", waiting));
        assertEquals("boarding", BusWait.value("wait_state", Optional.of(new BusWait(route, true, 0, 1500))));
        assertEquals("none", BusWait.value("wait_state", Optional.empty()));
        assertEquals("", BusWait.value("wait_eta", Optional.empty()));
        assertNull(BusWait.value("wait_unknown", waiting));
    }
}
