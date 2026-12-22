package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import kr.shkworld.shktown.core.location.LocationRegistry;
import org.junit.jupiter.api.Test;

class TripPolicyTest {
    private static Map<String, Object> point(double x) {
        return Map.of("world", "world", "x", x, "y", 64, "z", 0);
    }

    private static final LocationRegistry REGISTRY = LocationRegistry.parse(Map.of(),
            Map.of("a", point(1), "b", point(2), "c", point(3), "d", point(4), "t1", point(10), "t2", point(20)),
            Map.of(), "world"::equals);

    private static TripPolicy policy(Map<String, Object> extra) {
        var root = new java.util.LinkedHashMap<String, Object>();
        root.put("bus", Map.of("fare", 300, "routes", List.of(
                Map.of("id", "r1", "mode", "teleport", "stops", List.of("a", "b", "c")),
                Map.of("id", "r2", "mode", "teleport", "stops", List.of("c", "d")))));
        root.put("train", Map.of("fare", 500, "stations", List.of(
                Map.of("ref", "t1", "side", "city"), Map.of("ref", "t2", "side", "countryside"))));
        root.put("taxi", Map.of("stands", List.of("a", "b")));
        root.putAll(extra);
        return new TripPolicy(TransitConfig.parse(root, REGISTRY));
    }

    private static Refusal refusal(TripDecision decision) {
        return assertInstanceOf(TripDecision.Refused.class, decision).reason();
    }

    @Test
    void busRideChargesTheConfirmedFare() {
        var accepted = assertInstanceOf(TripDecision.Accepted.class,
                policy(Map.of()).decide(TransitMode.BUS, "A", "c", Set.of()));

        assertEquals(300, accepted.fare());
        assertEquals("a", accepted.from().id());
        assertEquals("c", accepted.to().id());
    }

    @Test
    void trainRideChargesTheConfirmedFareInBothDirections() {
        var policy = policy(Map.of());

        assertEquals(500, assertInstanceOf(TripDecision.Accepted.class, policy.decide(TransitMode.TRAIN, "t1", "t2", Set.of())).fare());
        assertEquals(500, assertInstanceOf(TripDecision.Accepted.class, policy.decide(TransitMode.TRAIN, "t2", "t1", Set.of())).fare());
    }

    @Test
    void unknownStationIsRefusedForEitherEndAndForTheWrongMode() {
        var policy = policy(Map.of());

        assertEquals(Refusal.UNKNOWN_STATION, refusal(policy.decide(TransitMode.BUS, "a", "nowhere", Set.of())));
        assertEquals(Refusal.UNKNOWN_STATION, refusal(policy.decide(TransitMode.BUS, "nowhere", "a", Set.of())));
        assertEquals(Refusal.UNKNOWN_STATION, refusal(policy.decide(TransitMode.BUS, "a", "t1", Set.of())), "기차역은 버스 정류장이 아님");
        assertEquals(Refusal.UNKNOWN_STATION, refusal(policy.decide(TransitMode.TRAIN, "t1", "a", Set.of())));
    }

    @Test
    void sameStationIsRefusedEvenWithDifferentCase() {
        assertEquals(Refusal.SAME_STATION, refusal(policy(Map.of()).decide(TransitMode.BUS, "a", "A", Set.of())));
    }

    @Test
    void busNeedsASharedRoute() {
        var policy = policy(Map.of());

        assertEquals(Refusal.NO_ROUTE, refusal(policy.decide(TransitMode.BUS, "a", "d", Set.of())), "a는 r1, d는 r2에만 있다");
        assertInstanceOf(TripDecision.Accepted.class, policy.decide(TransitMode.BUS, "c", "d", Set.of()));
        assertInstanceOf(TripDecision.Accepted.class, policy.decide(TransitMode.BUS, "c", "a", Set.of()), "같은 노선이면 어느 방향이든");
    }

    @Test
    void busRefusesAStopOnAnotherIslandEvenIfTheNetworkHasItOnTheRoute() {
        var config = TransitTestNetwork.with(new TransitNetwork(
                List.of(TransitTestNetwork.stop("a", "world", 0), TransitTestNetwork.stop("x", "world_country", 0)),
                List.of(TransitTestNetwork.route(BusRoute.Mode.TELEPORT, "a", "x"))));

        assertEquals(Refusal.OTHER_ISLAND, refusal(new TripPolicy(config).decide(TransitMode.BUS, "a", "x", Set.of())));
    }

