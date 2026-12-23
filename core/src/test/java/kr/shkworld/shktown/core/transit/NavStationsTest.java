package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NavStationsTest {
    private static final NavStations.Names NAMES = new NavStations.Names(number -> number + "번 버스", "버스 정류장", "택시 승차장");

    @Test
    void everyStationBecomesANavigationDestinationAtItsPoint() {
        var config = TransitTestNetwork.with(new TransitNetwork(List.of(TransitTestNetwork.stop("bus_a", "world", 5)), List.of()));

        assertEquals(List.of(Map.of("id", "bus_a", "name", "bus_a", "category", "bus", "ref", "bus_a", "groups", List.of())),
                NavStations.entries(config, NAMES));
    }

    /** 두 노선이 서는 정류장은 두 묶음에 모두 들어가고, 번호 없는 노선은 버스 정류장 한 줄이다. */
    @Test
    void stopsAreGroupedByRouteAndTaxiStandsTogether() {
        var taxi = new Station("taxi_01", TransitMode.TAXI, "항구서문", "world", 5, 64, 0, 0, 0, java.util.Optional.empty());
        var config = TransitTestNetwork.with(new TransitNetwork(
                List.of(TransitTestNetwork.stop("bus_a", "world", 5), TransitTestNetwork.stop("bus_b", "world", 9), taxi),
                List.of(route("north", "01", "bus_a", "bus_b"), route("south", "02", "bus_a"), route("line", "", "bus_b"))));

        var groups = new java.util.HashMap<Object, Object>();
        NavStations.entries(config, NAMES).forEach(entry -> groups.put(entry.get("id"), entry.get("groups")));

        assertEquals(List.of(Map.of("id", "route_north", "name", "01번 버스"), Map.of("id", "route_south", "name", "02번 버스")),
                groups.get("bus_a"));
        assertEquals(List.of(Map.of("id", "route_north", "name", "01번 버스"), Map.of("id", "route_line", "name", "버스 정류장")),
                groups.get("bus_b"));
        assertEquals(List.of(Map.of("id", "taxi_stand", "name", "택시 승차장")), groups.get("taxi_01"));
    }

    private static BusRoute route(String id, String number, String... stops) {
        return new BusRoute(id, number, id, "world", BusRoute.Mode.LOOP, List.of(stops), java.util.Optional.empty(), 3, 2,
                java.util.Optional.empty(), java.util.Optional.empty());
    }
}
