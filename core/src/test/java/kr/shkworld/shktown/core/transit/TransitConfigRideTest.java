package kr.shkworld.shktown.core.transit;

import static kr.shkworld.shktown.core.transit.TransitTestNetwork.config;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TransitConfigRideTest {
    @Test
    void defaultsAreTheProvisionalValuesWithoutWarnings() {
        var config = config(Map.of());

        assertEquals(List.of(), config.warnings());
        assertEquals(6, config.boardRadius());
        assertEquals("shk-transit", config.menus().choose());
        var taxi = config.taxi();
        assertEquals(3, taxi.waitSeconds());
        assertEquals(4, taxi.standRadius());
        assertEquals(false, taxi.interIsland());
        assertEquals(Set.of("building", "taxi", "bus"), taxi.categories());
        assertEquals(300, taxi.normal().cooldownSeconds());
        assertEquals(1800, taxi.vip().cooldownSeconds());
        assertEquals(6500, taxi.vip().rates().baseFare());
        assertFalse(taxi.open(TaxiKind.NORMAL), "내부 칸을 등록하기 전에는 부를 수 없다");
    }

    @Test
    void menuNameIsValidatedBecauseItGoesIntoAConsoleCommand() {
        assertEquals("", config(Map.of("menu", "")).menus().choose(), "빈 값은 메뉴를 쓰지 않는다");
        assertEquals("other-menu", config(Map.of("menu", "other-menu")).menus().choose());
        var bad = config(Map.of("menu", "a b; op x"));
        assertEquals("shk-transit", bad.menus().choose());
        assertTrue(String.join(" ", bad.warnings()).contains("menu:"));
    }

    @Test
    void operatorValuesAreRead() {
        var config = config(Map.of("board-radius", 4.5, "taxi", Map.of("stands", List.of("stand_a"), "cooldown-seconds", 60,
                "call", Map.of("wait-seconds", 5, "stand-radius", 2), "ride", Map.of("base-seconds", 1, "blocks-per-second", 10),
                "destination-categories", List.of("bus", "TRAIN"),
                "cells", Map.of("first", "bus_a", "second", "bus_b", "count", 3, "per-row", 3),
                "vip", Map.of("base-fare", 7000, "per-block", "12.5", "cooldown-seconds", 90, "roads", List.of("shktown:asphalt", "STONE"),
                        "road-range", 2, "cells", Map.of("first", "bus_c", "count", 1)))));

        assertEquals(List.of(), config.warnings());
        assertEquals(4.5, config.boardRadius());
        var taxi = config.taxi();
        assertEquals(5, taxi.waitSeconds());
        assertEquals(2, taxi.standRadius());
        assertEquals(60, taxi.normal().cooldownSeconds());
        assertEquals(1 + 13, taxi.normal().rideSeconds(139));
        assertEquals(List.of(10.0, 40.0, 70.0), taxi.normal().cells().stream().map(Station::x).toList());
        assertEquals(Set.of("bus", "train"), taxi.categories());
        assertEquals("12.5", taxi.vip().rates().perBlock().toPlainString());
        assertEquals(7000, taxi.vip().rates().baseFare());
        assertEquals(90, taxi.vip().cooldownSeconds());
        assertEquals(Set.of("shktown:asphalt", "minecraft:stone"), taxi.road().blocks());
        assertTrue(taxi.open(TaxiKind.NORMAL) && taxi.open(TaxiKind.VIP));
    }

    @Test
    void invalidValuesFallBackToDefaultsWithWarnings() {
        var config = config(Map.of("board-radius", -1, "taxi", Map.of("call", Map.of("wait-seconds", 600, "stand-radius", "abc"),
                "destination-categories", List.of("taxi", "public"), "cooldown-seconds", -1,
                "cells", Map.of("first", "bus_a", "second", "not_yet", "count", 20),
                "vip", Map.of("base-fare", -5, "roads", List.of("도로")))));

        assertEquals(6, config.boardRadius());
        assertEquals(3, config.taxi().waitSeconds());
        assertEquals(4, config.taxi().standRadius());
        assertEquals(Set.of("taxi"), config.taxi().categories(), "모르는 분류만 건너뛴다");
        assertEquals(1, config.taxi().normal().cells().size(), "간격을 모르면 첫 칸만 쓴다");
        assertEquals(6500, config.taxi().vip().rates().baseFare());
        assertFalse(config.taxi().open(TaxiKind.VIP));
        var warnings = String.join("\n", config.warnings());
        for (var key : List.of("board-radius", "taxi.call.wait-seconds", "taxi.call.stand-radius", "public", "taxi.cooldown-seconds",
                "taxi.cells", "not_yet", "taxi.vip.base-fare", "taxi.vip.roads")) {
            assertTrue(warnings.contains(key), key + " 경고 없음: " + warnings);
        }
    }

    @Test
    void busModelsAreOffUnlessTurnedOn() {
        assertFalse(config(Map.of()).objects().showBuses());
        assertTrue(config(Map.of("objects", Map.of("show-buses", true))).objects().showBuses());
        var wrong = config(Map.of("objects", Map.of("show-buses", "켬")));
        assertFalse(wrong.objects().showBuses());
        assertEquals(1, wrong.warnings().size());
    }

    /** 붙어 있는 블록으로 만든 노선도에는 안내가 하나, 떨어진 노선도에는 저마다 하나다. */
    @Test
    void oneBoardForEachMapOnTheWall() {
        var wall = new java.util.ArrayList<Station>();
        for (int x : new int[]{0, 1, 2}) {
            for (int y : new int[]{64, 65}) {
                wall.add(map("wall_" + x + "_" + y, x, y));
            }
        }
        wall.add(map("far", 30, 64));
        assertEquals(Set.of("wall_1_65", "far"),
                TransitObjects.boards(wall).stream().map(Station::id).collect(java.util.stream.Collectors.toSet()));
        // 양 끝을 먼저 등록하고 사이를 나중에 등록해도 한 장이다
        assertEquals(List.of("middle"), TransitObjects.boards(List.of(map("left", 0, 64), map("right", 6, 64), map("middle", 3, 64)))
                .stream().map(Station::id).toList());
        assertEquals(List.of(), TransitObjects.boards(List.of()));
    }

    private static Station map(String id, double x, double y) {
        return new Station(id, TransitMode.BUS, id, "world", x, y, 0, 0, 0, java.util.Optional.empty());
    }

    @Test
    void objectLooksAreReadAndBadSizesFallBack() {
        var config = config(Map.of("objects", Map.of("side-gap", 6, "bus", Map.of("item", "shktown:bus", "scale", List.of(1, 1, 1)),
                "taxi-stand", Map.of("scale", List.of(1, 1), "click-width", 99))));

        assertEquals("shktown:bus", config.objects().bus().item());
        assertEquals(1f, config.objects().bus().scaleZ());
        assertEquals(TransitObjects.DEFAULT.taxiStand(), config.objects().taxiStand());
        assertEquals(2, config.warnings().size());
        // 남쪽(yaw 0)을 보면 앞은 +z, 왼쪽은 +x다
        var stop = TransitTestNetwork.stop("a", "world", 10);
        assertEquals(new TransitObjects.Spot(13, 64, 3.5, 0), config.objects().spot(stop, config.objects().bus(), 0, 2));
        assertEquals(new TransitObjects.Spot(7, 64, 3.5, 0), config.objects().spot(stop, config.objects().bus(), 1, 2));
    }
}