    @Test
    void aScheduledBusIsBoardedIntoItsCabinAndNeverJumpsBetweenStops() {
        var cabin = new BusRoute.Cabin(TransitTestNetwork.stop("cabin", "world", 900), 24, List.of(), List.of());
        var closed = TransitTestNetwork.loop("a", "b");
        var open = new BusRoute("r", "01", "북부 순환", "world", BusRoute.Mode.LOOP, List.of("a", "b"), Optional.of(700L), 3, 2,
                Optional.of(cabin), Optional.empty());
        var policy = new TripPolicy(TransitTestNetwork.with(new TransitNetwork(
                List.of(TransitTestNetwork.stop("a", "world", 0), TransitTestNetwork.stop("b", "world", 9)), List.of(open))));

        assertEquals(Refusal.NO_ROUTE, refusal(policy.decide(TransitMode.BUS, "a", "b", Set.of())));
        assertEquals(Refusal.NO_CABIN, refusal(policy.decideBoarding(closed, "a", Set.of())));
        assertEquals(Refusal.UNKNOWN_STATION, refusal(policy.decideBoarding(open, "c", Set.of())));
        assertEquals(Refusal.BLOCKED_STATE, refusal(policy.decideBoarding(open, "a", EnumSet.of(BlockedState.FAINTED))));
        var accepted = assertInstanceOf(TripDecision.Accepted.class, policy.decideBoarding(open, "a", Set.of()));
        assertEquals(700, accepted.fare(), "노선 요금이 공통 요금보다 먼저");
        assertEquals("cabin", accepted.to().id());
    }

    @Test
    void taxiHasNoFlatFareSoItIsPricedByDistance() {
        // 정액이 없으므로 MODE_UNAVAILABLE이 아니라 구간 거리로 요금을 계산해 받아들인다 (상세는 TripPolicyTaxiTest)
        var accepted = assertInstanceOf(TripDecision.Accepted.class, policy(Map.of()).decide(TransitMode.TAXI, "a", "b", Set.of()));
        assertEquals(3510, accepted.fare(), "3500 + 10 * 1블록");
    }

    @Test
    void modeWithoutAValidFareIsUnavailable() {
        var policy = policy(Map.of("bus", Map.of("fare", "x", "routes", List.of(Map.of("id", "r", "stops", List.of("a", "b"))))));

        assertEquals(Refusal.MODE_UNAVAILABLE, refusal(policy.decide(TransitMode.BUS, "a", "b", Set.of())));
    }

    @Test
    void configuredBlockedStatesRefuseAndReportWhichState() {
        var policy = policy(Map.of());

        var fainted = assertInstanceOf(TripDecision.Refused.class,
                policy.decide(TransitMode.BUS, "a", "b", EnumSet.of(BlockedState.FAINTED)));
        assertEquals(Refusal.BLOCKED_STATE, fainted.reason());
        assertEquals(BlockedState.FAINTED, fainted.state());
        assertEquals(Refusal.BLOCKED_STATE, refusal(policy.decide(TransitMode.TRAIN, "t1", "t2", EnumSet.of(BlockedState.SLAUGHTER_SESSION))));
    }

    @Test
    void blockedStateIsCheckedBeforeStationsSoNothingLeaksAboutTheNetwork() {
        assertEquals(Refusal.BLOCKED_STATE, refusal(policy(Map.of()).decide(TransitMode.BUS, "x", "x", EnumSet.of(BlockedState.FAINTED))));
    }

    @Test
    void stateNotInTheConfiguredListDoesNotBlock() {
        var policy = policy(Map.of("blocked-states", List.of("slaughter-session")));

        assertInstanceOf(TripDecision.Accepted.class, policy.decide(TransitMode.BUS, "a", "b", EnumSet.of(BlockedState.FAINTED)));
        assertEquals(Refusal.BLOCKED_STATE, refusal(policy.decide(TransitMode.BUS, "a", "b", EnumSet.of(BlockedState.SLAUGHTER_SESSION))));
    }

    @Test
    void fundsCheckRefusesOnlyWhenBalanceIsKnownAndShort() {
        assertEquals(Optional.of(Refusal.INSUFFICIENT_FUNDS), TripPolicy.fundsCheck(300, Optional.of(new BigDecimal("299.99"))));
        assertEquals(Optional.empty(), TripPolicy.fundsCheck(300, Optional.of(new BigDecimal("300"))), "딱 맞으면 탈 수 있다");
        assertEquals(Optional.empty(), TripPolicy.fundsCheck(300, Optional.empty()), "잔액을 읽지 못하면 출금에 맡긴다");
    }
}
