package kr.shkworld.shktown.core.treasury;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 국고·기관 예산 계정의 값 타입 (S14). 계정은 Core DB의 장부이며 MeowEco 잔액과 별개다:
 * 플레이어에게서 실제로 출금된 돈(거래세·이용료·수수료 등)이 들어오고, 급여·공금은 지급이 확인된 만큼만 나간다.
 * 금액은 원 단위 정수다 (소수 세금은 호출자가 내림해 넘긴다).
 */
public final class TreasuryTypes {
    /** 국고 계정 ID. 항상 존재한다. */
    public static final String STATE = "treasury";
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,31}");

    private TreasuryTypes() {}

    /** 계정 ID는 소문자·숫자·밑줄·하이픈, 1~32자. 명령·설정·로그에 그대로 쓰므로 모양을 제한한다. */
    public static String requireAccountId(String id) {
        Objects.requireNonNull(id, "id");
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("계정 ID는 소문자·숫자·_·- 1~32자여야 합니다: " + id);
        }
        return id;
    }

    public static boolean validAccountId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    /** 이번 변경으로 잔액이 기준 이하로 내려갔는지. 이미 기준 이하였다면 false (알림 반복 방지). */
    public static boolean crossedBelow(long before, long after, long threshold) {
        return before > threshold && after <= threshold;
    }

    /** 장부 항목 종류. */
    public enum Kind {
        /** 수입: 세금·이용료·수수료·기부 */
        DEPOSIT,
        /** 지출: 급여·공금·수리비 */
        WITHDRAW,
        /** 계정 간 이체의 보내는 쪽 */
        TRANSFER_OUT,
        /** 계정 간 이체의 받는 쪽 */
        TRANSFER_IN,
        /** 운영진 보정 (사유 필수) */
        ADJUST
    }

    public enum Outcome {
        APPLIED,
        /** 같은 참조(ref_key)가 이미 반영돼 아무것도 하지 않았다 (멱등). */
        DUPLICATE,
        NO_ACCOUNT
    }

    public record Result(Outcome outcome, long balanceAfter) {
        public boolean applied() {
            return outcome == Outcome.APPLIED;
        }
    }

    public record Account(String id, String name, long balance) {}

    public record Entry(long id, String accountId, long delta, long balanceAfter, Kind kind, String refKey, String actor,
                        String note, long createdAt) {}
}
