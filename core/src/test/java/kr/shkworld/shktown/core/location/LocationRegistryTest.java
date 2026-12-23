package kr.shkworld.shktown.core.location;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class LocationRegistryTest {
    private static final Map<String, String> WORLDS = Map.of("city", "world");

    private static Map<String, Object> point(Object world, Object x) {
        return Map.of("world", world, "x", x, "y", 64, "z", -3.5);
    }

    private static Map<String, Object> zone(String kind, Object world, Object min) {
        var map = new LinkedHashMap<String, Object>();
        map.put("kind", kind);
        map.put("world", world);
        map.put("min", min);
        map.put("max", List.of(10, 70, 20));
        return map;
    }

    private static LocationRegistry parse(Map<?, ?> points, Map<?, ?> zones) {
        return LocationRegistry.parse(WORLDS, points, zones, "world"::equals);
    }

    @Test
    void logicalWorldIsResolvedAndRealNameIsAcceptedToo() {
        var registry = parse(Map.of("a", point("city", 12.5), "b", point("world", "7")), Map.of());

        assertEquals(List.of(), registry.warnings());
        assertEquals("world", registry.point("a").orElseThrow().world(), "논리 이름 city → 실제 world");
        assertEquals(12.5, registry.point("a").orElseThrow().x());
        assertEquals(7.0, registry.point("b").orElseThrow().x(), "worlds에 없으면 실제 월드 이름으로 받고 숫자 문자열도 받는다");
        assertEquals("city", registry.logicalWorld("world"));
        assertEquals("nether", registry.logicalWorld("nether"));
        assertEquals("world", registry.realWorld("city"));
        assertEquals("nether", registry.realWorld("nether"), "worlds에 없으면 실제 이름 그대로");
    }

    @Test
    void 번호를_붙인_같은_시설의_지점을_번호_순서로_찾는다() {
        var points = new LinkedHashMap<String, Object>();
        for (var id : List.of("bench_10", "bench_2", "bench", "bench_1", "bench_02", "bench_old", "bench_2_spawn", "shop_1", "shop_3")) {
            points.put(id, point("city", 1));
        }
        var registry = parse(points, Map.of());

        assertEquals(List.of("bench_2", "bench_10"), registry.numbered("bench"));
        assertEquals(List.of("shop_3"), registry.numbered("shop_1"), "_1로 끝나면 떼고 찾는다");
        assertEquals(List.of(), registry.numbered("nope"));
    }

    @Test
    void unsplitIslandsShareOneWorldByCoordinates() {
        var worlds = new java.util.LinkedHashMap<String, String>();
        worlds.put("island1", "other");
        worlds.put("island2", "other");
        worlds.put("city", "other");
        var registry = LocationRegistry.parse(worlds, Map.of("plaza", point("island1", 1), "mine", point("island2", 900)), Map.of(), "other"::equals);
        assertEquals(List.of(), registry.warnings());
        assertEquals("other", registry.point("mine").orElseThrow().world(), "섬을 나누기 전에는 1섬·2섬이 한 월드, 좌표로 구분");
        assertEquals(List.of("island1", "island2", "city"), registry.logicalWorlds("other"));
        assertEquals(List.of(), registry.logicalWorlds("nether"));
    }

    @Test
    void pointOptionalFieldsDefaultAndAreParsed() {
        var full = new LinkedHashMap<String, Object>(point("city", 1));
        full.put("yaw", 90);
        full.put("pitch", "-10.5");
        full.put("npc", 17);
        full.put("note", "은행 창구");
        var registry = parse(Map.of("bank", full, "plain", point("city", 2)), Map.of());

        var bank = registry.point("BANK").orElseThrow();
        assertEquals(90f, bank.yaw());
        assertEquals(-10.5f, bank.pitch());
        assertEquals(17, bank.npc().getAsInt());
        assertEquals("은행 창구", bank.note());
        var plain = registry.point("plain").orElseThrow();
        assertEquals(0f, plain.yaw());
        assertTrue(plain.npc().isEmpty());
        assertEquals("", plain.note());
    }

    @Test
    void badPointsAreSkippedWithWarningsAndOthersLoad() {
        var points = new LinkedHashMap<String, Object>();
        points.put("good", point("city", 1));
        points.put("Bad_Case", point("city", 1));
        points.put("한글", point("city", 1));
        points.put("no_world", point("mars", 1));
        points.put("nan_x", point("city", "abc"));
        points.put("inf_x", point("city", "Infinity"));
        points.put("missing_z", Map.of("world", "city", "x", 1, "y", 2));
        points.put("bad_yaw", new LinkedHashMap<>(point("city", 1)) {{ put("yaw", "left"); }});
        points.put("bad_npc", new LinkedHashMap<>(point("city", 1)) {{ put("npc", 1.5); }});
        points.put("empty", null);
        var registry = parse(points, Map.of());

        assertEquals(List.of("good"), registry.points().stream().map(Point::id).toList());
        assertEquals(9, registry.warnings().size(), registry.warnings().toString());
        assertTrue(registry.warnings().stream().anyMatch(w -> w.contains("no_world") && w.contains("mars")));
    }

    @Test
    void zonesAreNormalizedAndBadOnesSkipped() {
        var zones = new LinkedHashMap<String, Object>();
        zones.put("lake", zone("fishing", "city", List.of(30, 60, 40)));
        zones.put("no_kind", zone("", "city", List.of(0, 0, 0)));
        zones.put("upper_kind", zone("Fishing", "city", List.of(0, 0, 0)));
        zones.put("bad_min", zone("mining", "city", List.of(0, 0)));
        zones.put("frac_min", zone("mining", "city", List.of(0.5, 0, 0)));
        zones.put("bad_world", zone("mining", "mars", List.of(0, 0, 0)));
        var registry = parse(Map.of(), zones);

        var lake = registry.zone("lake").orElseThrow();
        assertEquals("fishing", lake.kind());
        assertEquals(10, lake.minX(), "순서 무관하게 min ≤ max로 정규화");
        assertEquals(30, lake.maxX());
        assertEquals(60, lake.minY());
        assertEquals(70, lake.maxY());
        assertTrue(lake.contains("world", 20, 65, 30));
        assertFalse(lake.contains("world", 31, 65, 30));
        assertFalse(lake.contains("other", 20, 65, 30));
        assertEquals(1, registry.zones().size());
        assertEquals(List.of(lake), registry.zones("fishing"));
        assertEquals(List.of(), registry.zones("mining"));
        assertEquals(5, registry.warnings().size(), registry.warnings().toString());
    }

    @Test
    void idsAreSharedBetweenPointsAndZones() {
        var registry = parse(Map.of("shared", point("city", 1)),
                Map.of("shared", zone("fishing", "city", List.of(0, 0, 0))));

        assertTrue(registry.point("shared").isPresent());
        assertTrue(registry.zone("shared").isEmpty(), "먼저 읽은 지점이 이긴다");
        assertEquals(1, registry.warnings().size());
        assertTrue(registry.warnings().get(0).contains("중복"));
    }

    @Test
    void refProblemExplainsMissingAndWrongKind() {
        var registry = parse(Map.of("p", point("city", 1)), Map.of("z", zone("fishing", "city", List.of(0, 0, 0))));

        assertTrue(registry.refProblem("z", true).contains("구역"));
        assertTrue(registry.refProblem("p", false).contains("지점"));
        assertTrue(registry.refProblem("nope", true).contains("없습니다"));
    }

    @Test
    void emptyRegistryHasNothing() {
        var registry = LocationRegistry.empty();

        assertTrue(registry.point("x").isEmpty());
        assertTrue(registry.zone("x").isEmpty());
        assertTrue(registry.warnings().isEmpty());
    }

    @Test
    void npcMismatchIsReportedReadOnly() {
        var points = new LinkedHashMap<String, Object>();
        points.put("near", new LinkedHashMap<>(point("city", 0)) {{ put("npc", 1); }});
        points.put("far", new LinkedHashMap<>(point("city", 0)) {{ put("npc", 2); }});
        points.put("other_world", new LinkedHashMap<>(point("city", 0)) {{ put("npc", 3); }});
        points.put("missing", new LinkedHashMap<>(point("city", 0)) {{ put("npc", 4); }});
        points.put("no_npc", point("city", 0));
        var registry = parse(points, Map.of());
        NpcLookup lookup = id -> switch (id) {
            case 1 -> Optional.of(new NpcLookup.Position("world", 1.5, 64, -3.5));
            case 2 -> Optional.of(new NpcLookup.Position("world", 10, 64, -3.5));
            case 3 -> Optional.of(new NpcLookup.Position("world_nether", 0, 64, -3.5));
            default -> Optional.empty();
        };

        var warnings = registry.npcWarnings(lookup);

        assertEquals(3, warnings.size(), warnings.toString());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("far") && w.contains("10.0블록")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("other_world") && w.contains("다른 월드")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("missing")));
        assertEquals(0, registry.point("far").orElseThrow().x(), "점검은 지점을 바꾸지 않는다");
    }
}
