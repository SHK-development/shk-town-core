package kr.shkworld.shktown.core.transit;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.location.Point;

/** {@code transit.yml}의 {@code taxi} (승차장·건물·약도는 {@link TransitConfig}와 {@link TaxiMapParser}가 읽는다). */
final class TaxiRulesParser {
    static final int MAX_CELLS = 100;
    private static final int MAX_WAIT_SECONDS = 60;
    private static final int MAX_BASE_SECONDS = 600;
    private static final int MAX_BLOCKS_PER_SECOND = 10_000;
    private static final String RATES = "taxi.provisional.";
    private static final String VIP = "taxi.vip.";

    private TaxiRulesParser() {
    }

    static TaxiRules parse(Map<?, ?> taxi, LocationRegistry registry, List<String> warnings) {
        var d = TaxiRules.DEFAULT;
        var island = TransitConfig.text(taxi.get("island"));
        var rates = rates(taxi, warnings);
        var ride = TransitConfig.section(taxi, "ride", warnings);
        var scene = TaxiSceneParser.parse(taxi, island, registry, warnings);
        var normal = plan(rates, taxi, "taxi.", ride, "taxi.ride.", d.normal(),
                scene.map(TaxiScene::normal).orElseGet(() -> cells(taxi, "taxi", island, registry, warnings)), warnings);
        var vipSection = TransitConfig.section(taxi, "vip", warnings);
        var fallback = TaxiRules.vipRates(rates);
        var vipRates = new TaxiRates(money(vipSection, VIP, "base-fare", fallback.baseFare(), warnings),
                nonNegative(vipSection, VIP, "per-block", fallback.perBlock(), warnings), fallback.interIslandDistance(),
                fallback.crossWorldSurchargePercent(), fallback.minFare(), fallback.maxFare());
        var vip = plan(vipRates, vipSection, VIP, vipSection, VIP, d.vip(),
                scene.map(TaxiScene::vip).orElseGet(() -> cells(vipSection, "taxi.vip", island, registry, warnings)), warnings);
        var call = TransitConfig.section(taxi, "call", warnings);
        return new TaxiRules(normal, vip,
                TransitConfig.whole(call, "wait-seconds", "taxi.call.", d.waitSeconds(), 0, MAX_WAIT_SECONDS, warnings),
                TransitConfig.size(call, "stand-radius", "taxi.call", d.standRadius(), 1, 32, warnings),
                road(vipSection, warnings), island, Boolean.TRUE.equals(taxi.get("inter-island")), categories(taxi, warnings),
                scene);
    }

    private static TaxiPlan plan(TaxiRates rates, Map<?, ?> section, String prefix, Map<?, ?> ride, String ridePrefix, TaxiPlan d,
                                 List<Station> cells, List<String> warnings) {
        return new TaxiPlan(rates,
                TransitConfig.whole(section, "cooldown-seconds", prefix, d.cooldownSeconds(), 0, TransitConfig.MAX_COOLDOWN_SECONDS, warnings),
                TransitConfig.whole(ride, "base-seconds", ridePrefix, d.baseSeconds(), 0, MAX_BASE_SECONDS, warnings),
                TransitConfig.whole(ride, "blocks-per-second", ridePrefix, d.blocksPerSecond(), 1, MAX_BLOCKS_PER_SECOND, warnings), cells);
    }

    private static TaxiRates rates(Map<?, ?> taxi, List<String> warnings) {
        var section = TransitConfig.section(taxi, "provisional", warnings);
        var d = TaxiRates.NORMAL;
        if (section.containsKey("cross-world-fare")) {
            warnings.add("taxi.provisional.cross-world-fare: 더 이상 쓰지 않습니다 (섬 간 택시는 taxi.inter-island로 켜고 거리 비례 + 할증으로 계산). "
                    + "무시하고 inter-island-distance·cross-world-surcharge-percent를 씁니다");
        }
        var min = money(section, RATES, "min-fare", d.minFare(), warnings);
        var max = money(section, RATES, "max-fare", d.maxFare(), warnings);
        if (min > max) {
            warnings.add("taxi.provisional: min-fare가 max-fare보다 큽니다 (" + min + " > " + max + "), 기본값 사용");
            min = d.minFare();
            max = d.maxFare();
        }
        return new TaxiRates(money(section, RATES, "base-fare", d.baseFare(), warnings),
                nonNegative(section, RATES, "per-block", d.perBlock(), warnings),
                money(section, RATES, "inter-island-distance", d.interIslandDistance(), warnings),
                nonNegative(section, RATES, "cross-world-surcharge-percent", d.crossWorldSurchargePercent(), warnings), min, max);
    }

