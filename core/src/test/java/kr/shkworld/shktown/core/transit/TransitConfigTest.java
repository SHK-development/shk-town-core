package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import kr.shkworld.shktown.core.location.LocationRegistry;
import org.junit.jupiter.api.Test;

class TransitConfigTest {
    private static Map<String, Object> point(double x) {
        return Map.of("world", "world", "x", x, "y", 64, "z", 0);
    }

    private static final LocationRegistry REGISTRY = LocationRegistry.parse(Map.of(),
            Map.of("plaza", point(1), "hall", point(2), "farm", point(3), "bank", point(4), "station_city", point(5)),
            Map.of("zone-a", Map.of("kind", "fishing", "world", "world", "min", List.of(0, 0, 0), "max", List.of(1, 1, 1))),
            "world"::equals);

    private static Map<String, Object> root(Object bus, Object train, Object taxi) {
        var root = new LinkedHashMap<String, Object>();
        root.put("bus", bus);
        root.put("train", train);
        root.put("taxi", taxi);
        return root;
    }

    private static Map<String, Object> busWith(Object routes) {
        return Map.of("fare", 300, "routes", routes);
    }

    @Test
    void confirmedFaresAndEmptyNetworkAreAllowed() {
        var config = TransitConfig.parse(root(busWith(List.of()), Map.of("fare", 500, "stations", List.of()), Map.of()), REGISTRY);

        assertEquals(List.of(), config.warnings());
        assertEquals(Optional.of(300L), config.fare(TransitMode.BUS));
        assertEquals(Optional.empty(), config.fare(TransitMode.TRAIN), "기차는 표로 탄다 (TrainLine)");
        assertEquals(List.of(), config.network().routes(), "노선·역이 없어도 정상 (맵 확정 전)");
        assertEquals(List.of(), config.network().stations(TransitMode.TRAIN));
    }

    @Test
    void taxiFareIsNeverAvailableAndProvisionalValuesAreRead() {
        var taxi = Map.of("provisional", Map.of("base-fare", 700, "per-block", "1.5", "inter-island-distance", 800,
                "cross-world-surcharge-percent", "25.5", "min-fare", 600, "max-fare", 9000));
        var config = TransitConfig.parse(root(busWith(List.of()), Map.of("fare", 500), taxi), REGISTRY);

        assertEquals(Optional.empty(), config.fare(TransitMode.TAXI), "택시는 정액이 없고 거리로 계산한다 (TaxiFare)");
        assertEquals(700, config.taxi().normal().rates().baseFare());
        assertEquals("1.5", config.taxi().normal().rates().perBlock().toPlainString());
        assertEquals(9000, config.taxi().normal().rates().maxFare());
        assertEquals(800, config.taxi().normal().rates().interIslandDistance());
        assertEquals("25.5", config.taxi().normal().rates().crossWorldSurchargePercent().toPlainString());
        assertEquals(List.of(), config.warnings());
    }

    @Test
    void crossWorldValuesDefaultWhenTheKeysAreMissing() {
        var config = TransitConfig.parse(root(busWith(List.of()), Map.of("fare", 500), Map.of()), REGISTRY);

        assertEquals(500, config.taxi().normal().rates().interIslandDistance());
        assertEquals("50", config.taxi().normal().rates().crossWorldSurchargePercent().toPlainString());
        assertEquals(List.of(), config.warnings());
    }

    @Test
    void invalidCrossWorldValuesFallBackToDefaultsWithWarning() {
        var taxi = Map.of("provisional", Map.of("inter-island-distance", -1, "cross-world-surcharge-percent", "abc"));
        var config = TransitConfig.parse(root(busWith(List.of()), Map.of("fare", 500), taxi), REGISTRY);

        assertEquals(500, config.taxi().normal().rates().interIslandDistance());
        assertEquals("50", config.taxi().normal().rates().crossWorldSurchargePercent().toPlainString());
        assertEquals(2, config.warnings().size());
    }

    @Test
    void theOldFixedCrossWorldFareIsWarnedAboutAndIgnored() {
        var taxi = Map.of("provisional", Map.of("cross-world-fare", 6000));
        var config = TransitConfig.parse(root(busWith(List.of()), Map.of("fare", 500), taxi), REGISTRY);

        assertEquals(1, config.warnings().size());
        assertTrue(config.warnings().get(0).contains("cross-world-fare"));
        assertEquals(500, config.taxi().normal().rates().interIslandDistance(), "옛 고정 요금은 새 값에 영향을 주지 않는다");
        assertEquals("50", config.taxi().normal().rates().crossWorldSurchargePercent().toPlainString());
    }

