package kr.shkworld.shktown.core.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProgressCellsTest {
    @Test
    void 끝나기_전에는_가득_차지_않고_범위를_벗어나지_않는다() {
        assertEquals(0, ProgressCells.filled(0, 20));
        assertEquals(10, ProgressCells.filled(0.5, 20));
        assertEquals(19, ProgressCells.filled(0.999, 20));
        assertEquals(20, ProgressCells.filled(1, 20));
        assertEquals(0, ProgressCells.filled(-1, 20));
        assertEquals(0, ProgressCells.filled(Double.NaN, 20));
        assertEquals(20, ProgressCells.filled(3, 20));
    }
}
