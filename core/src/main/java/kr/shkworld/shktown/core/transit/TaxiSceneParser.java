package kr.shkworld.shktown.core.transit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import kr.shkworld.shktown.core.location.LocationRegistry;

/** {@code transit.yml}의 {@code taxi.scene}. */
final class TaxiSceneParser {
    private static final String WHERE = "taxi.scene";
    private static final String PREFIX = WHERE + ".";
    private static final int DAY_TICKS = 24_000;

    private TaxiSceneParser() {
    }

    /** 연출을 껐거나 첫 칸의 지점이 등록되지 않았으면 비어 있다. 그때는 지은 칸({@code taxi.cells})을 쓴다. */
    static Optional<TaxiScene> parse(Map<?, ?> taxi, String island, LocationRegistry registry, List<String> warnings) {
        var scene = TransitConfig.section(taxi, "scene", warnings);
        if (!Boolean.TRUE.equals(scene.get("enabled"))) {
            return Optional.empty();
        }
        var cells = TransitConfig.section(scene, "cells", warnings);
        var ref = TransitConfig.text(cells.get("first"));
        var point = registry.point(ref);
        if (point.isEmpty()) {
            warnings.add(WHERE + ": 뒷좌석 연출을 둘 자리가 없어 지은 칸을 씁니다" + TransitConfig.unregistered(List.of(ref)));
            return Optional.empty();
        }
        var first = TaxiRulesParser.inside(point.get(), island);
        int count = TransitConfig.whole(cells, "count", PREFIX + "cells.", 20, 1, TaxiRulesParser.MAX_CELLS, warnings);
        int perRow = TransitConfig.whole(cells, "per-row", PREFIX + "cells.", 10, 1, TaxiRulesParser.MAX_CELLS, warnings);
        int spacing = TransitConfig.whole(cells, "spacing", PREFIX + "cells.", 160, 64, 1024, warnings);
        var all = TaxiCells.grid(first, spacing, count * 2 + 1, perRow);
        var street = TransitConfig.section(scene, "street", warnings);
        var eye = TransitConfig.section(scene, "eye", warnings);
        var fade = TransitConfig.section(scene, "fade", warnings);
        var night = TransitConfig.section(scene, "night", warnings);
        return Optional.of(new TaxiScene(all.subList(0, count), all.subList(count, count * 2), all.getLast(),
                TransitConfig.size(scene, "speed", WHERE, 15, 0.1, 100, warnings),
                (float) TransitConfig.size(scene, "turn", WHERE, 180, -360, 360, warnings),
                TransitConfig.whole(scene, "brightness", PREFIX, 15, 0, 15, warnings),
                new TaxiScene.Eye(TransitConfig.size(eye, "right", PREFIX + "eye", 0.6, -8, 8, warnings),
                        TransitConfig.size(eye, "up", PREFIX + "eye", 1.55, -8, 8, warnings),
                        TransitConfig.size(eye, "forward", PREFIX + "eye", -0.02, -8, 8, warnings)),
                part(scene, "cabin", new TaxiScene.Part("shktown:taxi_cabin", 1.2, 1.17, 2.25f), warnings),
                part(scene, "sky", new TaxiScene.Part("shktown:taxi_sky", 17.5, 16, 52), warnings),
                new TaxiScene.Street(part(scene, "street", new TaxiScene.Part("shktown:taxi_street", 0, 11.25, 32), warnings),
                        TransitConfig.size(street, "length", PREFIX + "street", 96, 1, 256, warnings),
                        TransitConfig.whole(street, "count", PREFIX + "street.", 3, 2, 16, warnings)),
                traffic(scene, warnings),
                new TaxiScene.Fade((int) Math.round(TransitConfig.size(fade, "seconds", PREFIX + "fade", 1, 0, 5, warnings) * 20),
                        TransitConfig.text(fade.get("text"))),
                new TaxiScene.Night(night.containsKey("suffix") ? TransitConfig.text(night.get("suffix")) : "_night",
                        TransitConfig.whole(night, "from", PREFIX + "night.", 13_000, 0, DAY_TICKS, warnings),
                        TransitConfig.whole(night, "to", PREFIX + "night.", 23_000, 0, DAY_TICKS, warnings))));
    }

    /** 옆 차로의 차. 없거나 비어 있으면 차 없이 달린다. */
    private static List<TaxiScene.Traffic> traffic(Map<?, ?> scene, List<String> warnings) {
        var cars = new ArrayList<TaxiScene.Traffic>();
        if (scene.get("traffic") instanceof List<?> list) {
            for (var entry : list) {
                var where = PREFIX + "traffic[" + cars.size() + "]";
                var item = entry instanceof Map<?, ?> car ? TransitConfig.text(car.get("item")) : "";
                if (item.isEmpty()) {
                    warnings.add(where + ": item이 없는 항목은 빼고 보여 줍니다");
                    continue;
                }
                cars.add(new TaxiScene.Traffic(item, TransitConfig.size((Map<?, ?>) entry, "speed", where, 15, 0.1, 100, warnings)));
            }
        }
        return cars;
    }

    private static TaxiScene.Part part(Map<?, ?> scene, String key, TaxiScene.Part d, List<String> warnings) {
        var part = TransitConfig.section(scene, key, warnings);
        var where = PREFIX + key;
        var item = TransitConfig.text(part.get("item"));
        return new TaxiScene.Part(item.isEmpty() ? d.item() : item, TransitConfig.size(part, "forward", where, d.forward(), -128, 128, warnings),
                TransitConfig.size(part, "up", where, d.up(), -128, 128, warnings),
                (float) TransitConfig.size(part, "scale", where, d.scale(), 0.01, 256, warnings));
    }
}
