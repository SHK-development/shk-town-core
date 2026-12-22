package kr.shkworld.shktown.core.transit;

import static kr.shkworld.shktown.core.transit.TransitTestNetwork.config;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TripPolicyTaxiTest {
    private static TripPolicy policy() {
        return new TripPolicy(config(Map.of()));
    }

    private static Refusal refusal(TripDecision decision) {
        return assertInstanceOf(TripDecision.Refused.class, decision).reason();
    }

    @Test
    void taxiFareComesFromTheDistanceBetweenTheStandAndTheDestination() {
        var accepted = assertInstanceOf(TripDecision.Accepted.class,
                policy().decide(TransitMode.TAXI, "STAND_A", "bus_c", Set.of()));

        assertEquals(TransitMode.TAXI, accepted.mode());
        assertEquals(4200, accepted.fare(), "3500 + 10 * 70");
        assertEquals("stand_a", accepted.from().id());
        assertEquals("bus_c", accepted.to().id());
    }

    @Test
    void otherIslandsAreRefusedUnlessTurnedOn() {
        assertEquals(Refusal.OTHER_ISLAND, refusal(policy().decide(TransitMode.TAXI, "stand_a", "train_farm", Set.of())));

        var config = config(Map.of("taxi", Map.of("stands", List.of("stand_a"), "inter-island", true, "provisional",
                Map.of("base-fare", 500, "inter-island-distance", 1000, "cross-world-surcharge-percent", 100))));
        var accepted = assertInstanceOf(TripDecision.Accepted.class,
                new TripPolicy(config).decide(TransitMode.TAXI, "stand_a", "train_farm", Set.of()));
        // 거리 300 + 1000 = 1300 -> 500 + 13000 = 13500, 100% 할증 -> 27000
        assertEquals(27000, accepted.fare());
    }

    @Test
    void onlyTaxiStandsCanStartAndOnlyListedPlacesAreDestinations() {
        var policy = policy();

        assertEquals(Refusal.UNKNOWN_STATION, refusal(policy.decide(TransitMode.TAXI, "bus_a", "stand_a", Set.of())), "정류장에서는 택시를 탈 수 없다");
        assertEquals(Refusal.UNKNOWN_STATION, refusal(policy.decide(TransitMode.TAXI, "stand_a", "nowhere", Set.of())));
        assertEquals(Refusal.SAME_STATION, refusal(policy.decide(TransitMode.TAXI, "stand_a", "STAND_A", Set.of())));
    }

    @Test
    void blockedStateIsRefusedBeforeAnythingElse() {
        var decision = policy().decide(TransitMode.TAXI, "nowhere", "nowhere", Set.of(BlockedState.FAINTED));

        assertEquals(Refusal.BLOCKED_STATE, refusal(decision));
    }
}