    @Test
    void invalidTaxiValuesFallBackToProvisionalDefaultsWithWarning() {
        var taxi = Map.of("provisional", Map.of("base-fare", -5, "min-fare", 900, "max-fare", 100));
        var config = TransitConfig.parse(root(busWith(List.of()), Map.of("fare", 500), taxi), REGISTRY);

        assertEquals(4500, config.taxi().normal().rates().baseFare());
        assertEquals(0, config.taxi().normal().rates().minFare(), "min > max면 둘 다 기본값");
        assertEquals(100000, config.taxi().normal().rates().maxFare());
        assertEquals(2, config.warnings().size());
    }

    @Test
    void invalidFareDisablesThatModeInsteadOfChargingSomethingElse() {
        var config = TransitConfig.parse(root(Map.of("fare", "free", "routes", List.of()),
                Map.of(), Map.of()), REGISTRY);

        assertEquals(Optional.empty(), config.busFare());
        assertEquals(1, config.warnings().size());
    }

    @Test
    void busRouteDropsStopsOnAnotherIslandWithWarning() {
        // POL-104: 섬을 적지 않은 노선의 섬은 첫 정류장의 섬. bus_a·bus_b는 world, stand_far는 world_country
        var route = Map.of("id", "mixed", "mode", "teleport", "stops", List.of("bus_a", "stand_far", "bus_b"));
        var config = TransitConfig.parse(TransitTestNetwork.root(Map.of("bus", busWith(List.of(route)))), TransitTestNetwork.REGISTRY);

        assertEquals(List.of("bus_a", "bus_b"), config.network().routes().get(0).stops());
        assertEquals(1, config.warnings().size());
        assertTrue(config.warnings().get(0).contains("다른 섬") && config.warnings().get(0).contains("stand_far"));
        assertTrue(config.network().station(TransitMode.BUS, "stand_far").isEmpty(), "버스 정류장 목록에도 오르지 않는다");
    }

    @Test
    void busRouteWhoseOnlyOtherStopIsInAnotherWorldIsSkipped() {
        var route = Map.of("id", "bridge", "stops", List.of("bus_a", "train_farm"));
        var config = TransitConfig.parse(TransitTestNetwork.root(Map.of("bus", busWith(List.of(route)))), TransitTestNetwork.REGISTRY);

        assertEquals(List.of(), config.network().routes());
        assertEquals(2, config.warnings().size(), "다른 월드 정류장 경고와 정류장 부족 경고");
    }

    @Test
    void missingFareIsWarnedAndDisabled() {
        var config = TransitConfig.parse(root(Map.of("routes", List.of()), Map.of("fare", 500), Map.of()), REGISTRY);

        assertEquals(Optional.empty(), config.busFare());
        assertEquals(1, config.warnings().size());
    }

    @Test
    void busRouteStopsResolveRegistryPointsInOrderCaseInsensitively() {
        var route = Map.of("id", "line1", "mode", "teleport", "name", "1번", "stops", List.of("plaza", "Hall", Map.of("ref", "FARM", "name", "농장 앞")));
        var config = TransitConfig.parse(root(busWith(List.of(route)), Map.of("fare", 500), Map.of()), REGISTRY);

        assertEquals(List.of(), config.warnings());
        var parsed = config.network().routes().get(0);
        assertEquals(List.of("plaza", "hall", "farm"), parsed.stops());
        assertEquals("1번", parsed.name());
        assertEquals("농장 앞", config.network().station(TransitMode.BUS, "farm").orElseThrow().name());
        assertEquals("plaza", config.network().station(TransitMode.BUS, "Plaza").orElseThrow().name(), "이름이 없으면 지점 id");
        assertEquals(3.0, config.network().station(TransitMode.BUS, "farm").orElseThrow().x(), "좌표는 레지스트리 지점 그대로");
    }

    @Test
    void invalidRouteEntriesAreSkippedWithWarningsAndTheRestStillLoads() {
        var routes = List.of(
                Map.of("id", "ok", "stops", List.of("plaza", "hall")),
                Map.of("id", "ok", "stops", List.of("plaza", "hall")),          // 중복 id
                Map.of("id", "BAD ID", "stops", List.of("plaza", "hall")),      // id 형식
                Map.of("id", "ghost", "stops", List.of("plaza", "nowhere")),    // 없는 지점 -> 정류장 1개 -> 노선 제외
                Map.of("id", "zonal", "stops", List.of("plaza", "zone-a")),     // 구역은 지점이 아님
                Map.of("id", "dup", "stops", List.of("plaza", "hall", "plaza")), // 같은 노선 중복 정류장은 건너뜀
                Map.of("id", "nostops"));
        var config = TransitConfig.parse(root(busWith(routes), Map.of("fare", 500), Map.of()), REGISTRY);

        assertEquals(List.of("ok", "dup"), config.network().routes().stream().map(BusRoute::id).toList());
        assertEquals(List.of("plaza", "hall"), config.network().routes().get(1).stops());
        assertTrue(config.warnings().stream().anyMatch(w -> w.contains("중복 노선 id ok")));
        assertTrue(config.warnings().stream().anyMatch(w -> w.contains("nowhere")));
        assertTrue(config.warnings().stream().anyMatch(w -> w.contains("zone-a") && w.contains("구역")));
    }

