package kr.shkworld.shktown.core.vitals;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MoveMathTest {
    @Test
    void waterEfficiencyRaisesTheSwimmingSpeedByThePercent() {
        for (double percent : new double[] {0.5, 3, 6.5}) {
            double floating = MoveMath.waterEfficiency(percent, false, false, 0.1) / 2;
            assertEquals(1 + percent / 100, MoveMath.waterSpeed(floating, 0.8, 0.1) / MoveMath.waterSpeed(0, 0.8, 0.1), 1e-9);
            double sprinting = MoveMath.waterEfficiency(percent, true, true, 0.13);
            assertEquals(1 + percent / 100, MoveMath.waterSpeed(sprinting, 0.9, 0.13) / MoveMath.waterSpeed(0, 0.9, 0.13), 1e-9);
        }
        assertEquals(0, MoveMath.waterEfficiency(0, false, false, 0.1));
        assertEquals(1, MoveMath.waterEfficiency(500, true, false, 0.1));
    }

    @Test
    void lessGravityRaisesTheClimbingSpeedByThePercent() {
        assertEquals(0.12 * 1.05, 0.2 - (0.08 + MoveMath.climbGravity(5)), 1e-9);
    }
}
