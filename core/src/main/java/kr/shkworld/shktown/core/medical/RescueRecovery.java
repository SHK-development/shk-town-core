package kr.shkworld.shktown.core.medical;

import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;

import java.util.Collection;

/**
 * 서버가 꺼졌을 때 남은 119 선결제를 다음 기동 때 어떻게 닫을지 (medical.md MEDICAL-REQ-008, 개발자 결정 2026-12-17:
 * 크래시·정지 뒤 미종료 선결제는 낸 사람에게 환불, 확인되지 않으면 보류해 관리자가 확인).
 *
 * <p>원칙은 이중 지급 방지다. 구급대원 지급을 시작한 흔적({@value #PAYOUT_START})이 있으면 지급 여부를 알 수 없으므로
 * 환불하지 않고 보류한다. 영수증 조회가 안 되면 아무것도 하지 않고 다음 기동 때 다시 본다.
 */
public final class RescueRecovery {
    /** 구조 성공 정산에서 구급대원 입금 직전에 남기는 이벤트. */
    public static final String PAYOUT_START = "PAYOUT_START";
    /** 선결제 출금 결과 이벤트. */
    public static final String DEBIT_RESULT = "DEBIT_RESULT";

    public static final String HOLD_PAYOUT_UNKNOWN = "RESCUE_PAYOUT_UNKNOWN";
    public static final String HOLD_RECEIPT_MISSING = "RESCUE_RECEIPT_MISSING";

    public sealed interface Action {
        /** 영수증 환불 후 취소로 닫는다 (환불이 확인되지 않으면 호출자가 보류). */
        record Refund() implements Action {}

        /** 이미 환불돼 있다. 환불을 다시 부르지 않고 취소로 닫는다. */
        record AlreadyRefunded() implements Action {}

        /** 출금된 적이 없다. 취소로 닫는다. */
        record Cancel() implements Action {}

        record Hold(String reason) implements Action {}

        /** 영수증을 조회할 수 없다. 이번에는 건드리지 않는다. */
        record Skip() implements Action {}
    }

    private RescueRecovery() {
    }

    /**
     * @param eventTypes 거래 이벤트 종류 (INTENT, DEBIT_RESULT, PAYOUT_START …)
     * @param receipt    지금 조회한 선결제 영수증 상태
     */
    public static Action decide(Collection<String> eventTypes, ReceiptState receipt) {
        if (eventTypes.contains(PAYOUT_START)) {
            return new Action.Hold(HOLD_PAYOUT_UNKNOWN);
        }
        return switch (receipt) {
            case UNAVAILABLE -> new Action.Skip();
            case REFUNDED -> new Action.AlreadyRefunded();
            case DEBITED -> new Action.Refund();
            // 출금 결과를 기록했는데 영수증이 없다: Provider 저장소 이상일 수 있어 자동으로 닫지 않는다.
            case MISSING -> eventTypes.contains(DEBIT_RESULT) ? new Action.Hold(HOLD_RECEIPT_MISSING) : new Action.Cancel();
        };
    }
}
