package kr.shkworld.shktown.core.navigation;

import org.junit.jupiter.api.Test;

import java.util.OptionalDouble;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NavIslandsTest {
    private static final NavIslands BORDER = new NavIslands(OptionalDouble.of(-2278));

    @Test
    void borderSplitsOneWorldIntoTwoIslands() {
        assertTrue(BORDER.same("world", -2122, "world", -729));
        assertTrue(BORDER.same("world", -3240, "world", -2677));
        assertFalse(BORDER.same("world", -2122, "world", -2677));
        assertTrue(BORDER.same("world", -2278, "world", 0), "경계 위는 1섬");
        assertFalse(BORDER.same("world", -2278.5, "world", 0));
    }

    @Test
    void differentWorldsAreDifferentIslands() {
        assertFalse(BORDER.same("world", 0, "island2", 0));
        assertTrue(NavIslands.BY_WORLD.same("world", -5000, "world", 5000));
        assertFalse(NavIslands.BY_WORLD.same("world", 0, "island2", 0));
    }
}
