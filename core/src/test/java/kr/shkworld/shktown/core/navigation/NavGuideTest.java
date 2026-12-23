package kr.shkworld.shktown.core.navigation;

import kr.shkworld.shktown.core.navigation.NavGuide.Kind;
import kr.shkworld.shktown.core.navigation.NavGuide.Waypoint;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

class NavGuideTest {
    private static final NavDestination DESTINATION =
            new NavDestination("bank", "은행", NavCategory.PUBLIC, "", "main", 100, 64, 50);
    private static final Waypoint STATION = new Waypoint("선착장", 5, 70, 5);

    @Test
    void sameIslandPointsAtTheDestinationWithoutLookingUpStations() {
        var target = NavGuide.target(true, DESTINATION, () -> fail("같은 섬에서는 정류장을 찾지 않는다"));
        assertEquals(Kind.DESTINATION, target.kind());
        assertEquals(new Waypoint("은행", 100, 64, 50), target.point().orElseThrow());
    }

    @Test
    void otherIslandPointsAtTheNearestStation() {
        var target = NavGuide.target(false, DESTINATION, () -> Optional.of(STATION));
        assertEquals(Kind.STATION, target.kind());
        assertEquals(STATION, target.point().orElseThrow());
    }

    @Test
    void otherIslandWithoutStationHasNoPoint() {
        var target = NavGuide.target(false, DESTINATION, Optional::empty);
        assertEquals(Kind.NONE, target.kind());
        assertFalse(target.point().isPresent());
    }

    @Test
    void waypointDistanceIsThreeDimensional() {
        assertEquals(9 + 16 + 144, STATION.distanceSquared(8, 74, 17), 1e-9);
    }
}