    @Test
    void trainStationsKeepSideAndRejectUnknownSideOrMissingRef() {
        var stations = List.of(
                Map.of("ref", "Station_City", "name", "도시역", "side", "city"),
                Map.of("ref", "farm", "side", "countryside"),
                "bank",                                              // 문자열만: 쪽 표시 없음
                Map.of("ref", "hall", "side", "moon"),              // 모르는 쪽
                Map.of("name", "ref 없음"),
                Map.of("ref", "farm"));                             // 중복
        var config = TransitConfig.parse(root(busWith(List.of()), Map.of("fare", 500, "stations", stations), Map.of()), REGISTRY);

        var list = config.network().stations(TransitMode.TRAIN);
        assertEquals(List.of("station_city", "farm", "bank"), list.stream().map(Station::id).toList());
        assertEquals(Optional.of(Station.Side.CITY), list.get(0).side());
        assertEquals(Optional.of(Station.Side.COUNTRYSIDE), list.get(1).side());
        assertEquals(Optional.empty(), list.get(2).side());
        assertEquals(3, config.warnings().size());
    }

    @Test
    void sideOnNonTrainEntryIsRejected() {
        var taxi = Map.of("stands", List.of(Map.of("ref", "plaza", "side", "city"), Map.of("ref", "hall")));
        var config = TransitConfig.parse(root(busWith(List.of()), Map.of("fare", 500), taxi), REGISTRY);

        assertEquals(List.of("hall"), config.network().stations(TransitMode.TAXI).stream().map(Station::id).toList());
        assertEquals(1, config.warnings().size());
    }

    @Test
    void blockedStatesDefaultToTheProvisionalListAndAcceptAnExplicitList() {
        var defaults = TransitConfig.parse(root(busWith(List.of()), Map.of("fare", 500), Map.of()), REGISTRY);
        assertEquals(EnumSet.allOf(BlockedState.class), defaults.blocked());

        var explicit = new LinkedHashMap<>(root(busWith(List.of()), Map.of("fare", 500), Map.of()));
        explicit.put("blocked-states", List.of("fainted", "jail"));
        var config = TransitConfig.parse(explicit, REGISTRY);
        assertEquals(EnumSet.of(BlockedState.FAINTED), config.blocked());
        assertEquals(1, config.warnings().size(), "모르는 상태는 경고하고 건너뜀");

        explicit.put("blocked-states", List.of());
        assertEquals(EnumSet.noneOf(BlockedState.class), TransitConfig.parse(explicit, REGISTRY).blocked(), "빈 목록은 아무것도 막지 않음");
    }

    @Test
    void hubAndCombatTimeAreConfigurable() {
        var defaults = TransitConfig.parse(root(busWith(List.of()), Map.of("fare", 500), Map.of()), REGISTRY);
        assertEquals(new BusTrip.Hub("bus_cityhall", 2, 3), defaults.hub());
        assertEquals(10, defaults.combatSeconds());

        var bus = Map.of("fare", 300, "routes", List.of(), "hub", Map.of("stop", "Hall", "warn-visits", 4, "force-visits", 0));
        var changed = new LinkedHashMap<>(root(bus, Map.of("fare", 500), Map.of()));
        changed.put("combat-seconds", 15);
        var config = TransitConfig.parse(changed, REGISTRY);
        assertEquals(new BusTrip.Hub("hall", 4, 3), config.hub(), "잘못된 횟수만 기본값");
        assertEquals(15, config.combatSeconds());
        assertEquals(1, config.warnings().size());

        var off = Map.of("fare", 300, "routes", List.of(), "hub", Map.of("stop", ""));
        assertEquals(BusTrip.Hub.NONE, TransitConfig.parse(root(off, Map.of("fare", 500), Map.of()), REGISTRY).hub());
    }

    @Test
    void wrongSectionTypesDoNotThrow() {
        var config = TransitConfig.parse(Map.of("bus", "oops", "train", List.of(), "taxi", 5), REGISTRY);

        assertEquals(Optional.empty(), config.busFare());
        assertTrue(config.warnings().size() >= 3);
    }
}
