package kr.shkworld.shktown.core.medical;

import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.medical.RescueRecovery.Action;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 기동 복구 판정: 지급을 시작했으면 절대 환불하지 않고, 출금이 남아 있으면 환불, 조회 불가면 건드리지 않는다. */
class RescueRecoveryTest {
    private static final List<String> ESCROWED = List.of("INTENT", RescueRecovery.DEBIT_RESULT);

    @Test
    void escrowedPrepaymentIsRefunded() {
        assertEquals(new Action.Refund(), RescueRecovery.decide(ESCROWED, ReceiptState.DEBITED));
    }

    @Test
    void crashBetweenDebitAndRecordingIsStillRefunded() {
        // 출금은 됐지만 결과 이벤트를 쓰기 전에 꺼졌다
        assertEquals(new Action.Refund(), RescueRecovery.decide(List.of("INTENT"), ReceiptState.DEBITED));
        assertEquals(new Action.Cancel(), RescueRecovery.decide(List.of("INTENT"), ReceiptState.MISSING));
    }

    @Test
    void startedPayoutIsNeverRefunded() {
        var events = List.of("INTENT", RescueRecovery.DEBIT_RESULT, RescueRecovery.PAYOUT_START);
        for (var receipt : ReceiptState.values()) {
            assertEquals(new Action.Hold(RescueRecovery.HOLD_PAYOUT_UNKNOWN), RescueRecovery.decide(events, receipt),
                    receipt.name());
        }
    }

    @Test
    void refundedReceiptIsNotRefundedAgain() {
        assertEquals(new Action.AlreadyRefunded(), RescueRecovery.decide(ESCROWED, ReceiptState.REFUNDED));
    }

    @Test
    void missingReceiptAfterRecordedDebitIsHeld() {
        assertEquals(new Action.Hold(RescueRecovery.HOLD_RECEIPT_MISSING),
                RescueRecovery.decide(ESCROWED, ReceiptState.MISSING));
    }

    @Test
    void unavailableProviderChangesNothing() {
        assertEquals(new Action.Skip(), RescueRecovery.decide(ESCROWED, ReceiptState.UNAVAILABLE));
    }
}
