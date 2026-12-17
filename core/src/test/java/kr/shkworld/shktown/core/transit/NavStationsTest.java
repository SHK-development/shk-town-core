package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import kr.shkworld.shktown.core.navigation.NavDestinations;
import org.junit.jupiter.api.Test;

class NavStationsTest {
    private static Map<String, Object> entry(String id, String category) {
        return Map.of("id", id, "name", id + " 이름", "category", category, "world", "world", "x", 5, "y", 64, "z", 7);
    }

    private static final NavDestinations NAV = NavDestinations.parse(List.of(
            entry("Town_Hall", "public"), entry("depot", "delivery"), entry("my_shop", "shop"), entry("b1", "bus")),
            "world"::equals);

    @Test
    void onlyTheConfiguredCategoriesBecomeTaxiDestinationsWithLowercaseIds() {
        var stations = NavStations.of(NAV, Set.of("public", "delivery"));

        assertEquals(List.of("town_hall", "depot"), stations.stream().map(Station::id).toList());
        var hall = stations.get(0);
        assertEquals("Town_Hall 이름", hall.name());
        assertEquals(TransitMode.TAXI, hall.mode());
        assertEquals(5, hall.x());
        assertEquals(7, hall.z());
        assertEquals("world", hall.world());
    }

    @Test
    void personalShopsAreExcludedUnlessTheOperatorAddsTheCategory() {
        assertEquals(List.of(), NavStations.of(NAV, Set.of("public", "delivery")).stream().filter(s -> s.id().equals("my_shop")).toList());
        assertEquals(List.of("my_shop"), NavStations.of(NAV, Set.of("shop")).stream().map(Station::id).toList());
        assertEquals(List.of(), NavStations.of(NAV, Set.of()));
    }
}
