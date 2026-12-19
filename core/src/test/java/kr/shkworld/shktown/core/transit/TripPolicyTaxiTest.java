package kr.shkworld.shktown.core.transit;

import static kr.shkworld.shktown.core.transit.TransitTestNetwork.config;
import static kr.shkworld.shktown.core.transit.TransitTestNetwork.nav;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TripPolicyTaxiTest {
    private static TripPolicy policy() {
        return new TripPolicy(config(Map.of()), categories -> List.of(nav("Town_Hall", "world", 20, 64, 0)));
    }

    private static Refusal refusal(TripDecision decision) {
        return assertInstanceOf(TripDecision.Refused.class, decision).reason();
    }

    @Test
    void taxiFareComesFromTheDistanceBetweenTheStandAndTheDestination() {
        var accepted = assertInstanceOf(TripDecision.Accepted.class,
                policy().decide(TransitMode.TAXI, "STAND_A", "bus_c", Set.of()));

        assertEquals(TransitMode.TAXI, accepted.mode());
        assertEquals(640, accepted.fare(), "500 + 2 * 70");
        assertEquals("stand_a", accepted.from().id());
        assertEquals("bus_c", accepted.to().id());
    }

    @Test
    void destinationsFromTheNavigationListAreAcceptedCaseInsensitively() {
        var accepted = assertInstanceOf(TripDecision.Accepted.class,
                policy().decide(TransitMode.TAXI, "stand_a", "town_hall", Set.of()));

        assertEquals(540, accepted.fare());
        assertEquals("Town_Hall", accepted.to().id());
    }

    @Test
    void crossWorldDestinationIsChargedByDistanceWithTheSurcharge() {
        var accepted = assertInstanceOf(TripDecision.Accepted.class,
                policy().decide(TransitMode.TAXI, "stand_a", "train_farm", Set.of()));

        // 거리: stand_a에서 같은 월드 기차역(0,64,300)까지 300 + 섬 사이 500 + 도착이 기차역이라 0 = 800
        // 미터 요금 500 + 2 * 800 = 2100, 시외할증 50% -> 3150
        assertEquals(3150, accepted.fare());
    }

    @Test
    void crossWorldFareFollowsTheConfiguredValues() {
        var config = config(Map.of("taxi", Map.of("stands", List.of("stand_a"), "provisional",
                Map.of("inter-island-distance", 1000, "cross-world-surcharge-percent", 100, "max-fare", 100000))));
        var accepted = assertInstanceOf(TripDecision.Accepted.class,
                new TripPolicy(config, categories -> List.of()).decide(TransitMode.TAXI, "stand_a", "train_farm", Set.of()));

        // 거리 300 + 1000 = 1300 -> 500 + 2600 = 3100, 100% 할증 -> 6200
        assertEquals(6200, accepted.fare());
    }

    @Test
    void onlyTaxiStandsCanStartAndOnlyListedPlacesAreDestinations() {
        var policy = policy();

        assertEquals(Refusal.UNKNOWN_STATION, refusal(policy.decide(TransitMode.TAXI, "bus_a", "stand_a", Set.of())), "정류장에서는 택시를 탈 수 없다");
        assertEquals(Refusal.UNKNOWN_STATION, refusal(policy.decide(TransitMode.TAXI, "stand_a", "nowhere", Set.of())));
        assertEquals(Refusal.SAME_STATION, refusal(policy.decide(TransitMode.TAXI, "stand_a", "STAND_A", Set.of())));
    }

    @Test
    void personalShopsAndUnlistedCategoriesAreNotDestinations() {
        // 내비 쪽이 분류를 거르므로, 설정에서 public을 빼면 내비 목적지는 요청조차 되지 않는다
        var config = config(Map.of("taxi", Map.of("stands", List.of("stand_a"), "destination-categories", List.of("taxi"))));
        var policy = new TripPolicy(config, categories -> List.of(nav("town_hall", "world", 20, 64, 0)));

        assertEquals(Refusal.UNKNOWN_STATION, refusal(policy.decide(TransitMode.TAXI, "stand_a", "town_hall", Set.of())));
    }

    @Test
    void blockedStateIsRefusedBeforeAnythingElse() {
        var decision = policy().decide(TransitMode.TAXI, "nowhere", "nowhere", Set.of(BlockedState.FAINTED));

        assertEquals(Refusal.BLOCKED_STATE, refusal(decision));
    }
}
