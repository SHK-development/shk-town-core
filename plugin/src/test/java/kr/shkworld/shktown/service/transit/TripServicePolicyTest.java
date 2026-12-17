package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.core.transit.TripDecision;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * 결제 직전 판정(TripService)이 이용 흐름의 목록·판정과 같은 택시 목적지를 보는가 (QA L2 D1: 내비 목적지 택시가
 * 대기 뒤 UNKNOWN_STATION으로 거절되던 결함). 판정 규칙 자체는 core TripPolicyTaxiTest가 본다.
 */
class TripServicePolicyTest {
    private static final LocationRegistry REGISTRY = LocationRegistry.parse(Map.of(),
            Map.of("stand_a", Map.of("world", "world", "x", 0.0, "y", 64.0, "z", 0.0)), Map.of(), w -> true);

    @Test
    void navigationDestinationsPassTheRideDecision() {
        var config = TransitConfig.parse(Map.of("taxi", Map.of("stands", List.of("stand_a"))), REGISTRY);
        var townHall = new Station("town_hall", TransitMode.TAXI, "시청", "world", 20, 64, 0, 0, 0, Optional.empty());
        var trips = new TripService(null, null, null, () -> config, player -> Set.of(), categories -> List.of(townHall),
                null, "KRW");

        var accepted = assertInstanceOf(TripDecision.Accepted.class,
                trips.policy(config).decide(TransitMode.TAXI, "stand_a", "town_hall", Set.of()));
        assertEquals("town_hall", accepted.to().id());
    }
}
