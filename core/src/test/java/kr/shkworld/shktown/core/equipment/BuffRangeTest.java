package kr.shkworld.shktown.core.equipment;

import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuffRangeTest {
    @Test
    void fixedNumberAlwaysGivesItself() {
        var range = BuffRange.parse("0.05");
        assertTrue(range.fixed());
        assertEquals(0.05, range.roll(new Random(1)));
    }

    @Test
    void rangeGivesEveryStepIncludingBothEnds() {
        var random = new Random(1);
        var whole = new TreeSet<Double>();
        var decimal = new TreeSet<Double>();
        for (int i = 0; i < 200; i++) {
            whole.add(BuffRange.parse("3~5").roll(random));
            decimal.add(BuffRange.parse("0.01 ~ 0.03").roll(random));
        }
        assertEquals(new TreeSet<>(java.util.List.of(3.0, 4.0, 5.0)), whole);
        assertEquals(new TreeSet<>(java.util.List.of(0.01, 0.02, 0.03)), decimal);
    }

    @Test
    void rejectsReversedOrBrokenText() {
        assertThrows(IllegalArgumentException.class, () -> BuffRange.parse("5~3"));
        assertThrows(IllegalArgumentException.class, () -> BuffRange.parse("3~4~5"));
        assertThrows(IllegalArgumentException.class, () -> BuffRange.parse("많이"));
    }
}
