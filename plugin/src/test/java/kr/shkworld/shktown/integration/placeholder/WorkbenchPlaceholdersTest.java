package kr.shkworld.shktown.integration.placeholder;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 작업대 화면에 보이는 수의 형식 (workbench.md 상태 값). */
class WorkbenchPlaceholdersTest {
    @Test
    void rateDropsDecimals() {
        assertEquals("60", WorkbenchPlaceholders.percent(60));
        assertEquals("61", WorkbenchPlaceholders.percent(61.9));
        assertEquals("58", WorkbenchPlaceholders.percent(0.58 * 100));
    }

    @Test
    void wholeSecondsHaveNoDecimals() {
        assertEquals("5", WorkbenchPlaceholders.seconds(5));
        assertEquals("4.5", WorkbenchPlaceholders.seconds(4.5));
    }
}
