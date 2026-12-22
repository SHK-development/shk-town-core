package kr.shkworld.shktown.core.transit;

import static kr.shkworld.shktown.core.transit.TransitTestNetwork.config;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TransitOptionsTest {
    private static List<String> ids(List<TransitOptions.Option> options) {
        return options.stream().map(option -> option.station().id()).toList();
    }

    @Test
    void nearestPicksTheClosestStationWithinTheRadiusAcrossModes() {
        var config = config(Map.of("board-radius", 8));

        var atBus = TransitOptions.nearest(config, "world", 12, 64, 0).orElseThrow();
        assertEquals("bus_a", atBus.station().id());
        assertEquals(TransitMode.BUS, atBus.station().mode());
        assertEquals(2, atBus.distance(), 1e-9);
        // stand_a(0,64,0)와 bus_a(10,64,0) 사이: 더 가까운 쪽
        assertEquals("stand_a", TransitOptions.nearest(config, "world", 3, 64, 0).orElseThrow().station().id());
    }

    @Test
    void nearestIsEmptyOutsideTheRadiusOrInAnotherWorld() {
        var config = config(Map.of("board-radius", 8));

        assertTrue(TransitOptions.nearest(config, "world", 25, 64, 0).isEmpty(), "반경 밖");
        assertTrue(TransitOptions.nearest(config, "world", 0, 64, 9).isEmpty());
        assertTrue(TransitOptions.nearest(config, "world", 0, 80, 0).isEmpty(), "높이도 거리에 포함");
        assertTrue(TransitOptions.nearest(config, "nether", 0, 64, 0).isEmpty(), "월드가 다르면 없음");
        assertTrue(TransitOptions.nearest(config, "world", -8, 64, 0).isPresent(), "반경 경계는 포함");
    }

    @Test
    void nearestInWorldIgnoresTheRadiusButStaysInTheWorld() {
        var config = config(Map.of("board-radius", 8, "taxi", Map.of("stands", List.of("stand_a", "stand_b"), "inter-island", true)));

        assertEquals("stand_b", TransitOptions.nearestInWorld(config, "world", 500, 64, 0).orElseThrow().station().id(),
                "반경 밖이어도 그 월드에서 가장 가까운 정류장");
        var far = TransitOptions.nearestInWorld(config, "world", 0, 64, 300).orElseThrow();
        assertEquals("train_city", far.station().id());
        assertEquals(0, far.distance(), 1e-9);
        assertEquals("train_farm", TransitOptions.nearestInWorld(config, "world_country", 60, 64, 0).orElseThrow().station().id(),
                "월드가 다르면 그 월드의 정류장만");
        assertTrue(TransitOptions.nearestInWorld(config, "nether", 0, 64, 0).isEmpty(), "정류장이 없는 월드");
        assertTrue(TransitOptions.nearestInWorld(TransitConfig.empty(), "world", 0, 64, 0).isEmpty(), "교통 설정이 비어 있음");
    }

    @Test
    void tiesGoToBusThenTrainThenTaxi() {
        var reg = kr.shkworld.shktown.core.location.LocationRegistry.parse(Map.of(), Map.of(
                "p_bus1", TransitTestNetwork.point("world", 0, 64, 0),
                "p_bus2", TransitTestNetwork.point("world", 50, 64, 0),
                "p_train", TransitTestNetwork.point("world", 0, 64, 0),
                "p_taxi", TransitTestNetwork.point("world", 0, 64, 0)), Map.of(), "world"::equals);
        var bus = Map.<String, Object>of("fare", 300, "routes", List.of(Map.of("id", "r", "mode", "teleport", "stops", List.of("p_bus1", "p_bus2"))));
        var train = Map.<String, Object>of("fare", 500, "stations", List.of("p_train"));
        var taxi = Map.<String, Object>of("stands", List.of("p_taxi"));

        assertEquals(TransitMode.BUS, mode(Map.of("bus", bus, "train", train, "taxi", taxi), reg));
        assertEquals(TransitMode.TRAIN, mode(Map.of("train", train, "taxi", taxi), reg));
        assertEquals(TransitMode.TAXI, mode(Map.of("taxi", taxi), reg));
    }

    private static TransitMode mode(Map<String, Object> root, kr.shkworld.shktown.core.location.LocationRegistry registry) {
        return TransitOptions.nearest(TransitConfig.parse(root, registry), "world", 0, 64, 0).orElseThrow().station().mode();
    }

    @Test
    void busOffersTheOtherStopsOfTheRoutesThatServeTheStopInRouteOrderWithTheFlatFare() {
        var config = config(Map.of());
        var from = config.network().station(TransitMode.BUS, "bus_a").orElseThrow();

        var options = TransitOptions.destinations(config, from);

        // r1: a b c, r2: c d a -> a가 아닌 것을 처음 나온 순서대로
        assertEquals(List.of("bus_b", "bus_c", "bus_d"), ids(options));
        assertTrue(options.stream().allMatch(o -> o.fare().orElseThrow() == 300 && o.distance().isEmpty()));
        // bus_b는 r1에만 있어 r1의 정류장만 간다
        var fromB = config.network().station(TransitMode.BUS, "bus_b").orElseThrow();
        assertEquals(List.of("bus_a", "bus_c"), ids(TransitOptions.destinations(config, fromB)));
    }

    @Test
    void trainOffersEveryOtherStationAtTheFlatFareRegardlessOfSide() {
        var config = config(Map.of());
        var from = config.network().station(TransitMode.TRAIN, "train_city").orElseThrow();

        var options = TransitOptions.destinations(config, from);

        assertEquals(List.of("train_farm"), ids(options));
        assertEquals(500, options.get(0).fare().orElseThrow());
    }

    @Test
    void missingModeFareLeavesTheFareUndecidedInsteadOfGuessing() {
        var config = config(Map.of("train", Map.of("stations", List.of("train_city", "train_farm"))));
        var from = config.network().station(TransitMode.TRAIN, "train_city").orElseThrow();

        assertTrue(TransitOptions.destinations(config, from).get(0).fare().isEmpty());
    }

    @Test
    void taxiListsStandsThenStopsThenStationsOfTheSameIslandInConfiguredOrder() {
        var config = config(Map.of());
        var from = config.network().station(TransitMode.TAXI, "stand_a").orElseThrow();

        var options = TransitOptions.destinations(config, from);

        assertEquals(List.of("stand_b", "bus_a", "bus_b", "bus_c", "bus_d", "train_city"), ids(options), "지금 선 승강장과 다른 섬은 뺀다");
        assertEquals(100, options.getFirst().distance().orElseThrow(), 1e-9);
        assertEquals(5500, options.getFirst().fare().orElseThrow(), "4500 + 10 * 100");
    }

    @Test
    void otherIslandsAppearOnlyWhenTheOperatorTurnsThemOn() {
        var config = config(Map.of("taxi", Map.of("stands", List.of("stand_a", "stand_far"), "inter-island", true,
                "destination-categories", List.of("taxi", "train"))));
        var from = config.network().station(TransitMode.TAXI, "stand_a").orElseThrow();

        var options = TransitOptions.destinations(config, from);

        assertEquals(List.of("stand_far", "train_city", "train_farm"), ids(options), "설정한 유형만");
        assertTrue(options.getFirst().distance().isEmpty());
        assertEquals(19_500, options.getFirst().fare().orElseThrow(), "(4500 + 10 * 850) x 1.5");
    }

    @Test
    void buildingsAreTaxiDestinationsButNotPlacesToBoard() {
        var config = config(Map.of("taxi", Map.of("stands", List.of("stand_a"), "destination-categories", List.of("building", "train"),
                "buildings", List.of(Map.of("ref", "bus_b", "name", "시청"), Map.of("ref", "train_city", "name", "기차역"),
                        Map.of("ref", "not_registered", "name", "미정 1")))));
        var from = config.network().station(TransitMode.TAXI, "stand_a").orElseThrow();

        var options = TransitOptions.destinations(config, from);

        assertEquals(List.of("시청", "기차역", "train_city"), options.stream().map(o -> o.station().name()).toList(),
                "좌표 없는 건물은 빠지고, 역과 자리가 같은 건물은 두 목록에 모두 나온다");
        assertTrue(String.join("", config.warnings()).contains("not_registered"));
        assertTrue(TransitOptions.nearest(config, "world", 40, 64, 0).filter(h -> h.station().mode() == TransitMode.BUILDING).isEmpty());
        assertTrue(NavStations.entries(config.network()).stream().noneMatch(entry -> entry.get("name").equals("시청")));
    }

    @Test
    void aScheduledStopHasNothingToChoose() {
        var hall = TransitTestNetwork.stop("hall", "world", 0);
        var config = TransitTestNetwork.with(new TransitNetwork(List.of(hall, TransitTestNetwork.stop("a", "world", 9)),
                List.of(TransitTestNetwork.loop("hall", "a"))));

        assertEquals(List.of(), TransitOptions.destinations(config, hall));
    }

    @Test
    void nearestInWorldOnlyPointsAtStationsThatCrossIslands() {
        var config = config(Map.of("board-radius", 8));

        // bus_d(90,64,0) 바로 옆이어도 버스와 (섬 간 택시를 끈) 택시는 다른 섬으로 가지 않으므로 기차역을 가리킨다
        assertEquals("train_city", TransitOptions.nearestInWorld(config, "world", 90, 64, 0).orElseThrow().station().id());
        // 버스 정류장만 있는 월드에는 안내할 곳이 없다
        var busOnly = TransitConfig.parse(Map.of("bus", Map.of("fare", 300, "routes", List.of(
                Map.of("id", "r", "stops", List.of("bus_a", "bus_b"))))), TransitTestNetwork.REGISTRY);
        assertTrue(TransitOptions.nearestInWorld(busOnly, "world", 0, 64, 0).isEmpty());
        assertTrue(TransitOptions.nearest(busOnly, "world", 10, 64, 0).isPresent(), "일반 이용 안내는 버스 정류장도 본다");
    }

    @Test
    void busNeverOffersAStopOnAnotherIsland() {
        // 설정 읽기가 걸러내지만, 네트워크에 다른 섬 정류장이 노선으로 들어와 있어도 목록에 넣지 않는다 (POL-104)
        var near = TransitTestNetwork.stop("bus_a", "world", 0);
        var config = TransitTestNetwork.with(new TransitNetwork(
                List.of(near, TransitTestNetwork.stop("bus_b", "world", 10), TransitTestNetwork.stop("bus_x", "world_country", 0)),
                List.of(TransitTestNetwork.route(BusRoute.Mode.TELEPORT, "bus_a", "bus_x", "bus_b"))));

        assertEquals(List.of("bus_b"), ids(TransitOptions.destinations(config, near)));
    }
}
