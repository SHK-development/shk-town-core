package kr.shkworld.shktown.core.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WonTest {
    @Test
    void groupsThousandsIncludingNegativeBalances() {
        assertEquals("0", Won.format(0));
        assertEquals("999", Won.format(999));
        assertEquals("10,000", Won.format(10_000));
        assertEquals("-90,000", Won.format(-90_000));
        assertEquals("3,035,500", Won.format(3_035_500));
    }

    @Test
    void compactsWithKoreanUnitsWithoutRoundingUp() {
        assertEquals("0", Won.compact(0));
        assertEquals("9,999", Won.compact(9_999));
        assertEquals("1만", Won.compact(10_000));
        assertEquals("1만", Won.compact(10_999));
        assertEquals("1.2만", Won.compact(12_999));
        assertEquals("99.9만", Won.compact(999_999));
        assertEquals("123만", Won.compact(1_239_999));
        assertEquals("9999만", Won.compact(99_999_999));
        assertEquals("1억", Won.compact(100_000_000));
        assertEquals("2.5억", Won.compact(250_000_000));
        assertEquals("9999억", Won.compact(999_999_999_999L));
        assertEquals("1.5조", Won.compact(1_500_000_000_000L));
        assertEquals("-1.2만", Won.compact(-12_999));
    }
}
