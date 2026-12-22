package kr.shkworld.shktown.core.transit;

import static kr.shkworld.shktown.core.transit.TransitTestNetwork.config;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TransitConfigRideTest {
    @Test
    void defaultsAreTheProvisionalValuesWithoutWarnings() {
        var config = config(Map.of());

        assertEquals(List.of(), config.warnings());
        assertEquals(6, config.boardRadius());
        assertEquals("shk-transit", config.menus().choose());
        assertEquals(3, config.taxiRide().waitSeconds());
        assertEquals(300, config.taxiRide().cooldownSeconds());
        assertEquals(false, config.taxiRide().interIsland());
        assertEquals(1.5, config.taxiRide().moveTolerance());
        assertTrue(config.taxiRide().cancelOnDamage());
        assertEquals(Set.of("building", "taxi", "bus", "train"), config.taxiRide().categories());
    }

    @Test
    void menuNameIsValidatedBecauseItGoesIntoAConsoleCommand() {
        assertEquals("", config(Map.of("menu", "")).menus().choose(), "빈 값은 메뉴를 쓰지 않는다");
        assertEquals("other-menu", config(Map.of("menu", "other-menu")).menus().choose());
        var bad = config(Map.of("menu", "a b; op x"));
        assertEquals("shk-transit", bad.menus().choose());
        assertTrue(String.join(" ", bad.warnings()).contains("menu:"));
    }

    @Test
    void operatorValuesAreRead() {
        var config = config(Map.of("board-radius", 4.5, "taxi", Map.of(
                "stands", List.of("stand_a"),
                "wait", Map.of("seconds", 0, "move-tolerance", "0.5", "cancel-on-damage", false),
                "destination-categories", List.of("bus", "TRAIN"), "cooldown-seconds", 60)));

        assertEquals(List.of(), config.warnings());
        assertEquals(4.5, config.boardRadius());
        assertEquals(60, config.taxiRide().cooldownSeconds());
        assertEquals(0, config.taxiRide().waitSeconds());
        assertEquals(0.5, config.taxiRide().moveTolerance());
        assertEquals(false, config.taxiRide().cancelOnDamage());
        assertEquals(Set.of("bus", "train"), config.taxiRide().categories());
    }

    @Test
    void invalidValuesFallBackToDefaultsWithWarnings() {
        var config = config(Map.of("board-radius", -1, "taxi", Map.of(
                "wait", Map.of("seconds", 600, "move-tolerance", "abc", "cancel-on-damage", "yes"),
                "destination-categories", List.of("taxi", "public"), "cooldown-seconds", -1)));

        assertEquals(6, config.boardRadius());
        assertEquals(3, config.taxiRide().waitSeconds());
        assertEquals(1.5, config.taxiRide().moveTolerance());
        assertTrue(config.taxiRide().cancelOnDamage());
        assertEquals(Set.of("taxi"), config.taxiRide().categories(), "모르는 분류만 건너뛴다");
        var warnings = String.join("\n", config.warnings());
        for (var key : List.of("board-radius", "taxi.wait.seconds", "taxi.wait.move-tolerance", "taxi.wait.cancel-on-damage", "public", "taxi.cooldown-seconds")) {
            assertTrue(warnings.contains(key), key + " 경고 없음: " + warnings);
        }
    }

    @Test
    void objectLooksAreReadAndBadSizesFallBack() {
        var config = config(Map.of("objects", Map.of("side-gap", 6, "bus", Map.of("item", "shktown:bus", "scale", List.of(1, 1, 1)),
                "taxi", Map.of("scale", List.of(1, 1), "click-width", 99))));

        assertEquals("shktown:bus", config.objects().bus().item());
        assertEquals(1f, config.objects().bus().scaleZ());
        assertEquals(TransitObjects.DEFAULT.taxi(), config.objects().taxi());
        assertEquals(2, config.warnings().size());
        // 남쪽(yaw 0)을 보면 앞은 +z, 왼쪽은 +x다
        var stop = TransitTestNetwork.stop("a", "world", 10);
        assertEquals(new TransitObjects.Spot(13, 64, 3.5, 0), config.objects().spot(stop, config.objects().bus(), 0, 2));
        assertEquals(new TransitObjects.Spot(7, 64, 3.5, 0), config.objects().spot(stop, config.objects().bus(), 1, 2));
    }
}
