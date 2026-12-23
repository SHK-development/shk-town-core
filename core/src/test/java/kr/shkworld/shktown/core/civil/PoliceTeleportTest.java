package kr.shkworld.shktown.core.civil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import kr.shkworld.shktown.core.civil.PoliceTeleport.Decision;
import kr.shkworld.shktown.core.civil.PoliceTeleport.Refusal;
import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.transit.BlockedState;
import org.junit.jupiter.api.Test;

class PoliceTeleportTest {
    private static Map<String, Object> point(double x, double z) {
        return Map.of("world", "world", "x", x, "y", 64, "z", z);
    }

    private static final LocationRegistry REGISTRY = LocationRegistry.parse(Map.of(),
            Map.of("police_hq", point(0, 0), "police_office", point(100, 0), "police_post", point(200, 0)),
            Map.of("police_zone", Map.of("kind", "police", "world", "world", "min", List.of(300, 60, 300), "max",
                    List.of(310, 70, 310))),
            "world"::equals);

    private static Map<String, Object> facility(String ref, String name, String kind) {
        return Map.of("ref", ref, "name", name, "kind", kind);
    }

    private static PoliceTeleport.Config config(Object facilities) {
        return PoliceTeleport.parse(Map.of("facilities", facilities), new ArrayList<>());
    }

    private static final List<Object> THREE = List.of(facility("police_hq", "경찰청 본부", "hq"),
            facility("police_office", "중앙 경찰서", "office"), facility("police_post", "역전 파출소", "post"));

    private static PoliceTeleport.Resolved resolved(PoliceTeleport.Config config) {
        return PoliceTeleport.resolve(config, REGISTRY);
    }

    private static Decision decide(PoliceTeleport.Config config, boolean police, String to, double x, double z,
                                   Set<BlockedState> active) {
        var resolved = resolved(config);
        return PoliceTeleport.decide(config, resolved, police, to, resolved.at("world", x, 64, z), active);
    }

    @Test
    void defaultsAreConfirmedFeeAndIdle() {
        var warnings = new ArrayList<String>();
        var config = PoliceTeleport.parse(Map.of(), warnings);

        assertEquals(List.of(), warnings);
        assertEquals(500, config.fee(), "[확정] 500원");
        assertEquals(List.of(), config.entries(), "시설이 없으면 기능은 쉰다");
        assertEquals(EnumSet.allOf(BlockedState.class), config.blocked());
    }

    @Test
    void badValuesWarnAndFallBack() {
        var warnings = new ArrayList<String>();
        var node = Map.<String, Object>of("fee", 0, "departure-radius", 0, "search-range", 99,
                "blocked-states", List.of("fainted", "nope"));
        var config = PoliceTeleport.parse(node, warnings);

        assertEquals(500, config.fee());
        assertEquals(PoliceTeleport.DEFAULT_RADIUS, config.radius());
        assertEquals(PoliceTeleport.DEFAULT_SEARCH_RANGE, config.searchRange());
        assertEquals(EnumSet.of(BlockedState.FAINTED), config.blocked());
        assertEquals(4, warnings.size(), warnings.toString());
    }

    @Test
    void badFacilitiesAreSkippedOthersKept() {
        var warnings = new ArrayList<String>();
        var list = List.of(facility("police_hq", "본부", "hq"), facility("police_hq", "또", "office"),
                facility("BAD ID", "x", "hq"), facility("police_post", "파출소", "station"),
                Map.of("name", "ref 없음", "kind", "hq"), "문자열");
        var config = PoliceTeleport.parse(Map.of("facilities", list), warnings);

        assertEquals(List.of("police_hq"), config.entries().stream().map(PoliceTeleport.Entry::ref).toList());
        assertEquals(5, warnings.size(), warnings.toString());
    }

    @Test
    void nameDefaultsToRefAndRadiusOverrideIsRead() {
        var config = config(List.of(Map.of("ref", "police_hq", "kind", "HQ", "radius", 20)));

        assertEquals("police_hq", config.entries().get(0).name());
        assertEquals(PoliceTeleport.Kind.HQ, config.entries().get(0).kind());
        assertEquals(20, config.entries().get(0).radius());
    }

