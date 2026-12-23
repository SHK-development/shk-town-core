package kr.shkworld.shktown.config.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.core.transit.BusRoute;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TaxiKind;
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.core.transit.TransitOptions;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class TransitConfigLoaderTest {
    private static final LocationRegistry REGISTRY = LocationRegistry.parse(Map.of(),
            Map.of("bus_a", Map.of("world", "world", "x", 1, "y", 64, "z", 1),
                    "bus_b", Map.of("world", "world", "x", 9, "y", 64, "z", 9),
                    "train_city", Map.of("world", "world", "x", 5, "y", 70, "z", 5)),
            Map.of(), "world"::equals);

    private static YamlConfiguration shipped() throws IOException {
        try (var in = TransitConfigLoaderTest.class.getResourceAsStream("/transit.yml")) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    /** 배포 기본값을 지점 {@code ids}만 등록한 서버에서 읽는다. 섬 이름은 월드 이름과 같다. */
    private static TransitConfig shippedWith(String... ids) throws IOException {
        var points = new java.util.HashMap<String, Object>();
        for (var id : ids) {
            points.put(id, Map.of("world", "island1", "x", 1, "y", 64, "z", 1));
        }
        return TransitConfigLoader.load(shipped(), LocationRegistry.parse(Map.of(), points, Map.of(), "island1"::equals));
    }

    @Test
    void shippedDefaultHasConfirmedFaresAndOnlyAsksForCoordinates() throws IOException {
        var config = shippedWith();

        assertEquals(Optional.of(500L), config.fare(TransitMode.BUS), "순환버스 500원 [확정] (TRANSIT-REQ-052)");
        assertEquals(1000, config.train().ticket().price(), "기차표 1,000원 [확정]");
        assertEquals(60, config.train().intervalSeconds(), "매분 00초 [확정]");
        assertEquals(300, config.train().cooldownSeconds(), "기차 재사용 5분 [확정]");
        assertTrue(!config.train().open(), "두 역을 등록하기 전에는 운행하지 않는다");
        assertEquals(List.of(), config.network().routes());
        assertTrue(config.warnings().stream().allMatch(warning -> warning.contains("/shkmap set")),
                "좌표 미등록 말고 다른 경고는 없어야 한다: " + config.warnings());
        assertEquals(EnumSet.allOf(BlockedState.class), config.blocked());
        assertEquals(TransitConfig.DEFAULT_SEARCH_RANGE, config.searchRange());
        var taxi = config.taxi();
        assertEquals(4500, taxi.normal().rates().baseFare(), "일반 기본 4,500원 [확정]");
        assertEquals(6500, taxi.vip().rates().baseFare(), "VIP 기본 6,500원 [확정]");
        assertEquals(0, new java.math.BigDecimal(10).compareTo(taxi.normal().rates().perBlock()), "1블록당 10원 [확정]");
        assertEquals(0, new java.math.BigDecimal(10).compareTo(taxi.vip().rates().perBlock()));
        assertEquals(3, taxi.waitSeconds(), "호출 대기 3초 [확정]");
        assertEquals(300, taxi.normal().cooldownSeconds(), "일반 재사용 5분 [확정]");
        assertEquals(1800, taxi.vip().cooldownSeconds(), "VIP 재사용 30분 [확정]");
        assertEquals(16, taxi.normal().rideSeconds(650));
        assertEquals(9, taxi.vip().rideSeconds(650));
        assertEquals(java.util.stream.IntStream.rangeClosed(0, 41).mapToObj(i -> "customblock:road_" + i).collect(java.util.stream.Collectors.toSet()),
                taxi.road().blocks(), "맵에 깔린 도로 블록 42종");
        assertEquals(kr.shkworld.shktown.core.transit.TransitObjects.DEFAULT, config.objects());
    }

    @Test
    void shippedIsland2BusStaysOffUntilTurnedOn() throws IOException {
        var stops = List.of("bus_island2_station", "bus_lumberyard", "bus_mine", "bus_farm", "bus_slaughterhouse", "bus_freshwater");
        var points = new java.util.HashMap<String, Object>();
        stops.forEach(id -> points.put(id, Map.of("world", "island2", "x", 1, "y", 64, "z", 1)));
        var registry = LocationRegistry.parse(Map.of(), points, Map.of(), "island2"::equals);
        var yaml = shipped();

        assertEquals(List.of(), TransitConfigLoader.load(yaml, registry).network().routes(), "좌표가 남아 있어도 꺼져 있다");

        for (var route : yaml.getList("bus.routes")) {
            if (route instanceof Map<?, ?> map && "island2_line".equals(map.get("id"))) {
                @SuppressWarnings("unchecked")
                var values = (Map<String, Object>) map;
                values.put("enabled", true);
            }
        }
        var routes = TransitConfigLoader.load(yaml, registry).network().routes();
        assertEquals(1, routes.size());
        assertEquals(stops, routes.getFirst().stops());
        assertEquals("island2", routes.getFirst().island());
    }

    @Test
    void shippedLoopRoutesRunOnceTheirPointsAreRegistered() throws IOException {
        var north = List.of("bus_cityhall_west", "bus_univ_east", "bus_yeokseo", "bus_station", "bus_wedding_stadium",
                "bus_apartment");
        var south = List.of("bus_cityhall_east", "bus_workshop", "bus_furniture", "bus_police", "bus_hospital", "bus_south_cross",
                "bus_south_plaza", "bus_broadcast", "bus_west_houses", "bus_highschool");
        var ids = new java.util.ArrayList<>(north);
        ids.addAll(south);
        ids.addAll(List.of("bus_interior_north", "bus_bell_north", "bus_map_north", "bus_interior_south", "train_station", "taxi_01",
                "taxi_35", "building_01", "building_17", "building_55"));

        var config = shippedWith(ids.toArray(String[]::new));

        assertEquals(List.of(north, south), config.network().routes().stream().map(route -> route.stops()).toList());
        for (var route : config.network().routes()) {
            assertEquals(BusRoute.Mode.LOOP, route.mode());
            assertEquals("island1", route.island());
            assertEquals(3, route.moveSeconds());
            assertEquals(2, route.stopSeconds());
        }
        var northCabin = config.network().routes().getFirst().cabin().orElseThrow();
        assertEquals("bus_interior_north", northCabin.spot().id());
        assertEquals(List.of("bus_bell_north"), northCabin.bells().stream().map(station -> station.id()).toList());
        assertEquals(List.of("bus_map_north"), northCabin.maps().stream().map(station -> station.id()).toList());
        var southRoute = config.network().routes().getLast();
        assertEquals("bus_interior_south", southRoute.cabin().orElseThrow().spot().id());
        assertEquals(Optional.of("shktown:transit_bus_south"), southRoute.item());
        assertEquals(List.of("taxi_01", "taxi_35"),
                config.network().stations(TransitMode.TAXI).stream().map(station -> station.id()).toList());
        // 기차역은 건물 목적지에도 같은 지점으로 들어가고, 좌표를 찍은 건물만 나온다
        assertEquals(List.of("building_01", "train_station", "building_17", "building_55"),
                config.network().stations(TransitMode.BUILDING).stream().map(station -> station.id()).toList());
    }

    @Test
    void shippedTrainRunsWhenBothStationsAreRegistered() throws IOException {
        var line = shippedWith("train_gate_1", "train_hall_1", "train_platform_1", "train_gate_2", "train_hall_2",
                "train_platform_2").train();

        assertTrue(line.open());
        assertEquals("2섬 기차역", line.other(line.end("island1").orElseThrow()).orElseThrow().name());
    }

    /** 새 맵을 옛 맵과 같은 월드 이름으로 넣으면 옛 2섬 역 좌표가 locations.yml에 남아 있다. */
    @Test
    void shippedTrainStaysClosedWhenOldIslandTwoPointsRemain() throws IOException {
        var config = shippedWith("train_station", "taxi_01", "train_lumberyard", "train_mine", "train_farm",
                "train_slaughterhouse", "train_freshwater");

        assertEquals(List.of("train_station"),
                config.network().stations(TransitMode.TRAIN).stream().map(station -> station.id()).toList());
        assertTrue(!config.train().open(), "옛 역 좌표로는 운행하지 않는다");
        var stand = config.network().station(TransitMode.TAXI, "taxi_01").orElseThrow();
        assertEquals(List.of(TransitMode.BUILDING), config.taxi().destinations(config.network(), TaxiKind.NORMAL, stand).stream()
                .map(TransitOptions.Option::station).filter(station -> station.id().equals("train_station")).map(Station::mode).toList(),
                "기차역은 건물 목록에만 나온다");
    }

    @Test
    void shippedTaxiCabinsAreLaidOutFromThreePoints() throws IOException {
        var taxi = shippedWith("taxi_cabin_1", "taxi_cabin_2", "taxi_cabin_row2", "taxi_vip_cabin_1").taxi();

        assertEquals(20, taxi.normal().cells().size());
        assertTrue(taxi.open(TaxiKind.NORMAL));
        assertEquals(1, taxi.vip().cells().size(), "간격을 모르면 첫 칸만 쓴다");
        assertTrue(taxi.open(TaxiKind.VIP));
    }

    @Test
    void yamlRoutesAndTrainStationsResolveThroughTheRegistry() {
        var yaml = YamlConfiguration.loadConfiguration(new java.io.StringReader("""
                bus:
                  fare: 300
                  routes:
                    - id: line1
                      name: 1번
                      stops: [bus_a, {ref: bus_b, name: 시장 앞}]
                train:
                  fare: 500
                  stations:
                    - {ref: train_city, name: 도시역, side: city}
                    - {ref: nowhere}
                move:
                  search-range: 5
                blocked-states: [fainted]
                """));

        var config = TransitConfigLoader.load(yaml, REGISTRY);

        assertEquals(List.of("bus_a", "bus_b"), config.network().routes().get(0).stops());
        assertEquals("시장 앞", config.network().station(TransitMode.BUS, "bus_b").orElseThrow().name());
        assertEquals(1, config.network().stations(TransitMode.TRAIN).size());
        assertEquals(2, config.warnings().size(), "객실 없는 노선과 없는 지점 nowhere만 경고: " + config.warnings());
        assertTrue(config.warnings().getLast().contains("nowhere"));
        assertEquals(5, config.searchRange());
        assertEquals(EnumSet.of(BlockedState.FAINTED), config.blocked());
    }

    @Test
    void taxiMapComesFromItsOwnFile() throws Exception {
        assertTrue(shipped().getString(TransitConfigLoader.MAP_FILE, "").endsWith("map.yml"));
        assertEquals(Optional.empty(), shippedWith().taxiMap(), "약도 파일이 없으면 목록 화면");
        var map = new YamlConfiguration();
        map.loadFromString("""
                island: island1
                overview: {image: overview, view: [-10, -10, 10, 10]}
                bus: {image: bus, view: [-10, -10, 10, 10]}
                zones:
                  - {key: all, name: 전체, range: [-10, -10, 10, 10], image: zone_all, view: [-10.5, -10, 10, 10]}
                route-markers: {north_loop: marker_north}
                """);

        var config = TransitConfigLoader.load(shipped(), map, REGISTRY);

        var read = config.taxiMap().orElseThrow(() -> new AssertionError(config.warnings()));
        assertEquals(-10.5, read.zones().getFirst().sheet().view().x1());
        assertEquals("marker_north", read.routeMarkers().get("north_loop"));
        assertEquals(4500, config.taxi().normal().rates().baseFare(), "나머지 택시 설정은 그대로 읽는다");
    }
}
