package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NavStationsTest {
    @Test
    void everyStationBecomesANavigationDestinationAtItsPoint() {
        var config = TransitTestNetwork.with(new TransitNetwork(List.of(TransitTestNetwork.stop("bus_a", "world", 5)), List.of()));

        assertEquals(List.of(Map.of("id", "bus_a", "name", "bus_a", "category", "bus", "ref", "bus_a")), NavStations.entries(config));
    }
}
