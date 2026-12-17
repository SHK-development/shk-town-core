package kr.shkworld.shktown.core.phone;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SmsRulesTest {
    @Test
    void cleanStripsControlsAndRejectsEmptyOrTooLong() {
        var rules = new SmsRules(5, 10);
        assertEquals(Optional.of("a b"), rules.clean("  a\nb "));
        assertTrue(rules.clean(" \t ").isEmpty());
        assertEquals(Optional.of("12345"), rules.clean("12345"));
        assertTrue(rules.clean("123456").isEmpty());
    }

    @Test
    void allowsLimitPerMinuteAndFreesSlotsAfterAMinute() {
        var rules = new SmsRules(200, 3);
        var sender = UUID.randomUUID();
        assertTrue(rules.tryAcquire(sender, 0));
        assertTrue(rules.tryAcquire(sender, 10_000));
        assertTrue(rules.tryAcquire(sender, 20_000));
        assertFalse(rules.tryAcquire(sender, 59_999));
        assertTrue(rules.tryAcquire(UUID.randomUUID(), 59_999));
        // 첫 문자가 1분 지나 빠졌다
        assertTrue(rules.tryAcquire(sender, 60_000));
        assertFalse(rules.tryAcquire(sender, 60_001));
    }
}
