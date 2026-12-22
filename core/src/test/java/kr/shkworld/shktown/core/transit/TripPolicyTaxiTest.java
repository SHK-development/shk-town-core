package kr.shkworld.shktown.core.transit;

import static kr.shkworld.shktown.core.transit.TransitTestNetwork.config;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TripPolicyTaxiTest {
    private static TripDecision decide(TransitConfig config, String to, Set<BlockedState> active) {
        return new TripPolicy(config).decideTaxi(TaxiKind.NORMAL, config.network().station(TransitMode.TAXI, "stand_a").orElseThrow(), to, active);
    }

    private static Refusal refusal(TripDecision decision) {
        return assertInstanceOf(TripDecision.Refused.class, decision).reason();
    }

    @Test
    void taxiFareComesFromTheDistanceBetweenTheStandAndTheDestination() {
        var accepted = assertInstanceOf(TripDecision.Accepted.class,
                decide(config(Map.of()), "BUS_C", Set.of()));

        assertEquals(TransitMode.TAXI, accepted.mode());
        assertEquals(5200, accepted.fare(), "4500 + 10 * 70");
        assertEquals("stand_a", accepted.from().id());
        assertEquals("bus_c", accepted.to().id());
    }

    @Test
    void otherIslandsAreRefusedUnlessTurnedOn() {
        assertEquals(Refusal.OTHER_ISLAND, refusal(decide(config(Map.of()), "train_farm", Set.of())));

        var config = config(Map.of("taxi", Map.of("stands", List.of("stand_a"), "inter-island", true,
                "destination-categories", List.of("train"), "provisional",
                Map.of("base-fare", 500, "inter-island-distance", 1000, "cross-world-surcharge-percent", 100))));
        var accepted = assertInstanceOf(TripDecision.Accepted.class,
                decide(config, "train_farm", Set.of()));
        // 거리 300 + 1000 = 1300 -> 500 + 13000 = 13500, 100% 할증 -> 27000
        assertEquals(27000, accepted.fare());
    }

    @Test
    void onlyListedPlacesAreDestinations() {
        var config = config(Map.of());

        assertEquals(Refusal.UNKNOWN_STATION, refusal(decide(config, "nowhere", Set.of())));
        assertEquals(Refusal.SAME_STATION, refusal(decide(config, "STAND_A", Set.of())));
        assertEquals(Refusal.MODE_UNAVAILABLE, refusal(new TripPolicy(config).decide(TransitMode.TAXI, "stand_a", "stand_b", Set.of())),
                "정류장에서 바로 이동하는 이용으로는 탈 수 없다");
    }

    @Test
    void aStandIsUsedWithinItsRadiusAndVipStartsWhereTheCallerStands() {
        var config = config(Map.of());
        var taxi = config.taxi();

        assertEquals("stand_a", taxi.stand(config.network(), "world", 0, 64, 4).orElseThrow().id());
        assertEquals(true, taxi.stand(config.network(), "world", 0, 64, 4.1).isEmpty());
        assertEquals(true, taxi.stand(config.network(), "world_country", 0, 64, 4.1).isEmpty());

        var from = taxi.spot(config.network(), "world_country", -12.5, 64, 30.2, 0, 0);
        assertEquals("spot@-13,30", from.id());
        assertEquals("world_country", from.island());
    }

    @Test
    void roadsAreMeasuredToTheNearestFaceOfTheBlock() {
        var road = new TaxiRules.Road(Set.of("minecraft:stone"), 3, 2);

        assertEquals(true, road.reaches(0.5, 0.5, 3, 0), "2.5블록");
        assertEquals(false, road.reaches(0.5, 0.5, 4, 0), "3.5블록");
        assertEquals(false, road.reaches(0.5, 0.5, 3, 3), "대각선으로 3.5블록");
        assertEquals(true, road.reaches(0.5, 0.5, -3, 0));
    }

    @Test
    void blockedStateIsRefusedBeforeAnythingElse() {
        var decision = decide(config(Map.of()), "nowhere", Set.of(BlockedState.FAINTED));

        assertEquals(Refusal.BLOCKED_STATE, refusal(decision));
    }
}
