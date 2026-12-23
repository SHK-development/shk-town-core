package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import kr.shkworld.shktown.core.transit.TaxiMapPlan.Box;
import kr.shkworld.shktown.core.transit.TaxiMapPlan.Tab;
import org.junit.jupiter.api.Test;

/** 택시 약도의 설정 읽기와 표식 자리. 좌표는 {@link TransitTestNetwork}의 임시 배치다. */
class TaxiMapTest {
    private static final Box FRAME = new Box(8, 47, 232, 160);

    private static Map<String, Object> zone(String key, List<Integer> range, List<Integer> view) {
        return Map.of("key", key, "name", key + " 구역", "range", range, "image", "zone_" + key, "view", view);
    }

    private static Map<String, Object> map() {
        var map = new LinkedHashMap<String, Object>();
        map.put("island", "world");
        map.put("overview", Map.of("image", "overview", "view", List.of(-100, -100, 200, 400)));
        map.put("bus", Map.of("image", "bus", "view", List.of(-100, -100, 200, 400)));
        map.put("bus-legend", "안내");
        map.put("zones", List.of(zone("west", List.of(-100, -100, 50, 400), List.of(-100, -100, 132, 60)),
                zone("east", List.of(50, -100, 200, 400), List.of(0, -100, 232, 60))));
        map.put("route-markers", Map.of("r1", "marker_1", "r2", "marker_2"));
        return map;
    }

    private static TransitConfig config(Map<String, Object> map) {
        return TransitTestNetwork.config(Map.of("taxi", Map.of("stands", List.of("stand_a", "stand_b"), "map", map,
                "destination-categories", List.of("building", "taxi", "bus", "train"))));
    }

    private static List<String> mapWarnings(TransitConfig config) {
        return config.warnings().stream().filter(warning -> warning.contains("taxi.map")).toList();
    }

    private static TaxiMapPlan plan(TransitConfig config) {
        var from = config.network().station(TransitMode.TAXI, "stand_a").orElseThrow();
        return TaxiMapPlan.of(config.taxiMap().orElseThrow(), config.network(), config.taxi().destinations(config.network(), TaxiKind.NORMAL, from), "시", "역");
    }

    @Test
    void validMapIsRead() {
        var config = config(map());

        assertEquals(List.of(), mapWarnings(config));
        var map = config.taxiMap().orElseThrow();
        assertEquals(List.of("west", "east"), map.zones().stream().map(TaxiMap.Zone::key).toList());
        assertEquals("east", map.zoneAt(50, 0).orElseThrow().key(), "경계는 한 구역에만 속한다");
        assertTrue(map.images().containsAll(List.of("overview", "bus_small", "zone_west_small", "marker_2", "taxi_map/here")));
    }

    @Test
    void missingMapMeansListScreenWithoutWarning() {
        var config = config(Map.of());

        assertEquals(Optional.empty(), config.taxiMap());
        assertEquals(List.of(), mapWarnings(config));
    }

    @Test
    void anyMistakeTurnsTheWholeMapOff() {
        // 목적: 일부만 읽은 약도로 갈 수 없는 목적지가 생기는 것을 막는다.
        var broken = new HashMap<String, Object>();
        broken.put("island", "");
        broken.put("overview", Map.of("image", "", "view", List.of(-100, -100, 200, 400)));
        broken.put("bus", Map.of("image", "bus", "view", List.of(200, -100, -100, 400)));
        broken.put("zones", List.of(zone("west", List.of(-100, -100, 60, 400), List.of(-100, -100, 132, 60)),
                zone("east", List.of(50, -100, 200, 400), List.of(0, -100, 232, 60))));
        broken.forEach((key, value) -> {
            var map = map();
            map.put(key, value);
            var config = config(map);
            assertEquals(Optional.empty(), config.taxiMap(), key);
            assertTrue(mapWarnings(config).size() >= 2, key + ": " + config.warnings());
        });
    }

