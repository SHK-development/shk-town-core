package kr.shkworld.shktown.integration.ultimateshop;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** 편의점 재고 충전 주기 설정(store.refill-minutes): 값이 바뀌면 주기가 바뀌고, 범위 밖은 기본 20분 + 경고. */
class ShopRefillTest {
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
