package kr.shkworld.shktown.core.transit;

import static kr.shkworld.shktown.core.transit.TransitTestNetwork.config;
import static kr.shkworld.shktown.core.transit.TransitTestNetwork.nav;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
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
        var config = config(Map.of("board-radius", 8));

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
        var bus = Map.<String, Object>of("fare", 300, "routes", List.of(Map.of("id", "r", "stops", List.of("p_bus1", "p_bus2"))));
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

        var options = TransitOptions.destinations(config, from, categories -> List.of());

        // r1: a b c, r2: c d a -> a가 아닌 것을 처음 나온 순서대로
        assertEquals(List.of("bus_b", "bus_c", "bus_d"), ids(options));
        assertTrue(options.stream().allMatch(o -> o.fare().orElseThrow() == 300 && o.distance().isEmpty()));
        // bus_b는 r1에만 있어 r1의 정류장만 간다
        var fromB = config.network().station(TransitMode.BUS, "bus_b").orElseThrow();
        assertEquals(List.of("bus_a", "bus_c"), ids(TransitOptions.destinations(config, fromB, c -> List.of())));
    }

    @Test
    void trainOffersEveryOtherStationAtTheFlatFareRegardlessOfSide() {
        var config = config(Map.of());
        var from = config.network().station(TransitMode.TRAIN, "train_city").orElseThrow();

        var options = TransitOptions.destinations(config, from, categories -> List.of());

        assertEquals(List.of("train_farm"), ids(options));
        assertEquals(500, options.get(0).fare().orElseThrow());
    }

    @Test
    void missingModeFareLeavesTheFareUndecidedInsteadOfGuessing() {
        var config = config(Map.of("train", Map.of("stations", List.of("train_city", "train_farm"))));
        var from = config.network().station(TransitMode.TRAIN, "train_city").orElseThrow();

        assertTrue(TransitOptions.destinations(config, from, c -> List.of()).get(0).fare().isEmpty());
    }

    @Test
    void taxiListsStandsStopsStationsAndConfiguredExtrasSortedByDistanceAndCrossWorldLast() {
        var config = config(Map.of());
        var from = config.network().station(TransitMode.TAXI, "stand_a").orElseThrow();
        var seen = new java.util.ArrayList<Set<String>>();

        var options = TransitOptions.destinations(config, from, categories -> {
            seen.add(categories);
            return List.of(nav("town_hall", "world", 20, 64, 0), nav("bus_b", "world", 41, 64, 0));
        });

        assertEquals(List.of(Set.of("public", "delivery")), seen, "transit.yml에 있는 분류는 내비에서 다시 가져오지 않는다");
        // 거리: bus_a 10, town_hall 20, bus_b 40(중복은 정류장이 우선), bus_c 70, bus_d 90, stand_b 100, train_city ~300, 다른 월드 둘
        assertEquals(List.of("bus_a", "town_hall", "bus_b", "bus_c", "bus_d", "stand_b", "train_city", "stand_far", "train_farm"),
                ids(options));
        var townHall = options.get(1);
        assertEquals(20, townHall.distance().orElseThrow(), 1e-9);
        assertEquals(540, townHall.fare().orElseThrow(), "500 + 2 * 20");
        // 다른 월드(POL-104): 거리 = 출발 월드 기차역까지 300 + 섬 사이 500 + 도착 월드 기차역까지, 미터 요금에 시외할증 50%
        assertEquals(3300, options.get(7).fare().orElseThrow(), "stand_far: 거리 850 -> 2200 x 1.5");
        assertEquals(3150, options.get(8).fare().orElseThrow(), "train_farm: 거리 800 -> 2100 x 1.5");
        assertTrue(options.get(7).distance().isEmpty());
    }

    @Test
    void nearestInWorldOnlyPointsAtStationsThatCrossIslands() {
        var config = config(Map.of("board-radius", 8));

        // bus_d(90,64,0) 바로 옆이어도 버스 정류장은 섬 간 이동이 안 되므로 가장 가까운 택시 승강장 stand_b(100,64,0)를 가리킨다
        var near = TransitOptions.nearestInWorld(config, "world", 90, 64, 0).orElseThrow();
        assertEquals("stand_b", near.station().id());
        assertEquals(TransitMode.TAXI, near.station().mode());
        assertEquals(10, near.distance(), 1e-9);
        // 버스 정류장만 있는 월드에는 안내할 곳이 없다
        var busOnly = TransitConfig.parse(Map.of("bus", Map.of("fare", 300, "routes", List.of(
                Map.of("id", "r", "stops", List.of("bus_a", "bus_b"))))), TransitTestNetwork.REGISTRY);
        assertTrue(TransitOptions.nearestInWorld(busOnly, "world", 0, 64, 0).isEmpty());
        assertTrue(TransitOptions.nearest(busOnly, "world", 10, 64, 0).isPresent(), "일반 이용 안내는 버스 정류장도 본다");
    }

    @Test
    void busNeverOffersAStopInAnotherWorld() {
        // 설정 읽기가 걸러내지만, 네트워크에 다른 월드 정류장이 노선으로 들어와 있어도 목록에 넣지 않는다 (POL-104)
        var near = new Station("bus_a", TransitMode.BUS, "a", "world", 0, 64, 0, 0, 0, java.util.Optional.empty());
        var sameWorld = new Station("bus_b", TransitMode.BUS, "b", "world", 10, 64, 0, 0, 0, java.util.Optional.empty());
        var island = new Station("bus_x", TransitMode.BUS, "x", "world_country", 0, 64, 0, 0, 0, java.util.Optional.empty());
        var network = new TransitNetwork(List.of(near, sameWorld, island),
                List.of(new BusRoute("r", "r", List.of("bus_a", "bus_x", "bus_b"))));
        var base = TransitConfig.empty();
        var config = new TransitConfig(java.util.Optional.of(300L), base.trainFare(), base.taxi(), base.taxiRide(),
                base.boardRadius(), base.menu(), base.busMenu(), base.searchRange(), base.blocked(), network, List.of());

        assertEquals(List.of("bus_b"), ids(TransitOptions.destinations(config, near, c -> List.of())));
    }

    @Test
    void taxiCategoriesAreConfigurableAndDefaultExcludesShops() {
        var config = config(Map.of("taxi", Map.of("stands", List.of("stand_a", "stand_b"),
                "destination-categories", List.of("taxi", "train"))));
        var from = config.network().station(TransitMode.TAXI, "stand_a").orElseThrow();
        var seen = new java.util.ArrayList<Set<String>>();

        var options = TransitOptions.destinations(config, from, categories -> {
            seen.add(categories);
            return List.of();
        });

        assertEquals(List.of("stand_b", "train_city", "train_farm"), ids(options));
        assertTrue(seen.isEmpty(), "내비 분류가 없으면 내비를 읽지 않는다");
        assertEquals(Set.of("taxi", "bus", "train", "public", "delivery"), TransitConfig.empty().taxiRide().categories());
    }
}
