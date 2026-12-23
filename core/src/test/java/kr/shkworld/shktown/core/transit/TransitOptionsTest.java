package kr.shkworld.shktown.core.transit;

import static kr.shkworld.shktown.core.transit.TransitTestNetwork.config;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import kr.shkworld.shktown.core.navigation.NavIslands;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TransitOptionsTest {
    private static List<String> ids(List<TransitOptions.Option> options) {
        return options.stream().map(option -> option.station().id()).toList();
    }

    @Test
    void nearestPicksTheClosestBusStopWithinTheRadius() {
        var config = config(Map.of("board-radius", 8));

        var atBus = TransitOptions.nearest(config, "world", 12, 64, 0).orElseThrow();
        assertEquals("bus_a", atBus.station().id());
        assertEquals(TransitMode.BUS, atBus.station().mode());
        assertEquals(2, atBus.distance(), 1e-9);
        assertEquals("bus_a", TransitOptions.nearest(config, "world", 3, 64, 0).orElseThrow().station().id(),
                "승차장이 더 가까워도 택시는 휴대폰에서 부른다");
    }

    @Test
    void nearestIsEmptyOutsideTheRadiusOrInAnotherWorld() {
        var config = config(Map.of("board-radius", 8));

        assertTrue(TransitOptions.nearest(config, "world", 25, 64, 0).isEmpty(), "반경 밖");
        assertTrue(TransitOptions.nearest(config, "world", 10, 64, 9).isEmpty());
        assertTrue(TransitOptions.nearest(config, "world", 10, 80, 0).isEmpty(), "높이도 거리에 포함");
        assertTrue(TransitOptions.nearest(config, "nether", 10, 64, 0).isEmpty(), "월드가 다르면 없음");
        assertTrue(TransitOptions.nearest(config, "world", 2, 64, 0).isPresent(), "반경 경계는 포함");
    }

    @Test
    void nearestOnIslandIgnoresTheRadiusButStaysInTheWorld() {
        var config = config(Map.of("board-radius", 8, "taxi", Map.of("stands", List.of("stand_a", "stand_b"), "inter-island", true)));

        assertEquals("stand_b", TransitOptions.nearestOnIsland(config, NavIslands.BY_WORLD, "world", 500, 64, 0).orElseThrow().station().id(),
                "반경 밖이어도 그 월드에서 가장 가까운 정류장");
        var far = TransitOptions.nearestOnIsland(config, NavIslands.BY_WORLD, "world", 0, 64, 300).orElseThrow();
        assertEquals("train_city", far.station().id());
        assertEquals(0, far.distance(), 1e-9);
        assertEquals("train_farm", TransitOptions.nearestOnIsland(config, NavIslands.BY_WORLD, "world_country", 60, 64, 0).orElseThrow().station().id(),
                "월드가 다르면 그 월드의 정류장만");
        assertTrue(TransitOptions.nearestOnIsland(config, NavIslands.BY_WORLD, "nether", 0, 64, 0).isEmpty(), "정류장이 없는 월드");
        assertTrue(TransitOptions.nearestOnIsland(TransitConfig.empty(), NavIslands.BY_WORLD, "world", 0, 64, 0).isEmpty(), "교통 설정이 비어 있음");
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
    void taxiListsStandsThenStopsThenStationsOfTheSameIslandInConfiguredOrder() {
        var config = config(Map.of());
        var from = config.network().station(TransitMode.TAXI, "stand_a").orElseThrow();

        var options = config.taxi().destinations(config.network(), TaxiKind.NORMAL, from);

        assertEquals(List.of("stand_b", "bus_a", "bus_b", "bus_c", "bus_d"), ids(options), "지금 선 승강장과 다른 섬은 뺀다");
        assertEquals(100, options.getFirst().distance().orElseThrow(), 1e-9);
        assertEquals(5500, options.getFirst().fare().orElseThrow(), "4500 + 10 * 100");
        assertEquals(5, options.getFirst().seconds().orElseThrow());
        var vip = config.taxi().destinations(config.network(), TaxiKind.VIP, from);
        assertEquals(ids(options), ids(vip), "일반과 VIP의 목적지는 같다");
        assertEquals(7500, vip.getFirst().fare().orElseThrow());
        assertEquals(4, vip.getFirst().seconds().orElseThrow());
    }

    @Test
    void otherIslandsAppearOnlyWhenTheOperatorTurnsThemOn() {
        var config = config(Map.of("taxi", Map.of("stands", List.of("stand_a", "stand_far"), "inter-island", true,
                "destination-categories", List.of("taxi", "train"))));
        var from = config.network().station(TransitMode.TAXI, "stand_a").orElseThrow();

        var options = config.taxi().destinations(config.network(), TaxiKind.NORMAL, from);

        assertEquals(List.of("stand_far", "train_city", "train_farm"), ids(options), "설정한 유형만");
        assertTrue(options.getFirst().distance().isEmpty());
        assertEquals(19_500, options.getFirst().fare().orElseThrow(), "(4500 + 10 * 850) x 1.5");
    }

    @Test
    void buildingsAreTaxiDestinationsButNotPlacesToBoard() {
        var config = config(Map.of("taxi", Map.of("stands", List.of("stand_a"), "destination-categories", List.of("building", "train"),
                "buildings", List.of(Map.of("ref", "bus_b", "name", "시청"), Map.of("ref", "train_city", "name", "기차역"),
                        Map.of("ref", "not_registered", "name", "미정 1"),
                        Map.of("ref", "bus_d", "name", "아직 안 연 곳", "open", false)))));
        var from = config.network().station(TransitMode.TAXI, "stand_a").orElseThrow();

        var options = config.taxi().destinations(config.network(), TaxiKind.NORMAL, from);

        assertEquals(List.of("시청", "기차역", "train_city"), options.stream().map(o -> o.station().name()).toList(),
                "좌표 없는 건물은 빠지고, 역과 자리가 같은 건물은 두 목록에 모두 나온다");
        assertTrue(String.join("", config.warnings()).contains("not_registered"));
        assertTrue(TransitOptions.nearest(config, "world", 40, 64, 0).filter(h -> h.station().mode() == TransitMode.BUILDING).isEmpty());
        var nav = NavStations.entries(config, new NavStations.Names(number -> number, "", "")).stream()
                .collect(java.util.stream.Collectors.groupingBy(entry -> entry.get("ref"),
                        java.util.stream.Collectors.mapping(entry -> entry.get("category"), java.util.stream.Collectors.toList())));
        assertEquals(List.of("train"), nav.get("train_city"), "역과 자리가 같은 건물은 역으로만 넣는다");
        assertEquals(List.of("bus"), nav.get("bus_b"), "정류장과 자리가 같은 건물은 정류장으로만 넣는다");
    }

    @Test
    void aScheduledStopHasNothingToChoose() {
        var hall = TransitTestNetwork.stop("hall", "world", 0);
        var config = TransitTestNetwork.with(new TransitNetwork(List.of(hall, TransitTestNetwork.stop("a", "world", 9)),
                List.of(TransitTestNetwork.loop("hall", "a"))));

        assertEquals(List.of(), TransitOptions.destinations(config, hall));
    }

    @Test
    void nearestOnIslandOnlyPointsAtStationsThatCrossIslands() {
        var config = config(Map.of("board-radius", 8));

        // bus_d(90,64,0) 바로 옆이어도 버스와 (섬 간 택시를 끈) 택시는 다른 섬으로 가지 않으므로 기차역을 가리킨다
        assertEquals("train_city", TransitOptions.nearestOnIsland(config, NavIslands.BY_WORLD, "world", 90, 64, 0).orElseThrow().station().id());
        // 버스 정류장만 있는 월드에는 안내할 곳이 없다
        var busOnly = TransitConfig.parse(Map.of("bus", Map.of("fare", 300, "routes", List.of(
                Map.of("id", "r", "stops", List.of("bus_a", "bus_b"))))), TransitTestNetwork.REGISTRY);
        assertTrue(TransitOptions.nearestOnIsland(busOnly, NavIslands.BY_WORLD, "world", 0, 64, 0).isEmpty());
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

    /** 한 월드에 두 섬이 있으면 직선으로 더 가까운 건너편 역이 아니라 지금 섬의 역을 가리킨다. */
    @Test
    void nearestOnIslandStaysOnThisSideOfTheBorder() {
        var config = TransitTestNetwork.with(new TransitNetwork(List.of(
                new Station("train_east", TransitMode.TRAIN, "1섬", "island1", "world", 300, 64, 0, 0, 0, java.util.Optional.empty()),
                new Station("train_west", TransitMode.TRAIN, "2섬", "island2", "world", -20, 64, 0, 0, 0, java.util.Optional.empty())),
                List.of()));
        var islands = new NavIslands(java.util.OptionalDouble.of(0));

        assertEquals("train_east", TransitOptions.nearestOnIsland(config, islands, "world", 5, 64, 0).orElseThrow().station().id());
        assertEquals("train_west", TransitOptions.nearestOnIsland(config, islands, "world", -5, 64, 0).orElseThrow().station().id());
    }
}
