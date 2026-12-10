package kr.shkworld.shktown.core.treasury;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RevenueShareTest {
    private static RevenueShare share(String source, String percent) {
        return new RevenueShare(Map.of(source, new BigDecimal(percent)));
    }

    @Test
    void noConfigurationMeansZero() {
        assertEquals(0, RevenueShare.none().amount("ITEM_PURCHASE", new BigDecimal("3000")));
        assertEquals(0, share("A", "10").amount("B", new BigDecimal("3000")), "설정에 없는 수입원은 0");
    }

    @Test
    void roundsDownSoTreasuryNeverGetsMoreThanItsShare() {
        assertEquals(333, share("A", "10").amount("A", new BigDecimal("3333")));
        assertEquals(0, share("A", "10").amount("A", new BigDecimal("9")));
        assertEquals(1, share("A", "0.5").amount("A", new BigDecimal("399")), "소수 비율도 내림");
    }

    @Test
    void hundredPercentTakesEverythingAndNonPositivePaymentGivesZero() {
        assertEquals(3000, share("A", "100").amount("A", new BigDecimal("3000")));
        assertEquals(0, share("A", "100").amount("A", BigDecimal.ZERO));
        assertEquals(0, share("A", "100").amount("A", null));
    }

    @Test
    void rejectsOutOfRangePercent() {
        assertThrows(IllegalArgumentException.class, () -> share("A", "-1"));
        assertThrows(IllegalArgumentException.class, () -> share("A", "100.1"));
    }

    @Test
    void deficitAlertFiresOnlyWhenCrossingThreshold() {
        org.junit.jupiter.api.Assertions.assertTrue(TreasuryTypes.crossedBelow(-9, -10, -10));
        org.junit.jupiter.api.Assertions.assertFalse(TreasuryTypes.crossedBelow(-10, -12, -10));
        org.junit.jupiter.api.Assertions.assertFalse(TreasuryTypes.crossedBelow(-12, -8, -10));
        org.junit.jupiter.api.Assertions.assertTrue(TreasuryTypes.crossedBelow(-8, -11, -10));
    }
}
