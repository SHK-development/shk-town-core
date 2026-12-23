package kr.shkworld.shktown.core.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Set;
import org.junit.jupiter.api.Test;

class BloodRulesTest {
    private final BloodRules rules = new BloodRules(Set.of("fall"), 6, 0.4, 30, 5);

    @Test
    void biggerDamageSplashesMoreUpToTheLimit() {
        assertEquals(8, rules.count("fall", 5));
        assertEquals(14, rules.count("fall", 20));
        assertEquals(30, rules.count("fall", 1_000));
    }

    @Test
    void otherCausesDoNotSplash() {
        assertEquals(0, rules.count("drowning", 20));
        assertEquals(0, BloodRules.OFF.count("fall", 20));
    }

    @Test
    void rejectsValuesThatCannotWork() {
        assertThrows(IllegalArgumentException.class, () -> new BloodRules(Set.of(), 0, 0, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new BloodRules(Set.of(), 5, 0, 4, 0));
        assertThrows(IllegalArgumentException.class, () -> new BloodRules(Set.of(), 1, -1, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new BloodRules(Set.of(), 1, 0, 1, -1));
    }
}
