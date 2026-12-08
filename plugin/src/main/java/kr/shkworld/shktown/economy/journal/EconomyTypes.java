package kr.shkworld.shktown.economy.journal;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

/** 경제 거래 저장소의 값 타입. 열거 값은 DB CHECK 제약과 같은 집합이다. */
public final class EconomyTypes {
    private EconomyTypes() {}

    public enum TransactionState {
        INTENT, CONFIRMED, CANCELLED;

        public boolean terminal() {
            return this != INTENT;
        }
    }

    public enum ActorType {
        PLAYER, SYSTEM, ADMIN, CONSOLE;

        boolean requiresUuid() {
            return this == PLAYER || this == ADMIN;
        }
    }

    public enum Outcome { OK, FAILED, UNKNOWN, INFO }

    public enum ReceiptState { MISSING, DEBITED, REFUNDED, UNAVAILABLE }

    /** 새 거래 요청. tx_id는 MeowEco 영수증 reference로도 쓰인다 (소문자 UUID). */
    public record NewTransaction(UUID txId, String txType, UUID playerId, String scopeKey,
                                 String currency, BigDecimal amount, String params) {
        public NewTransaction {
            Objects.requireNonNull(txId, "txId");
            Objects.requireNonNull(playerId, "playerId");
            requireText(txType, "txType");
            requireText(scopeKey, "scopeKey");
            Objects.requireNonNull(params, "params");
            if ((currency == null) != (amount == null)) {
                throw new IllegalArgumentException("currency와 amount는 함께 있거나 함께 없어야 합니다.");
            }
            if (amount != null && amount.signum() < 0) {
                throw new IllegalArgumentException("amount는 0 이상이어야 합니다.");
            }
        }

        /** 미완료 거래 동안만 유일한 업무 키 (economy.md 7.7.4). */
        public String dedupeKey() {
            return playerId + ":" + txType + ":" + scopeKey;
        }
    }

    /** 기록할 이벤트. from/to 상태와 순번은 저장소가 채운다 (호출자가 임의로 정하지 못하게). */
    public record Event(String eventType, ActorType actorType, UUID actorId, Outcome outcome,
                        ReceiptState receiptState, BigDecimal balanceBefore, BigDecimal balanceAfter,
                        String note) {
        public Event {
            requireText(eventType, "eventType");
            Objects.requireNonNull(actorType, "actorType");
            Objects.requireNonNull(outcome, "outcome");
            if (actorType.requiresUuid() == (actorId == null)) {
                throw new IllegalArgumentException(actorType + " 행위자의 UUID 유무가 올바르지 않습니다.");
            }
        }

        public static Event system(String eventType, Outcome outcome, ReceiptState receiptState, String note) {
            return new Event(eventType, ActorType.SYSTEM, null, outcome, receiptState, null, null, note);
        }
    }

    /** 상태 전이 종류. INTENT에서만 출발할 수 있다 (종료 상태는 다시 열지 않는다). */
    public sealed interface Change {
        /** 상태 유지, 이벤트만 추가 (예: 외부 작업 결과 기록, 점검). */
        record Append() implements Change {}

        /** INTENT 유지 + 보류 사유 설정 (T4). */
        record Hold(String reason) implements Change {
            public Hold {
                requireText(reason, "reason");
            }
        }

        /** 종료 상태로 전이 (T2, T3, T5, T6, T7). dedupe_key와 hold_reason은 비운다. */
        record Close(TransactionState to) implements Change {
            public Close {
                if (to == null || !to.terminal()) {
                    throw new IllegalArgumentException("Close는 CONFIRMED 또는 CANCELLED로만 전이합니다.");
                }
            }
        }
    }

    public record TransactionRow(UUID txId, String txType, UUID playerId, String scopeKey, String currency,
                                 BigDecimal amount, String params, TransactionState state, String holdReason,
                                 String dedupeKey, int lastSeq, LocalDateTime createdAt, LocalDateTime updatedAt) {}

    public record EventRow(UUID txId, int seq, String eventType, TransactionState fromState,
                           TransactionState toState, ActorType actorType, UUID actorId, Outcome outcome,
                           ReceiptState receiptState, BigDecimal balanceBefore, BigDecimal balanceAfter,
                           String note, LocalDateTime createdAt) {}

    public enum IssueKind { SEQUENCE_GAP, STATE_EVENT_MISMATCH, STALE_INTENT }

    public record Issue(UUID txId, IssueKind kind, String detail) {}

    static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + "가 비어 있습니다.");
        }
    }
}
