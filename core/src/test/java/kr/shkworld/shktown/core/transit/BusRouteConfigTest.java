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
                        "mode", "shuttle", "fare", 700, "stop-seconds", 5))));

        var route = config.network().routes().getFirst();
        assertEquals("01 북부", route.label());
        assertEquals(BusRoute.Mode.SHUTTLE, route.mode());
        assertEquals("island1", route.island());
        assertEquals(Optional.of(700L), route.fare());
        assertEquals(4, route.moveSeconds(), "노선에 없으면 bus 공통 값");
        assertEquals(5, route.stopSeconds());
        assertEquals(1, config.warnings().size(), "객실이 없어 탈 수 없다는 안내");
    }

    @Test
    void unregisteredStopsAreSkippedWithOneWarningAndTheRestRuns() {
        var config = parse(Map.of("a", A, "b", B), Map.of("fare", 500, "routes", List.of(
                Map.of("id", "r1", "stops", List.of("a", "x1", "b", "x2")),
                Map.of("id", "r2", "stops", List.of("a", "x3")))));

        assertEquals(List.of("r1"), config.network().routes().stream().map(BusRoute::id).toList());
        assertEquals(List.of("a", "b"), config.network().routes().getFirst().stops());
        assertTrue(config.warnings().getFirst().contains("x1, x2") && config.warnings().getFirst().contains("/shkmap set"));
    }

    @Test
    void disabledRouteStaysOutAndTheRouteIslandDecidesNotTheWorldName() {
        var config = parse(Map.of("a", A, "b", B, "far", ABROAD), Map.of("fare", 500, "routes", List.of(
                Map.of("id", "off", "enabled", false, "stops", List.of("a", "b")),
                Map.of("id", "on", "island", "island1", "stops", List.of("far", "a", "b")))));

        assertEquals(List.of("on"), config.network().routes().stream().map(BusRoute::id).toList());
        assertEquals(List.of("far", "a", "b"), config.network().routes().getFirst().stops(), "월드가 달라도 노선에 적은 섬을 따른다");
    }

    @Test
    void aStopBelongsToOneIslandEvenWhenBothIslandsShareTheWorld() {
        var config = parse(Map.of("a", A, "b", B, "c", C), Map.of("fare", 500, "routes", List.of(
                Map.of("id", "one", "island", "island1", "stops", List.of("a", "b")),
                Map.of("id", "two", "island", "island2", "mode", "teleport", "stops", List.of("b", "c", "a")))));

        assertEquals(List.of("one"), config.network().routes().stream().map(BusRoute::id).toList(), "남은 정류장이 하나라 노선도 뺀다");
        assertTrue(config.warnings().stream().anyMatch(w -> w.contains("two") && w.contains("다른 섬")));
        assertEquals("island1", config.network().station(TransitMode.BUS, "b").orElseThrow().island());
    }

    @Test
    void eachRouteHasItsOwnCabinWithBellAndMapBlocks() {
        Map<String, Object> bus = Map.of("fare", 500, "routes", List.of(
                Map.of("id", "r1", "stops", List.of("a", "b"), "cabin", Map.of("spot", "cab1", "bell", List.of("bell1", "bell2"), "map", "map1"), "item", "shktown:transit_bus_south"),
                Map.of("id", "r2", "stops", List.of("b", "c"), "cabin", "cab2")));
        Map<String, Object> points = new java.util.HashMap<>(Map.of("a", A, "b", B, "c", C));

        var without = parse(points, bus);
        assertTrue(without.network().routes().stream().allMatch(route -> route.cabin().isEmpty()), "버스는 돌지만 탈 수 없다");
        assertTrue(without.warnings().stream().anyMatch(w -> w.contains("r1") && w.contains("cab1, bell1, bell2, map1")));

        points.put("cab1", TransitTestNetwork.point("world2", 500, 80, 500));
        points.put("cab2", TransitTestNetwork.point("world", 600, 80, 500));
        points.put("bell1", TransitTestNetwork.point("world2", 501, 81, 500));
        points.put("map1", TransitTestNetwork.point("world2", 499, 81, 500));
        var with = parse(points, bus);
        var first = with.network().routes().getFirst().cabin().orElseThrow();
        assertEquals(500, first.spot().x(), "객실은 다른 월드에 있어도 된다");
        assertEquals(List.of("bell1"), first.bells().stream().map(Station::id).toList(), "등록한 벨만");
        assertEquals(1, first.maps().size());
        assertEquals(600, with.network().routes().get(1).cabin().orElseThrow().spot().x());
        assertTrue(with.warnings().stream().anyMatch(w -> w.contains("r2") && w.contains("웅크리기")));
    }

    /** 하차벨과 노선도는 설정을 고치지 않고 번호를 붙여 등록하는 것만으로 늘어난다. */
    @Test
    void numberedBellAndMapPointsBelongToTheSameCabin() {
        Map<String, Object> bus = Map.of("fare", 500, "routes", List.of(Map.of("id", "r1", "stops", List.of("a", "b"),
                "cabin", Map.of("spot", "cab", "bell", List.of("bell", "bell_2"), "map", "map"))));
        Map<String, Object> points = new java.util.HashMap<>(Map.of("a", A, "b", B));
        for (var id : List.of("cab", "cab_2", "bell", "bell_2", "bell_4", "map_2")) {
            points.put(id, TransitTestNetwork.point("world", 500 + points.size(), 80, 500));
        }

        var config = parse(points, bus);
        var cabin = config.network().routes().getFirst().cabin().orElseThrow();
        assertEquals("cab", cabin.spot().id());
        assertEquals(List.of("bell", "bell_2", "bell_4"), cabin.bells().stream().map(Station::id).toList());
        assertEquals(List.of("map_2"), cabin.maps().stream().map(Station::id).toList());
        assertTrue(config.warnings().stream().noneMatch(w -> w.contains("객실")), "없는 번호는 경고하지 않는다: " + config.warnings());
    }

    /** 정류장의 노선도는 정류장 ID에 _map을 붙여 등록하기만 하면 되고, 정류장 자리는 그대로다. */
    @Test
    void stopMapsAreFoundByTheStopId() {
        Map<String, Object> points = new java.util.HashMap<>(Map.of("a", A, "b", B));
        points.put("a_map", TransitTestNetwork.point("world", -5, 65, 3));
        points.put("a_map_3", TransitTestNetwork.point("world", 40, 65, 3));
        points.put("b_map_2", TransitTestNetwork.point("world", 9, 66, 3));
        points.put("a_mapping", TransitTestNetwork.point("world", 1, 65, 3));

        var network = parse(points, Map.of("fare", 500, "routes", List.of(Map.of("id", "r1", "mode", "teleport", "stops", List.of("a", "b"))))).network();
        assertEquals(List.of("a_map", "a_map_3"), network.maps("a").stream().map(Station::id).toList());
        assertEquals("a", network.stopByMap("world", -5, 65, 3).orElseThrow().id());
        assertEquals("b", network.stopByMap("world", 9, 66, 3).orElseThrow().id());
        assertEquals(Optional.empty(), network.stopByMap("world", -5, 66, 3));
        assertEquals(Optional.empty(), network.stopByMap("world2", -5, 65, 3));
        assertEquals(0, network.station(TransitMode.BUS, "a").orElseThrow().x());
    }

    @Test
    void onlyDirectRoutesHaveAFareBetweenStopsAndTheCheapestWins() {
        var config = parse(Map.of("a", A, "b", B, "c", C), Map.of("fare", 500, "routes", List.of(
                Map.of("id", "loop", "fare", 100, "stops", List.of("a", "b")),
                Map.of("id", "slow", "mode", "teleport", "stops", List.of("a", "b")),
                Map.of("id", "cheap", "mode", "teleport", "fare", 300, "stops", List.of("a", "c", "b")))));

        assertEquals(Optional.of(300L), config.busFare("a", "b"));
        var accepted = (TripDecision.Accepted) new TripPolicy(config).decide(TransitMode.BUS, "a", "b", Set.of());
        assertEquals(300, accepted.fare());
    }

    @Test
    void unknownModeFallsBackToLoop() {
        var config = parse(Map.of("a", A, "b", B), Map.of("fare", 500, "routes", List.of(
                Map.of("id", "r", "mode", "fly", "stops", List.of("a", "b")))));
        assertEquals(BusRoute.Mode.LOOP, config.network().routes().getFirst().mode());
        assertTrue(config.warnings().stream().anyMatch(w -> w.contains("fly")));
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
        assertEquals(3, config.warnings().size(), "잘못된 시간 둘과 객실 없음");
    }
}
