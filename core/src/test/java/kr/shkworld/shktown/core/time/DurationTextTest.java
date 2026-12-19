package kr.shkworld.shktown.core.time;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DurationTextTest {
    @Test
    void readsSecondsMinutesAndBoth() {
        assertEquals("30초", DurationText.ofSeconds(30));
        assertEquals("5분", DurationText.ofSeconds(300));
        assertEquals("1분 30초", DurationText.ofSeconds(90));
        assertEquals("0초", DurationText.ofSeconds(-3));
    }
}
