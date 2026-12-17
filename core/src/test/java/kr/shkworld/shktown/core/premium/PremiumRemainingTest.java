package kr.shkworld.shktown.core.premium;

import java.time.Duration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PremiumRemainingTest {
    @Test
    void splitsIntoDaysHoursMinutesAndDropsSeconds() {
        assertEquals(new PremiumRemaining(12, 3, 5),
                PremiumRemaining.of(Duration.ofDays(12).plusHours(3).plusMinutes(5).plusSeconds(59)));
    }

    @Test
    void pastExpiryIsZero() {
        assertEquals(new PremiumRemaining(0, 0, 0), PremiumRemaining.of(Duration.ofMinutes(-3)));
    }
}
