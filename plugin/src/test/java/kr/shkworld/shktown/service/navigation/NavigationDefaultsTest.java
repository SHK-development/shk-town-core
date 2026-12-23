package kr.shkworld.shktown.service.navigation;

import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.navigation.NavDestinations;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NavigationDefaultsTest {
    /** 기본 navigation.yml의 섬 경계와 공용 목적지가 그대로 읽힌다. */
    @Test
    void shippedDefaultsLoadWithoutWarnings() throws Exception {
        YamlConfiguration yaml;
        try (var reader = new InputStreamReader(Objects.requireNonNull(
                getClass().getClassLoader().getResourceAsStream("navigation.yml")), StandardCharsets.UTF_8)) {
            yaml = YamlConfiguration.loadConfiguration(reader);
        }
        var common = yaml.getMapList("common");
        var points = common.stream().collect(Collectors.toMap(entry -> String.valueOf(entry.get("ref")),
                entry -> Map.of("world", "world", "x", 1, "y", 64, "z", 1)));

        var loaded = NavDestinations.parse(common, "world"::equals,
                LocationRegistry.parse(Map.of(), points, Map.of(), "world"::equals));

        assertEquals(List.of(), loaded.warnings());
        assertEquals(common.size(), loaded.size());
        assertEquals("수리 스테이션", loaded.find("repair_station").orElseThrow().name());
        assertEquals("벌목장", loaded.find("site_lumberyard").orElseThrow().name());
        assertEquals(-2278, yaml.getDouble("island-border-x"));
    }
}
