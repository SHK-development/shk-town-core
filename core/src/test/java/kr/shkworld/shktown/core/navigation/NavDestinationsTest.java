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
    void nearbyIsSameIslandSortedByDistance() {
        var loaded = NavDestinations.parse(List.of(
                entry("far", "bus", "world", 100),
                entry("near", "bus", "world", 10),
                entry("shop", "shop", "world", 1),
                entry("other", "bus", "world_nether", 1)), world -> true);

        var ids = loaded.nearby(NavCategory.BUS, NavIslands.BY_WORLD, "world", 0, 64, 0).stream().map(NavDestinations.Row::id).toList();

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

    @Test
    void 번호를_붙인_지점마다_목적지가_하나씩_생긴다() {
        var at = Map.of("world", "world", "x", 1, "y", 64, "z", 1);
        var registry = LocationRegistry.parse(Map.of(),
                Map.of("nav_shop_store", at, "nav_shop_store_2", at, "nav_shop_store_3", at, "repair_merchant_1", at,
                        "repair_merchant_2", at), Map.of(), "world"::equals);

        var loaded = NavDestinations.parse(List.of(
                Map.of("id", "shop_store", "name", "편의점", "category", "shop", "ref", "nav_shop_store"),
                Map.of("id", "shop_repair", "name", "수리상인", "category", "shop", "ref", "repair_merchant_1"),
                Map.of("id", "store_harbor", "name", "항구 편의점", "category", "shop", "ref", "nav_shop_store_3")),
                "world"::equals, registry);

        assertEquals(List.of(), loaded.warnings());
        assertEquals("편의점", loaded.find("shop_store_2").orElseThrow().name());
        assertEquals("수리상인", loaded.find("shop_repair_2").orElseThrow().name());
        assertTrue(loaded.find("shop_store_3").isEmpty(), "이름을 직접 적은 지점은 겹쳐 넣지 않는다");
        assertEquals(5, loaded.size());
    }

    @Test
    void 같은_시설이_여러_곳이면_목록에는_가까운_한_곳만_나온다() {
        var registry = LocationRegistry.parse(Map.of(), Map.of("nav_shop_store", point(100), "nav_shop_store_2", point(30),
                "nav_shop_store_3", point(-10), "nav_shop_fish", point(50)), Map.of(), "world"::equals);
        var loaded = NavDestinations.parse(List.of(
                Map.of("id", "shop_store", "name", "편의점", "category", "shop", "ref", "nav_shop_store"),
                Map.of("id", "shop_fish", "name", "물고기 거래", "category", "shop", "ref", "nav_shop_fish")),
                "world"::equals, registry);
        var islands = new NavIslands(java.util.OptionalDouble.of(0));

        var rows = loaded.nearby(NavCategory.SHOP, islands, "world", 5, 64, 0);

        assertEquals(List.of("shop_store", "shop_fish"), rows.stream().map(NavDestinations.Row::id).toList());
        assertEquals("shop_store_2", rows.get(0).destination().id(), "경계 너머의 더 가까운 편의점은 다른 섬이다");
        assertEquals("shop_store_2", loaded.resolve("shop_store", islands, "world", 5, 64, 0).orElseThrow().id());
        assertEquals("shop_store_3", loaded.resolve("shop_store", islands, "world", -5, 64, 0).orElseThrow().id());
        assertEquals("shop_fish", loaded.resolve("shop_fish", islands, "world", -5, 64, 0).orElseThrow().id(),
                "이 섬에 없는 곳도 ID로 고르면 찾는다");
        assertEquals(List.of(), loaded.nearby(NavCategory.BUS, islands, "world", 5, 64, 0));
    }

    @Test
    void 교통_지점은_번호가_달라도_다른_곳이라_늘리지_않는다() {
        var registry = LocationRegistry.parse(Map.of(), Map.of("train_platform_1", point(1), "train_platform_2", point(2)),
                Map.of(), "world"::equals);

        var loaded = NavDestinations.parse(List.of(
                Map.of("id", "train_platform_1", "name", "1섬 기차역", "category", "train", "ref", "train_platform_1")),
                "world"::equals, registry);

        assertEquals(1, loaded.size());
    }

    private static Map<String, Object> point(int x) {
        return Map.of("world", "world", "x", x, "y", 64, "z", 0);
    }
}