    /** 내부 칸: {@code cells: {first, second, next-row, count, per-row}}. 앞의 셋은 지점 ID이고 나머지 칸은 간격으로 계산한다. */
    private static List<Station> cells(Map<?, ?> parent, String where, String island, LocationRegistry registry, List<String> warnings) {
        var section = TransitConfig.section(parent, "cells", warnings);
        if (section.isEmpty()) {
            return List.of();
        }
        var missing = new ArrayList<String>();
        var first = cell(section, "first", island, registry, missing);
        var second = cell(section, "second", island, registry, missing);
        var nextRow = cell(section, "next-row", island, registry, missing);
        int count = TransitConfig.whole(section, "count", where + ".cells.", 20, 1, MAX_CELLS, warnings);
        int perRow = TransitConfig.whole(section, "per-row", where + ".cells.", 10, 1, MAX_CELLS, warnings);
        var cells = first.map(station -> TaxiCells.of(station, second, nextRow, count, perRow)).orElse(List.of());
        if (cells.size() < count) {
            warnings.add(where + ".cells: 내부 " + count + "칸 중 " + cells.size() + "칸만 씁니다" + TransitConfig.unregistered(missing));
        }
        return cells;
    }

    private static Optional<Station> cell(Map<?, ?> section, String key, String island, LocationRegistry registry, List<String> missing) {
        var ref = TransitConfig.text(section.get(key));
        if (ref.isEmpty()) {
            return Optional.empty();
        }
        var point = registry.point(ref);
        if (point.isEmpty()) {
            missing.add(ref);
        }
        return point.map(p -> inside(p, island));
    }

    static Station inside(Point p, String island) {
        return new Station(TransitNetwork.key(p.id()), TransitMode.TAXI, "택시 안", island, p.world(), p.x(), p.y(), p.z(), p.yaw(),
                p.pitch(), Optional.empty());
    }

    private static TaxiRules.Road road(Map<?, ?> vip, List<String> warnings) {
        var d = TaxiRules.Road.DEFAULT;
        var blocks = new LinkedHashSet<String>();
        for (var item : TransitConfig.list(vip, "roads", "taxi.vip.roads", warnings)) {
            var id = TransitNetwork.key(TransitConfig.text(item));
            if (id.matches("[a-z0-9_.-]+(:[a-z0-9_./-]+)?")) {
                blocks.add(id.contains(":") ? id : "minecraft:" + id);
            } else {
                warnings.add("taxi.vip.roads: 블록 ID가 아닙니다 (" + item + "), 건너뜁니다");
            }
        }
        return new TaxiRules.Road(blocks, TransitConfig.size(vip, "road-range", "taxi.vip", d.range(), 0, 8, warnings),
                TransitConfig.whole(vip, "road-height", VIP, d.height(), 0, 8, warnings));
    }

    private static Set<String> categories(Map<?, ?> taxi, List<String> warnings) {
        var d = TaxiRules.DEFAULT.categories();
        var value = taxi.get("destination-categories");
        if (value == null) {
            return d;
        }
        if (!(value instanceof List<?> list)) {
            warnings.add("taxi.destination-categories: 목록이어야 합니다, 기본 목록 사용");
            return d;
        }
        var result = new LinkedHashSet<String>();
        for (var item : list) {
            TransitMode.of(TransitConfig.text(item)).ifPresentOrElse(mode -> result.add(mode.key()), () -> warnings.add(
                    "taxi.destination-categories: building, taxi, bus, train만 쓸 수 있습니다. " + item + " (건너뜀)"));
        }
        return result;
    }

    private static long money(Map<?, ?> section, String prefix, String key, long fallback, List<String> warnings) {
        var value = section.get(key);
        if (value == null) {
            return fallback;
        }
        var parsed = TransitConfig.wholeNumber(value);
        if (parsed == null || parsed < 0) {
            warnings.add(prefix + key + ": 0 이상의 정수여야 합니다 (" + value + "), 기본값 " + fallback + " 사용");
            return fallback;
        }
        return parsed;
    }

    /** 0 이상의 소수. 없으면 기본값, 올바르지 않으면 경고하고 기본값. */
    private static BigDecimal nonNegative(Map<?, ?> section, String prefix, String key, BigDecimal fallback, List<String> warnings) {
        var raw = section.get(key);
        if (raw == null) {
            return fallback;
        }
        try {
            var parsed = new BigDecimal(String.valueOf(raw).trim());
            if (parsed.signum() < 0) {
                throw new NumberFormatException("음수");
            }
            return parsed;
        } catch (NumberFormatException e) {
            warnings.add(prefix + key + ": 0 이상의 숫자여야 합니다 (" + raw + "), 기본값 " + fallback.toPlainString() + " 사용");
            return fallback;
        }
    }
}