    @Test
    void missingRefsAreWarnedAndSkippedAtResolve() {
        var config = config(List.of(facility("police_hq", "본부", "hq"), facility("ghost", "없는 곳", "office")));
        var resolved = resolved(config);

        assertEquals(1, resolved.places().size());
        assertEquals(1, resolved.warnings().size());
        assertTrue(resolved.warnings().get(0).contains("ghost"));
    }

    @Test
    void zoneFacilityContainsInsideOnlyAndPointUsesRadius() {
        var resolved = resolved(config(List.of(facility("police_zone", "구역 서", "office"),
                facility("police_hq", "본부", "hq"))));

        assertTrue(resolved.at("world", 305, 64, 305).isPresent(), "구역 안");
        assertEquals("police_zone", resolved.at("world", 305, 64, 305).get().id());
        assertTrue(resolved.at("world", 311, 64, 305).isEmpty(), "구역 밖");
        assertTrue(resolved.at("world", 5, 64, 0).isPresent(), "지점 반경 안");
        assertTrue(resolved.at("world", 20, 64, 0).isEmpty(), "지점 반경 밖 (기본 8)");
        assertTrue(resolved.at("nether", 0, 64, 0).isEmpty(), "다른 월드");
    }

    @Test
    void departFromHqOrOfficeToAnyOtherFacility() {
        var config = config(THREE);

        var fromHq = assertInstanceOf(Decision.Accepted.class, decide(config, true, "police_post", 0, 0, Set.of()));
        assertEquals("police_hq", fromHq.from().id());
        assertEquals("police_post", fromHq.to().id());
        assertInstanceOf(Decision.Accepted.class, decide(config, true, "police_hq", 100, 0, Set.of()));
        assertInstanceOf(Decision.Accepted.class, decide(config, true, "POLICE_OFFICE", 0, 0, Set.of()), "ID는 대소문자 무시");
    }

    @Test
    void cannotDepartFromPost() {
        var refused = assertInstanceOf(Decision.Refused.class, decide(config(THREE), true, "police_hq", 200, 0, Set.of()));

        assertEquals(Refusal.FROM_POST, refused.reason());
    }

    @Test
    void refusalOrder() {
        var config = config(THREE);

        assertEquals(Refusal.NOT_POLICE, refused(decide(config, false, "police_hq", 0, 0, Set.of())));
        assertEquals(Refusal.IDLE, refused(decide(PoliceTeleport.defaults(), true, "police_hq", 0, 0, Set.of())));
        assertEquals(Refusal.BLOCKED_STATE,
                refused(decide(config, true, "police_office", 0, 0, Set.of(BlockedState.FAINTED))));
        assertEquals(Refusal.UNKNOWN_DESTINATION, refused(decide(config, true, "nowhere", 0, 0, Set.of())));
        assertEquals(Refusal.NOT_AT_FACILITY, refused(decide(config, true, "police_hq", 50, 50, Set.of())));
        assertEquals(Refusal.SAME_PLACE, refused(decide(config, true, "police_hq", 0, 0, Set.of())));
    }

    @Test
    void blockedStateOnlyBlocksWhenConfigured() {
        var config = PoliceTeleport.parse(Map.of("facilities", THREE, "blocked-states", List.of("slaughter-session")),
                new ArrayList<>());

        assertInstanceOf(Decision.Accepted.class,
                decide(config, true, "police_office", 0, 0, Set.of(BlockedState.FAINTED)));
        var refused = assertInstanceOf(Decision.Refused.class,
                decide(config, true, "police_office", 0, 0, Set.of(BlockedState.SLAUGHTER_SESSION)));
        assertEquals(BlockedState.SLAUGHTER_SESSION, refused.state());
    }

    private static Refusal refused(Decision decision) {
        return assertInstanceOf(Decision.Refused.class, decision).reason();
    }

    @Test
    void stateValues() {
        var config = config(THREE);
        var resolved = resolved(config);

        assertEquals("", PoliceTeleport.state(false, resolved.at("world", 0, 64, 0)).key());
        assertEquals("ready", PoliceTeleport.state(true, resolved.at("world", 0, 64, 0)).key());
        assertEquals("ready", PoliceTeleport.state(true, resolved.at("world", 100, 64, 0)).key());
        assertEquals("post", PoliceTeleport.state(true, resolved.at("world", 200, 64, 0)).key());
        assertEquals("away", PoliceTeleport.state(true, resolved.at("world", 50, 64, 50)).key());
    }

