package kr.shkworld.shktown.core.transit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class CombatClockTest {
    @Test
    void bothSidesAreFightingUntilTenSecondsAfterTheLastHit() {
        var clock = new CombatClock();
        var attacker = UUID.randomUUID();
        var victim = UUID.randomUUID();
        clock.fought(attacker, victim, 1_000);

        assertTrue(clock.fighting(attacker, 10, 10_999));
        assertTrue(clock.fighting(victim, 10, 10_999));
        clock.fought(victim, attacker, 9_000);
        assertTrue(clock.fighting(attacker, 10, 18_999), "다시 싸우면 그때부터 센다");
        assertFalse(clock.fighting(attacker, 10, 19_000));
        assertFalse(clock.fighting(UUID.randomUUID(), 10, 1_000));
    }
}
