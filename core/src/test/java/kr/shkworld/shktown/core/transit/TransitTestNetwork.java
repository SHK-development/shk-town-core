package kr.shkworld.shktown.core.transit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import kr.shkworld.shktown.core.location.LocationRegistry;

/** 플레이어 이용 흐름 시험용 임시 배치 (실제 서버 좌표가 아니다). */
final class TransitTestNetwork {
    private TransitTestNetwork() {
    }

    static Map<String, Object> point(String world, double x, double y, double z) {
        return Map.of("world", world, "x", x, "y", y, "z", z);
    }

    static final LocationRegistry REGISTRY = LocationRegistry.parse(Map.of(), Map.of(
            "stand_a", point("world", 0, 64, 0),
            "stand_b", point("world", 100, 64, 0),
            "stand_far", point("world_country", 0, 64, 0),
            "bus_a", point("world", 10, 64, 0),
            "bus_b", point("world", 40, 64, 0),
            "bus_c", point("world", 70, 64, 0),
            "bus_d", point("world", 90, 64, 0),
            "train_city", point("world", 0, 64, 300),
            "train_farm", point("world_country", 50, 64, 0)),
            Map.of(), w -> w.startsWith("world"));

    static Map<String, Object> root(Map<String, Object> extra) {
        var root = new LinkedHashMap<String, Object>();
        root.put("bus", Map.of("fare", 300, "routes", List.of(
                Map.of("id", "r1", "stops", List.of("bus_a", "bus_b", "bus_c")),
                Map.of("id", "r2", "stops", List.of("bus_c", "bus_d", "bus_a")))));
        root.put("train", Map.of("fare", 500, "stations", List.of("train_city", "train_farm")));
        root.put("taxi", Map.of("stands", List.of("stand_a", "stand_b", "stand_far")));
        root.putAll(extra);
        return root;
    }

    static TransitConfig config(Map<String, Object> extra) {
        return TransitConfig.parse(root(extra), REGISTRY);
    }

    static Station nav(String id, String world, double x, double y, double z) {
        return new Station(id, TransitMode.TAXI, id, world, x, y, z, 0, 0, java.util.Optional.empty());
    }
}
