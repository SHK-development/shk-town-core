package kr.shkworld.shktown.core.navigation;

import kr.shkworld.shktown.core.location.LocationRegistry;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NavDestinationsTest {
    private static Map<String, Object> entry(String id, String category, String world, Object x) {
        return Map.of("id", id, "name", "이름 " + id, "category", category, "world", world, "x", x, "y", 64, "z", 0);
    }

    @Test
    void badEntriesAreSkippedWithWarningsAndOthersLoad() {
        var loaded = NavDestinations.parse(List.of(
                entry("bus_1", "bus", "world", 10),
                entry("BUS_1", "bus", "world", 20),
                entry("한글", "bus", "world", 0),
                entry("shop_a", "mall", "world", 0),
                entry("shop_b", "shop", "nether_x", 0),
                entry("shop_c", "shop", "world", "abc"),
                entry("taxi_1", "TAXI", "world", "5.5")), "world"::equals);

        assertEquals(2, loaded.size());
        assertEquals(5, loaded.warnings().size());
        assertEquals(5.5, loaded.find("TAXI_1").orElseThrow().x());
        assertEquals(NavCategory.TAXI, loaded.find("taxi_1").orElseThrow().category());
        assertEquals("", loaded.find("bus_1").orElseThrow().sub());
    }

    @Test
    void nearbyIsSameWorldSortedByDistance() {
        var loaded = NavDestinations.parse(List.of(
                entry("far", "bus", "world", 100),
                entry("near", "bus", "world", 10),
                entry("shop", "shop", "world", 1),
                entry("other", "bus", "world_nether", 1)), world -> true);

        var ids = loaded.nearby(NavCategory.BUS, "world", 0, 64, 0).stream().map(NavDestination::id).toList();

        assertEquals(List.of("near", "far"), ids);
    }

    @Test
    void arrowIsRelativeToFacing() {
        // 남쪽(+Z)을 보고 있을 때
        assertEquals("↑", NavDestinations.arrow(0, 10, 0));
        assertEquals("↓", NavDestinations.arrow(0, -10, 0));
        // 남쪽을 볼 때 동쪽(+X)은 왼쪽
        assertEquals("←", NavDestinations.arrow(10, 0, 0));
        // 서쪽(yaw 90)을 볼 때 -X가 정면
        assertEquals("↑", NavDestinations.arrow(-10, 0, 90));
        assertEquals("↗", NavDestinations.arrow(-10, -10, 90));
    }

    /** ref는 레지스트리 지점의 좌표를 쓰고, 없는 id·구역 id는 그 항목만 경고하고 건너뛴다 (LOC-REQ-005). */
    @Test
    void refTakesTheCoordinatesFromTheRegistry() {
        var registry = LocationRegistry.parse(Map.of("city", "world"),
                Map.of("plaza", Map.of("world", "city", "x", 100.5, "y", 64, "z", 20.5)),
                Map.of("lake", Map.of("kind", "fishing", "world", "city", "min", List.of(0, 0, 0), "max", List.of(1, 1, 1))),
                "world"::equals);

        var loaded = NavDestinations.parse(List.of(
                Map.of("id", "bus_plaza", "name", "광장", "category", "bus", "ref", "plaza"),
                Map.of("id", "bus_gone", "name", "없음", "category", "bus", "ref", "nowhere"),
                Map.of("id", "bus_zone", "name", "구역", "category", "bus", "ref", "lake"),
                entry("shop_inline", "shop", "world", 3)), "world"::equals, registry);

        var plaza = loaded.find("bus_plaza").orElseThrow();
        assertEquals("world", plaza.world());
        assertEquals(100.5, plaza.x());
        assertEquals(20.5, plaza.z());
        assertTrue(loaded.find("shop_inline").isPresent(), "인라인 좌표는 그대로");
        assertEquals(2, loaded.size());
        assertEquals(2, loaded.warnings().size());
    }
}
