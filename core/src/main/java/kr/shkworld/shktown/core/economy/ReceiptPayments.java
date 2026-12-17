package kr.shkworld.shktown.core.economy;

import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Core가 아는 유일한 영수증 출금 경계 (ECONOMY-DEC-001). Provider(MeowEco) 타입은 이 밖으로 나오지 않는다.
 *
 * <p>이 경계는 <b>관측 결과만</b> 돌려준다. 재시도, 환불, 자동 보정, 거래 취소·확정 판단을 하지 않는다.
 * 특히 {@link DebitOutcome#NOT_DEBITED}는 "출금 호출이 false였고 직후 같은 API 인스턴스로 조회한 영수증이 MISSING"
 * 이라는 관측일 뿐이다. 그것만으로 거래 취소가 안전하다고 보장하지 않는다. Provider·DB가 같은 대상인지, 같은 업무의
 * 진행 중인 중복 요청, 다른 자산(재료·라이선스) 변경 여부를 함께 본 <b>최종 취소 판단은 호출하는 서비스(S4)의 책임</b>이다.
 *
 * <p>환불({@link #refund})은 두 경우에만 쓴다: 송금의 입금 실패(bank.md BANK-REQ-005)와 119 응급구조 선결제 반환
 * (개발자 결정 2026-12-17, medical.md). 그 밖의 자산 복구는 운영진이 Provider 관리 기능으로 직접 한다 (economy.md 7.6).
 *
 * <p>구현은 Provider DB I/O를 동반하므로 호출 스레드를 막는다. 어느 스레드에서 부를지는 호출자가 정한다.
 */
public interface ReceiptPayments {
    /**
     * Provider API를 지금 얻을 수 있는지. 사전 검사용이며 <b>Provider DB 쓰기가 정상임을 보장하지 않는다</b>
     * (샌드박스에서 DB 장애 중에도 조회 API는 응답했다, economy.md 8.1). true여도 {@link #debit}은 UNKNOWN일 수 있다.
     */
    boolean available();

    /** 영수증 출금 후 같은 API 인스턴스로 영수증 상태를 조회해 판정한다. 판정표는 economy.md 8.5. */
    DebitResult debit(UUID player, String currency, BigDecimal amount, ReceiptReference reference);

    /**
     * 출금에 쓸 수 있는 잔액(동결 제외)을 출금과 같은 통화로 읽는다. 읽지 못하면 비어 있다. 비율로 금액을 정하는 출금
     * (사망 페널티)이 다른 통화 잔액을 보지 않게 한다. 기본 구현은 읽지 못함.
     */
    default java.util.Optional<BigDecimal> balance(UUID player, String currency) {
        return java.util.Optional.empty();
    }

    /** 영수증 상태 조회. 알 수 없는 값·예외·Provider 없음은 모두 UNAVAILABLE(조회 불가)이다. */
    ReceiptLookup lookup(UUID player, String currency, ReceiptReference reference);

    /**
     * 플레이어 간 송금 출금 (bank.md BANK-REQ-005). {@link #debit}과 판정이 같고, Provider가 송금할 수 없는 자금
     * (지원금 등)을 빼고 출금한다. 지원하지 않는 구현은 출금하지 않는다.
     */
    default DebitResult debitTransfer(UUID player, String currency, BigDecimal amount, ReceiptReference reference) {
        return new DebitResult(DebitOutcome.NOT_ATTEMPTED, null, "송금 출금을 지원하지 않음");
    }

    /**
     * 영수증 환불 요청. true는 Provider가 환불했다고 답한 것이고, false는 실패 또는 알 수 없음이다. 결과는 호출자가
     * {@link #lookup}(REFUNDED)으로 다시 확인한다. 지원하지 않는 구현은 false.
     */
    default boolean refund(UUID player, String currency, ReceiptReference reference) {
        return false;
    }

    enum DebitOutcome {
        /** 출금 true이고 직후 조회가 DEBITED. */
        DEBITED,
        /** 출금 false이고 직후 조회가 MISSING. 관측 결과이며 취소 판단은 호출자 책임 (클래스 설명 참조). */
        NOT_DEBITED,
        /** 그 밖의 모든 경우. 실행 여부 불명이므로 자동 처리하지 않는다 (보류 대상). */
        UNKNOWN,
        /** Provider API를 얻지 못해 출금을 호출하지 않았다. 처리 방법은 S4에서 정한다. */
        NOT_ATTEMPTED
    }

    /**
     * @param observed 직후 조회한 영수증 상태 (조회하지 않았으면 null). 이벤트의 receipt_state로 기록한다.
     * @param detail   기록용 요약 (Provider 원래 반환값, 예외 요약 등)
     */
    record DebitResult(DebitOutcome outcome, ReceiptState observed, String detail) {
        public DebitResult {
            Objects.requireNonNull(outcome, "outcome");
        }
    }

    /** @param raw Provider가 준 원래 문자열 (null 가능). 알 수 없는 값의 원문을 기록하기 위해 보존한다. */
    record ReceiptLookup(ReceiptState state, String raw) {
        public ReceiptLookup {
            Objects.requireNonNull(state, "state");
        }
    }

    /**
     * 영수증 reference. MeowEco에서 런타임 확인된 형식(1~128자, 영문·숫자·{@code -_:})만 허용한다.
     * 잘못된 reference는 Provider에서 false + UNAVAILABLE이 되어 장애와 구분되지 않으므로 호출 전에 거부한다 (8.3).
     */
    record ReceiptReference(String value) {
        private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9_:-]{1,128}");

        public ReceiptReference {
            if (value == null || !FORMAT.matcher(value).matches()) {
                throw new IllegalArgumentException("영수증 reference 형식이 올바르지 않습니다: " + value);
            }
        }

        /** 거래 ID = 영수증 reference (ECONOMY-DEC-005). 항상 소문자 UUID로 고정한다. */
        public static ReceiptReference of(UUID txId) {
            return new ReceiptReference(txId.toString().toLowerCase(Locale.ROOT));
        }
    }
}
