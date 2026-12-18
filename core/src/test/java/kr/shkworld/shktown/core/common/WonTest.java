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
}