    @Test
    void marksAreNumberedLikeTheListAndBusStopsByRouteOrder() {
        var plan = plan(config(map()));

        assertEquals(Optional.empty(), plan.problem());
        assertEquals(List.of("1"), plan.marks(Tab.STAND).stream().map(TaxiMapPlan.Mark::text).toList());
        var bus = new HashMap<String, String>();
        plan.marks(Tab.BUS).forEach(mark -> bus.put(mark.station().id(), mark.text() + " " + mark.image()));
        assertEquals("2 marker_1", bus.get("bus_b"), "노선 하나: 노선 안 순서와 노선 표식");
        assertEquals("2 marker_2", bus.get("bus_d"));
        assertEquals("시 taxi_map/marker_bus_hall", bus.get("bus_a"), "두 노선이 함께 서는 곳");
        assertEquals("역 taxi_map/marker_rail", bus.get("train_city"));
    }

    @Test
    void destinationMissingFromTheMapIsAProblem() {
        // 목적: 지도에 나오지 않는 목적지가 조용히 사라지는 것을 막는다.
        var noRoute = map();
        noRoute.put("route-markers", Map.of("r1", "marker_1"));
        assertTrue(plan(config(noRoute)).problem().orElseThrow().contains("bus_d"));

        var outsideBus = map();
        outsideBus.put("bus", Map.of("image", "bus", "view", List.of(-100, -100, 200, 200)));
        assertTrue(plan(config(outsideBus)).problem().orElseThrow().contains("train_city"));

        var noZone = map();
        noZone.put("zones", List.of(zone("west", List.of(-100, -100, 50, 400), List.of(-100, -100, 132, 60))));
        assertTrue(plan(config(noZone)).problem().orElseThrow().contains("stand_b"));
    }

    @Test
    void markIsCenteredOnItsPositionAndMovesOffOthers() {
        // 1px = 1블록인 지도: (40, 0)은 지도 칸 왼쪽 위에서 (140, 100)
        var view = new TaxiMap.Area(-100, -100, 132, 60);
        var marks = new ArrayList<TaxiMapPlan.Mark>();
        for (int i = 0; i < 3; i++) {
            marks.add(new TaxiMapPlan.Mark(i, TransitTestNetwork.stop("s" + i, "world", 40), Tab.BUS, "m", "1"));
        }
        marks.add(new TaxiMapPlan.Mark(3, TransitTestNetwork.stop("edge", "world", -100), Tab.BUS, "m", "1"));

        var boxes = TaxiMapPlan.place(marks, view, FRAME).stream().map(TaxiMapPlan.Placed::box).toList();

        assertEquals(new Box(8 + 140 - 6, 47 + 100 - 5, 13, 11), boxes.getFirst());
        for (int i = 0; i < boxes.size(); i++) {
            for (int j = 0; j < i; j++) {
                assertTrue(!boxes.get(i).overlaps(boxes.get(j)), boxes.toString());
            }
        }
        assertEquals(8, boxes.getLast().x(), "지도 칸 밖으로 나가지 않는다");
    }

    /** 대학교처럼 건물이 많은 구역: 스무 곳이 거의 같은 자리에 몰려도 서로 가리지 않는다. */
    @Test
    void twentyCrowdedMarksDoNotCoverEachOther() {
        var view = new TaxiMap.Area(-100, -100, 132, 60);
        var marks = new ArrayList<TaxiMapPlan.Mark>();
        for (int i = 0; i < 20; i++) {
            marks.add(new TaxiMapPlan.Mark(i, TransitTestNetwork.stop("s" + i, "world", 40 + i % 7), Tab.BUILDING, "m", "1"));
        }

        var boxes = TaxiMapPlan.place(marks, view, FRAME).stream().map(TaxiMapPlan.Placed::box).toList();

        for (int i = 0; i < boxes.size(); i++) {
            for (int j = 0; j < i; j++) {
                assertTrue(!boxes.get(i).overlaps(boxes.get(j)), boxes.toString());
            }
        }
    }
}
