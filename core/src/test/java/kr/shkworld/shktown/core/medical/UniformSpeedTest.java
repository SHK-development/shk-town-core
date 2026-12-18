package kr.shkworld.shktown.core.medical;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UniformSpeedTest {
    private static final Set<String> ITEMS = Set.of("shktown:medical_uniform_male_head", "shktown:medical_uniform_female_feet");

    @Test
    void bonusFollowsWornPieceCount() {
        var speed = new UniformSpeed(ITEMS, List.of(0.0, 0.02, 0.04, 0.06, 0.10));
        assertEquals(0.0, speed.bonus(0));
        assertEquals(0.02, speed.bonus(1));
        assertEquals(0.10, speed.bonus(4), "4부위 전부");
        assertEquals(0.10, speed.bonus(6), "목록보다 많으면 마지막 값");
    }

    @Test
    void mixedMaleAndFemalePiecesBothCount() {
        var speed = new UniformSpeed(ITEMS, List.of(0.0, 0.02));
        assertTrue(speed.isUniform("shktown:medical_uniform_male_head"));
        assertTrue(speed.isUniform("shktown:medical_uniform_female_feet"));
        assertFalse(speed.isUniform("shktown:civil_aed"));
        assertFalse(speed.isUniform(null));
    }

    @Test
    void inactiveWhenNoItemsOrAllZero() {
        assertFalse(UniformSpeed.NONE.active());
        assertFalse(new UniformSpeed(ITEMS, List.of(0.0, 0.0)).active());
        assertFalse(new UniformSpeed(Set.of(), List.of(0.0, 0.05)).active());
        assertTrue(new UniformSpeed(ITEMS, List.of(0.0, 0.05)).active());
    }

    @Test
    void rejectsInvalidValues() {
        assertThrows(IllegalArgumentException.class, () -> new UniformSpeed(ITEMS, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new UniformSpeed(ITEMS, List.of(0.0, -0.1)));
        assertThrows(IllegalArgumentException.class, () -> new UniformSpeed(ITEMS, List.of(0.0, 1.0)));
        assertThrows(IllegalArgumentException.class, () -> new UniformSpeed(ITEMS, List.of(0.0, Double.NaN)));
    }
}
