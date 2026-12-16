package kr.shkworld.shktown.listener.cityhall;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 도움 요청 목록 쪽 수 (POL-090 OPEN-029): 한 쪽 45명, 최대 50건이면 2쪽. */
class CityHallHelpTest {
    @Test
    void pageCount() {
        assertEquals(45, CityHallHelp.PAGE);
        assertEquals(1, CityHallHelp.pages(0));
        assertEquals(1, CityHallHelp.pages(45));
        assertEquals(2, CityHallHelp.pages(46));
        assertEquals(2, CityHallHelp.pages(50));
    }
}
