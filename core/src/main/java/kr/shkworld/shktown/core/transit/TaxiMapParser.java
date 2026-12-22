package kr.shkworld.shktown.core.transit;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 약도 설정 파일을 읽는다. 일부만 읽은 약도는 갈 수 없는 곳을 만들므로, 하나라도 잘못되면 경고하고 약도 전체를 쓰지 않는다.
 */
final class TaxiMapParser {
    private static final String WHERE = "taxi.map";

    private final List<String> warnings;
    private boolean broken;

    private TaxiMapParser(List<String> warnings) {
        this.warnings = warnings;
    }

    /** @param map 비어 있으면 약도를 쓰지 않는 설정이다 (경고 없음) */
    static Optional<TaxiMap> parse(Map<?, ?> map, List<String> warnings) {
        return map.isEmpty() ? Optional.empty() : new TaxiMapParser(warnings).read(map);
    }

    private Optional<TaxiMap> read(Map<?, ?> map) {
        var island = TransitConfig.text(map.get("island"));
        if (island.isEmpty()) {
            fail(WHERE + ".island: 약도가 그린 섬이 없습니다");
        }
        var overview = sheet(map.get("overview"), WHERE + ".overview");
        var bus = sheet(map.get("bus"), WHERE + ".bus");
        var zones = zones(map.get("zones"));
        var d = TaxiMap.Markers.DEFAULT;
        var names = section(map.get("markers"), WHERE + ".markers");
        var markers = new TaxiMap.Markers(name(names, "building", d.building()), name(names, "stand", d.stand()),
                name(names, "hub", d.hub()), name(names, "rail", d.rail()), name(names, "off", d.off()), name(names, "here", d.here()));
        var routes = new LinkedHashMap<String, String>();
        section(map.get("route-markers"), WHERE + ".route-markers").forEach((route, image) ->
                routes.put(TransitConfig.text(route), TransitConfig.text(image)));
        if (broken) {
            warnings.add(WHERE + ": 약도 설정이 올바르지 않아 택시 목적지를 목록 화면으로 보여 줍니다");
            return Optional.empty();
        }
        return Optional.of(new TaxiMap(island, overview, bus, TransitConfig.text(map.get("bus-legend")), zones, markers, routes));
    }

    private List<TaxiMap.Zone> zones(Object value) {
        if (!(value instanceof List<?> entries) || entries.isEmpty() || entries.size() > TaxiMap.MAX_ZONES) {
            fail(WHERE + ".zones: 구역을 1~" + TaxiMap.MAX_ZONES + "개 적어야 합니다");
            return List.of();
        }
        var zones = new ArrayList<TaxiMap.Zone>();
        var keys = new HashSet<String>();
        for (int i = 0; i < entries.size(); i++) {
            var where = WHERE + ".zones[" + i + "]";
            var entry = section(entries.get(i), where);
            var key = TransitConfig.text(entry.get("key"));
            var name = TransitConfig.text(entry.get("name"));
            if (key.isEmpty() || name.isEmpty() || !keys.add(key)) {
                fail(where + ": key와 name이 있어야 하고 key는 겹칠 수 없습니다");
            }
            var range = area(entry.get("range"), where + ".range");
            for (var other : zones) {
                if (range.overlaps(other.range())) {
                    fail(where + ".range: " + other.name() + " 구역과 범위가 겹칩니다");
                }
            }
            zones.add(new TaxiMap.Zone(key, name, range, sheet(entry, where)));
        }
        return zones;
    }

    private TaxiMap.Sheet sheet(Object value, String where) {
        var sheet = section(value, where);
        var image = TransitConfig.text(sheet.get("image"));
        if (image.isEmpty()) {
            fail(where + ".image: 그림 이름이 없습니다");
        }
        return new TaxiMap.Sheet(image, area(sheet.get("view"), where + ".view"));
    }

    private TaxiMap.Area area(Object value, String where) {
        if (value instanceof List<?> list && list.size() == 4) {
            var n = list.stream().map(TransitConfig::decimal).filter(Objects::nonNull).toList();
            if (n.size() == 4 && n.get(0) < n.get(2) && n.get(1) < n.get(3)) {
                return new TaxiMap.Area(n.get(0), n.get(1), n.get(2), n.get(3));
            }
        }
        fail(where + ": [서쪽 x, 북쪽 z, 동쪽 x, 남쪽 z] 순서의 숫자 4개여야 합니다 (" + value + ")");
        return new TaxiMap.Area(0, 0, 0, 0);
    }

    private Map<?, ?> section(Object value, String where) {
        if (value instanceof Map<?, ?> map) {
            return map;
        }
        if (value != null) {
            fail(where + ": 섹션 형식이 아닙니다");
        }
        return Map.of();
    }

    private static String name(Map<?, ?> section, String key, String fallback) {
        var name = TransitConfig.text(section.get(key));
        return name.isEmpty() ? fallback : name;
    }

    private void fail(String warning) {
        warnings.add(warning);
        broken = true;
    }
}
