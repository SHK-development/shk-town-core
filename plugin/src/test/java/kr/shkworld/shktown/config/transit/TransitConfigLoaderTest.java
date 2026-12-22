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
import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMode;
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
        assertEquals(Optional.of(500L), config.fare(TransitMode.TRAIN), "기차 500원 [확정]");
        assertEquals(List.of(), config.network().routes());
        assertTrue(config.warnings().stream().allMatch(warning -> warning.contains("/shkmap set")),
                "좌표 미등록 말고 다른 경고는 없어야 한다: " + config.warnings());
        assertEquals(EnumSet.allOf(BlockedState.class), config.blocked());
        assertEquals(TransitConfig.DEFAULT_SEARCH_RANGE, config.searchRange());
        assertEquals(500, config.taxi().baseFare(), "택시 값은 임시 기본값");
    }

    @Test
    void shippedLoopRoutesRunOnceTheirPointsAreRegistered() throws IOException {
        var north = List.of("bus_cityhall", "bus_univ_east", "bus_yeokseo", "bus_station", "bus_wedding_stadium");
        var south = List.of("bus_cityhall", "bus_workshop", "bus_furniture", "bus_police", "bus_hospital", "bus_south_cross",
                "bus_south_plaza", "bus_broadcast", "bus_west_houses", "bus_highschool");
        var ids = new java.util.ArrayList<>(north);
        ids.addAll(south.subList(1, south.size()));
        ids.addAll(List.of("bus_interior", "train_station", "taxi_01", "taxi_35"));

        var config = shippedWith(ids.toArray(String[]::new));

        assertEquals(List.of(north, south), config.network().routes().stream().map(route -> route.stops()).toList());
        for (var route : config.network().routes()) {
            assertTrue(route.loop());
            assertEquals(3, route.moveSeconds());
            assertEquals(2, route.stopSeconds());
            assertEquals("bus_interior", route.cabin().orElseThrow().spot().id());
        }
        assertEquals(List.of("taxi_01", "taxi_35"),
                config.network().stations(TransitMode.TAXI).stream().map(station -> station.id()).toList());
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
        assertEquals(1, config.warnings().size(), "없는 지점 nowhere만 경고");
        assertTrue(config.warnings().get(0).contains("nowhere"));
        assertEquals(5, config.searchRange());
        assertEquals(EnumSet.of(BlockedState.FAINTED), config.blocked());
    }
}
