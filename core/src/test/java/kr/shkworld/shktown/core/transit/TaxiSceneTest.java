package kr.shkworld.shktown.core.transit;

import static kr.shkworld.shktown.core.transit.TransitTestNetwork.config;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class TaxiSceneTest {
    private static final Map<String, Object> BUILT = Map.of("first", "bus_b", "count", 1);

    private static TransitConfig with(Map<String, Object> scene) {
        return config(Map.of("taxi", Map.of("cells", BUILT, "scene", scene)));
    }

    @Test
    void sceneCellsReplaceTheBuiltOnesAndNeverOverlap() {
        var config = with(Map.of("enabled", true, "cells", Map.of("first", "bus_a", "spacing", 100, "count", 3, "per-row", 2)));

        assertEquals(List.of(), config.warnings());
        var taxi = config.taxi();
        var scene = taxi.scene().orElseThrow();
        assertEquals(scene.normal(), taxi.normal().cells());
        assertEquals(scene.vip(), taxi.vip().cells());
        var first = scene.normal().getFirst();
        assertEquals(List.of(0.0, 100.0, 0.0), scene.normal().stream().map(cell -> cell.x() - first.x()).toList());
        assertEquals(List.of(0.0, 0.0, 100.0), scene.normal().stream().map(cell -> cell.z() - first.z()).toList());
        var all = Stream.of(scene.normal(), scene.vip(), List.of(scene.preview())).flatMap(List::stream).toList();
        assertEquals(7, all.stream().map(cell -> cell.x() + " " + cell.z()).distinct().count());
        assertEquals(7, all.stream().map(Station::id).distinct().count());
    }

    @Test
    void builtCellsAreUsedWhenTheSceneIsOffOrUnregistered() {
        var off = with(Map.of("enabled", false, "cells", Map.of("first", "bus_a")));
        var missing = with(Map.of("enabled", true, "cells", Map.of("first", "not_yet")));

        assertEquals(List.of(), off.warnings());
        assertTrue(String.join(" ", missing.warnings()).contains("not_yet"));
        for (var config : List.of(off, missing)) {
            assertEquals(Optional.empty(), config.taxi().scene());
            assertEquals(1, config.taxi().normal().cells().size());
        }
    }

    @Test
    void streetPiecesCoverTheWholeRangeAndReachTheEndAtTheSetSpeed() {
        var scene = with(Map.of("enabled", true, "cells", Map.of("first", "bus_a"))).taxi().scene().orElseThrow();

        assertEquals(List.of(128.0, 64.0, 0.0, -64.0), Stream.of(0, 1, 2, 3).map(scene::start).toList());
        assertEquals(512, scene.ticksToEnd(128), 1e-9, "256블록을 초당 10블록으로");
        assertEquals(128, scene.offset(512), 1e-9);
        assertEquals(-128, scene.offset(0), 1e-9);
    }

    @Test
    void nightMayCrossMidnight() {
        var evening = new TaxiScene.Night("_night", 13_000, 23_000);
        var late = new TaxiScene.Night("_night", 20_000, 2_000);

        assertTrue(evening.at(13_000) && evening.at(22_999));
        assertFalse(evening.at(23_000) || evening.at(6_000));
        assertTrue(late.at(23_999) && late.at(0));
        assertFalse(late.at(2_000) || late.at(12_000));
    }
}
