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
        assertEquals("shk-transit", config.menu());
        assertEquals(3, config.taxiRide().waitSeconds());
        assertEquals(1.5, config.taxiRide().moveTolerance());
        assertTrue(config.taxiRide().cancelOnDamage());
        assertEquals(Set.of("taxi", "bus", "train", "public", "delivery"), config.taxiRide().categories());
    }

    @Test
    void menuNameIsValidatedBecauseItGoesIntoAConsoleCommand() {
        assertEquals("", config(Map.of("menu", "")).menu(), "빈 값은 메뉴를 쓰지 않는다");
        assertEquals("other-menu", config(Map.of("menu", "other-menu")).menu());
        var bad = config(Map.of("menu", "a b; op x"));
        assertEquals("shk-transit", bad.menu());
        assertTrue(String.join(" ", bad.warnings()).contains("menu:"));
    }

    @Test
    void operatorValuesAreRead() {
        var config = config(Map.of("board-radius", 4.5, "taxi", Map.of(
                "stands", List.of("stand_a"),
                "wait", Map.of("seconds", 0, "move-tolerance", "0.5", "cancel-on-damage", false),
                "destination-categories", List.of("public", "TRAIN"))));

        assertEquals(List.of(), config.warnings());
        assertEquals(4.5, config.boardRadius());
        assertEquals(0, config.taxiRide().waitSeconds());
        assertEquals(0.5, config.taxiRide().moveTolerance());
        assertEquals(false, config.taxiRide().cancelOnDamage());
        assertEquals(Set.of("public", "train"), config.taxiRide().categories());
    }

    @Test
    void invalidValuesFallBackToDefaultsWithWarnings() {
        var config = config(Map.of("board-radius", -1, "taxi", Map.of(
                "wait", Map.of("seconds", 600, "move-tolerance", "abc", "cancel-on-damage", "yes"),
                "destination-categories", List.of("shop", "spaceport"))));

        assertEquals(6, config.boardRadius());
        assertEquals(3, config.taxiRide().waitSeconds());
        assertEquals(1.5, config.taxiRide().moveTolerance());
        assertTrue(config.taxiRide().cancelOnDamage());
        assertEquals(Set.of("shop"), config.taxiRide().categories(), "모르는 분류만 건너뛴다");
        var warnings = String.join("\n", config.warnings());
        for (var key : List.of("board-radius", "taxi.wait.seconds", "taxi.wait.move-tolerance", "taxi.wait.cancel-on-damage", "spaceport")) {
            assertTrue(warnings.contains(key), key + " 경고 없음: " + warnings);
        }
    }
}