    @Test
    void placeholderValues() {
        var config = config(THREE);
        var resolved = resolved(config);
        var here = resolved.at("world", 0, 64, 0);

        assertEquals("ready", PoliceTeleport.placeholder("state", config, resolved, true, here, true));
        assertEquals("500", PoliceTeleport.placeholder("fee", config, resolved, true, here, true));
        assertEquals("500", PoliceTeleport.placeholder("fee_raw", config, resolved, true, here, true));
        var dear = PoliceTeleport.parse(Map.of("facilities", THREE, "fee", 12_500), new ArrayList<>());
        assertEquals("12,500", PoliceTeleport.placeholder("fee", dear, resolved(dear), true, here, true), "메뉴가 \"원\"을 붙인다");
        assertEquals("12500", PoliceTeleport.placeholder("fee_raw", dear, resolved(dear), true, here, true));
        assertEquals("yes", PoliceTeleport.placeholder("enough", config, resolved, true, here, true));
        assertEquals("no", PoliceTeleport.placeholder("enough", config, resolved, true, here, false));
        assertEquals("3", PoliceTeleport.placeholder("count", config, resolved, true, here, true));
        assertEquals("police_hq", PoliceTeleport.placeholder("1_id", config, resolved, true, here, true));
        assertEquals("중앙 경찰서", PoliceTeleport.placeholder("2_name", config, resolved, true, here, true));
        assertEquals("post", PoliceTeleport.placeholder("3_kind", config, resolved, true, here, true));
        assertEquals("", PoliceTeleport.placeholder("4_id", config, resolved, true, here, true), "목록 밖 칸은 빈 값");
        assertEquals("", PoliceTeleport.placeholder("9_id", config, resolved, true, here, true), "메뉴 칸 밖은 빈 값");
    }

    @Test
    void placeholderShowsOnlyFirstFiveAndUnknownKeysAreNull() {
        var many = new ArrayList<Object>();
        var points = new java.util.LinkedHashMap<String, Object>();
        for (int i = 1; i <= 7; i++) {
            points.put("p" + i, point(i * 100, 0));
            many.add(facility("p" + i, "시설" + i, "post"));
        }
        var registry = LocationRegistry.parse(Map.of(), points, Map.of(), "world"::equals);
        var config = config(many);
        var resolved = PoliceTeleport.resolve(config, registry);

        assertEquals("7", PoliceTeleport.placeholder("count", config, resolved, true, Optional.empty(), true));
        assertEquals("p5", PoliceTeleport.placeholder("5_id", config, resolved, true, Optional.empty(), true));
        assertEquals("", PoliceTeleport.placeholder("6_id", config, resolved, true, Optional.empty(), true));
        assertNull(PoliceTeleport.placeholder("bogus", config, resolved, true, Optional.empty(), true));
        assertNull(PoliceTeleport.placeholder("x_id", config, resolved, true, Optional.empty(), true));
        assertNull(PoliceTeleport.placeholder("1_color", config, resolved, true, Optional.empty(), true));
        assertFalse(PoliceTeleport.Kind.POST.canDepart());
    }

    @Test
    void onlyARegisteredHeadquartersDecidesWhereToClock() {
        var resolved = resolved(config(THREE));
        assertEquals(Optional.of(true), resolved.atHeadquarters("world", 3, 64, 0));
        assertEquals(Optional.of(false), resolved.atHeadquarters("world", 100, 64, 0), "경찰서는 본부가 아니다");
        assertEquals(Optional.empty(), resolved(config(List.of(facility("police_office", "경찰서", "office"))))
                .atHeadquarters("world", 100, 64, 0), "본부를 등록하지 않았다");
    }

    @Test
    void emptyListIsIdleAndCountIsZero() {
        var config = PoliceTeleport.defaults();
        var resolved = resolved(config);

        assertEquals("0", PoliceTeleport.placeholder("count", config, resolved, true, Optional.empty(), true));
        assertEquals("", PoliceTeleport.placeholder("1_id", config, resolved, true, Optional.empty(), true));
    }
}
