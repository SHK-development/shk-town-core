package kr.shkworld.shktown.listener.living;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClockTextTest {
    @Test
    void underOneHourUsesMinutesAndSeconds() {
        assertEquals("00:00", ClockText.format(0));
        assertEquals("00:59", ClockText.format(59));
        assertEquals("59:59", ClockText.format(3599));
        assertEquals("20:00", ClockText.format(1200));
    }

    @Test
    void oneHourOrMoreAddsHours() {
        assertEquals("1:00:00", ClockText.format(3600));
        assertEquals("1:30:05", ClockText.format(5405));
    }

    @Test
    void negativeIsZero() {
        assertEquals("00:00", ClockText.format(-5));
    }
}
