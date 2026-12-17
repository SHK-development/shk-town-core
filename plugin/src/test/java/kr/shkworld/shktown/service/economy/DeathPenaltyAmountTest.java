package kr.shkworld.shktown.service.economy;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 사망 페널티 금액: 잔액 × 비율, 원 단위 내림, 잔액을 넘지 않는다 (POL-048 개발자 결정 2026-12-16 ④). */
class DeathPenaltyAmountTest {
    private static BigDecimal amount(String balance, String percent) {
        return DeathPenaltyService.amount(new BigDecimal(balance), new BigDecimal(percent));
    }

    @Test
    void percentOfBalanceRoundedDown() {
        assertEquals(new BigDecimal("5000"), amount("100000", "5"));
        assertEquals(new BigDecimal("617"), amount("12345.67", "5"), "원 단위 내림");
        assertEquals(new BigDecimal("0"), amount("19", "5"), "1원 미만이면 0 (거래 없음)");
        assertEquals(new BigDecimal("100000"), amount("100000", "100"), "100%여도 잔액까지만");
    }

    @Test
    void nothingWhenBalanceIsZeroOrNegative() {
        assertEquals(BigDecimal.ZERO, amount("0", "5"));
        assertEquals(BigDecimal.ZERO, amount("-500", "5"));
        assertEquals(BigDecimal.ZERO, amount("100000", "0"));
    }
}
