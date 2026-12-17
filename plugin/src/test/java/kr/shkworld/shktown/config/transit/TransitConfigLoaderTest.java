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

    @Test
    void shippedDefaultHasConfirmedFaresNoWarningsAndAnEmptyNetwork() throws IOException {
        var config = TransitConfigLoader.load(shipped(), REGISTRY);

        assertEquals(List.of(), config.warnings());
        assertEquals(Optional.of(300L), config.fare(TransitMode.BUS), "버스 300원 [확정]");
        assertEquals(Optional.of(500L), config.fare(TransitMode.TRAIN), "기차 500원 [확정]");
        assertEquals(List.of(), config.network().routes());
        assertEquals(List.of(), config.network().stations(TransitMode.TRAIN));
        assertEquals(EnumSet.allOf(BlockedState.class), config.blocked());
        assertEquals(TransitConfig.DEFAULT_SEARCH_RANGE, config.searchRange());
        assertEquals(500, config.taxi().baseFare(), "택시 값은 임시 기본값");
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
