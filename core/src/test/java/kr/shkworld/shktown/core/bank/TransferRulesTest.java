package kr.shkworld.shktown.core.bank;

import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 송금 한도·수수료 판정 (BANK-REQ-002·004). */
class TransferRulesTest {
    private final TransferRules free = new TransferRules(1_000_000, 5_000_000, BigDecimal.ZERO, 0, 0);

    @Test
    void limitsAreInclusive() {
        assertEquals(Optional.empty(), free.check(1_000_000, 4_000_000), "1회 한도와 1일 한도 딱 맞음");
        assertEquals(Optional.of(TransferRules.Refusal.OVER_ONCE), free.check(1_000_001, 0));
        assertEquals(Optional.of(TransferRules.Refusal.OVER_DAY), free.check(1, 5_000_000));
        assertEquals(Optional.of(TransferRules.Refusal.NOT_POSITIVE), free.check(0, 0));
        assertEquals(Optional.of(TransferRules.Refusal.NOT_POSITIVE), free.check(-5, 0));
    }

    @Test
    void feeFloorsAndClamps() {
        assertEquals(0, free.fee(999_999));
        var paid = new TransferRules(1_000_000, 5_000_000, new BigDecimal("1.5"), 100, 5_000);
        assertEquals(100, paid.fee(1_000), "최소 수수료");
        assertEquals(1_500, paid.fee(100_000));
        assertEquals(1_499, paid.fee(99_999), "원 미만 버림");
        assertEquals(5_000, paid.fee(1_000_000), "최대 수수료");
    }

    @Test
    void parsesOnlyPlainPositiveIntegers() {
        assertEquals(Optional.of(1_000L), TransferRules.parseAmount("1,000"));
        assertEquals(Optional.of(50L), TransferRules.parseAmount(" 50 "));
        assertEquals(Optional.empty(), TransferRules.parseAmount("-5"));
        assertEquals(Optional.empty(), TransferRules.parseAmount("1.5"));
        assertEquals(Optional.empty(), TransferRules.parseAmount("1e3"));
        assertEquals(Optional.empty(), TransferRules.parseAmount("9999999999999999"));
    }

    @Test
    void readsAmountsTheWayPlayersWriteThem() {
        for (var text : new String[] {"5000", "5,000", "5 000", "5000원", "5,000원", "5000 원", " 5000  원 "}) {
            assertEquals(Optional.of(5_000L), TransferRules.parseAmount(text), text);
        }
        assertEquals(Optional.of(1_250_000L), TransferRules.parseAmount("1,250,000 원"));
    }

    /** 붙여 읽으면 적은 사람의 뜻과 다른 금액이 될 수 있는 것은 거절한다. */
    @Test
    void neverGuessesAnUnclearAmount() {
        for (var text : new String[] {"", "원", "1 50", "5 0", "50,00", "1,0000", "5000 1", "홍길동 5000", "5000 홍길동", "5만", "5000원원", "5000 won"}) {
            assertEquals(Optional.empty(), TransferRules.parseAmount(text), text);
        }
    }

    @Test
    void rejectsBadSettings() {
        assertThrows(IllegalArgumentException.class, () -> new TransferRules(0, 1, BigDecimal.ZERO, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new TransferRules(10, 5, BigDecimal.ZERO, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new TransferRules(1, 1, new BigDecimal("-1"), 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new TransferRules(1, 1, BigDecimal.ONE, 10, 5));
    }
}
