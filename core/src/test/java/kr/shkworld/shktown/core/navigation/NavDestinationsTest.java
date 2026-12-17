package kr.shkworld.shktown.core.navigation;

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
}
