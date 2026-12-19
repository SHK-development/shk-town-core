package kr.shkworld.shktown.integration.ultimateshop;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** 편의점 재고 충전 주기 설정(store.refill-minutes): 값이 바뀌면 주기가 바뀌고, 범위 밖은 기본 20분 + 경고. */
class ShopRefillTest {
    @Test
    void displayedMinutesRoundUpAndNeverShowZero() {
        assertEquals(20, ShopRefill.displayedMinutes(20 * 1200), "배율 1.0은 설정 그대로");
        assertEquals(2, ShopRefill.displayedMinutes(2 * 1200), "알파 2분");
        assertEquals(1, ShopRefill.displayedMinutes(600), "30초는 1분으로 보인다 (0분 금지)");
        assertEquals(1, ShopRefill.displayedMinutes(1));
        assertEquals(3, ShopRefill.displayedMinutes(1201 + 1200), "나누어떨어지지 않으면 올림");
    }

    @Test
    void configuredMinutesAreUsedAndInvalidFallsBack() {
        var warnings = new ArrayList<String>();
        assertEquals(20, ShopRefill.minutes(ShopRefill.DEFAULT_MINUTES, warnings::add));
        assertEquals(45, ShopRefill.minutes(45, warnings::add), "설정을 바꾸면 주기가 바뀐다");
        assertTrue(warnings.isEmpty());
        assertEquals(20, ShopRefill.minutes(0, warnings::add), "0분(상한 무력화)은 거부");
        assertEquals(20, ShopRefill.minutes(-5, warnings::add));
        assertEquals(20, ShopRefill.minutes(1441, warnings::add));
        assertEquals(3, warnings.size());
    }
}
