package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import kr.shkworld.shktown.core.location.LocationRegistry;
import org.junit.jupiter.api.Test;

/** 버스 노선 설정 (TRANSIT-REQ-050~053·056). */
class BusRouteConfigTest {
    private static final Map<String, Object> A = TransitTestNetwork.point("world", 0, 64, 0);
    private static final Map<String, Object> B = TransitTestNetwork.point("world", 9, 64, 0);
    private static final Map<String, Object> C = TransitTestNetwork.point("world", 20, 64, 0);
    private static final Map<String, Object> ABROAD = TransitTestNetwork.point("world2", 0, 64, 0);

    private static TransitConfig parse(Map<String, Object> points, Map<String, Object> bus) {
        return TransitConfig.parse(Map.of("bus", bus, "train", Map.of("fare", 500)),
                LocationRegistry.parse(Map.of("island1", "world", "island2", "world2"), points, Map.of(), w -> true));
    }

    @Test
    void readsNumberTimesFareAndDirection() {
        var config = parse(Map.of("a", A, "b", B), Map.of("fare", 500, "move-seconds", 4, "routes", List.of(
                Map.of("id", "r1", "number", "01", "name", "북부", "island", "island1", "stops", List.of("a", "b"),
                        "loop", false, "fare", 700, "stop-seconds", 5))));

        var route = config.network().routes().getFirst();
        assertEquals("01 북부", route.label());
        assertFalse(route.loop());
        assertEquals(Optional.of(700L), route.fare());
        assertEquals(4, route.moveSeconds(), "노선에 없으면 bus 공통 값");
        assertEquals(5, route.stopSeconds());
        assertEquals(List.of(), config.warnings());
    }

    @Test
    void unregisteredStopsAreSkippedWithOneWarningAndTheRestRuns() {
        var config = parse(Map.of("a", A, "b", B), Map.of("fare", 500, "routes", List.of(
                Map.of("id", "r1", "stops", List.of("a", "x1", "b", "x2")),
                Map.of("id", "r2", "stops", List.of("a", "x3")))));

        assertEquals(List.of("r1"), config.network().routes().stream().map(BusRoute::id).toList());
        assertEquals(List.of("a", "b"), config.network().routes().getFirst().stops());
        assertEquals(2, config.warnings().size());
        assertTrue(config.warnings().getFirst().contains("x1, x2") && config.warnings().getFirst().contains("/shkmap set"));
    }

    @Test
    void disabledRouteAndOtherIslandStopsStayOut() {
        var config = parse(Map.of("a", A, "b", B, "far", ABROAD), Map.of("fare", 500, "routes", List.of(
                Map.of("id", "off", "enabled", false, "stops", List.of("a", "b")),
                Map.of("id", "on", "island", "island1", "stops", List.of("far", "a", "b")))));

        assertEquals(List.of("on"), config.network().routes().stream().map(BusRoute::id).toList());
        assertEquals(List.of("a", "b"), config.network().routes().getFirst().stops(), "island가 기준이라 첫 정류장이 달라도 1섬");
    }

    @Test
    void cabinIsOptionalAndSharedByEveryRoute() {
        List<Map<String, Object>> routes = List.of(Map.of("id", "r1", "stops", List.of("a", "b")),
                Map.of("id", "r2", "stops", List.of("b", "c")));
        Map<String, Object> bus = Map.of("fare", 500, "cabin", "bus_interior", "routes", routes);

        var without = parse(Map.of("a", A, "b", B, "c", C), bus);
        assertTrue(without.network().routes().stream().allMatch(route -> route.cabin().isEmpty()));
        assertEquals(1, without.warnings().size(), "객실이 없다는 안내는 한 번만");

        var with = parse(Map.of("a", A, "b", B, "c", C, "bus_interior", TransitTestNetwork.point("world", 500, 80, 500)), bus);
        assertTrue(with.network().routes().stream().allMatch(route -> route.cabin().orElseThrow().spot().x() == 500));
        assertEquals(List.of(), with.warnings());

        var abroad = parse(Map.of("a", A, "b", B, "c", C, "bus_interior", ABROAD), bus);
        assertTrue(abroad.network().routes().stream().allMatch(route -> route.cabin().isEmpty()), "다른 섬 객실은 쓰지 않는다");
    }

    @Test
    void cheapestSharedRouteDecidesTheFare() {
        var config = parse(Map.of("a", A, "b", B, "c", C), Map.of("fare", 500, "routes", List.of(
                Map.of("id", "slow", "stops", List.of("a", "b")),
                Map.of("id", "cheap", "fare", 300, "stops", List.of("a", "c", "b")))));

        assertEquals(Optional.of(300L), config.busFare("a", "b"));
        assertEquals(List.of("cheap"), config.busRoutes("a", "b").stream().map(BusRoute::id).toList());
        var accepted = (TripDecision.Accepted) new TripPolicy(config, categories -> List.of()).decide(TransitMode.BUS, "a", "b", Set.of());
        assertEquals(300, accepted.fare());
    }

    @Test
    void noCommonFareMeansNoBus() {
        var config = parse(Map.of("a", A, "b", B), Map.of("routes", List.of(Map.of("id", "r", "fare", 300, "stops", List.of("a", "b")))));
        assertEquals(Optional.empty(), config.busFare("a", "b"), "bus.fare가 버스 사용 여부를 정한다");
    }

    @Test
    void badTimesFallBack() {
        var config = parse(Map.of("a", A, "b", B), Map.of("fare", 500, "stop-seconds", 0, "routes",
                List.of(Map.of("id", "r", "move-seconds", "x", "stops", List.of("a", "b")))));
        assertEquals(2, config.network().routes().getFirst().stopSeconds());
        assertEquals(3, config.network().routes().getFirst().moveSeconds());
        assertEquals(2, config.warnings().size());
    }
}
