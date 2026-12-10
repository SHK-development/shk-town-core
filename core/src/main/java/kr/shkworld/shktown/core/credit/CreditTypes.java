package kr.shkworld.shktown.core.credit;

/** 크레딧(CD): 게임머니와 분리된 재화 (POLICIES-POL-003). 정수 단위이며 Core DB가 원장이다. */
public final class CreditTypes {
    private CreditTypes() {}

    public enum Kind {
        /** 지급 (충전 연동 전까지는 운영진 지급). */
        GRANT,
        /** 게임 안 사용. */
        SPEND,
        /** 운영진 회수·보정. */
        ADJUST
    }

    public enum Outcome { APPLIED, INSUFFICIENT, DUPLICATE }

    /** @param balance 처리 후(반영하지 않았으면 현재) 잔액 */
    public record Result(Outcome outcome, long balance) {
        public boolean applied() {
            return outcome == Outcome.APPLIED;
        }
    }

    public record Entry(long id, long delta, long balanceAfter, Kind kind, String refKey, String actor, String note,
                        long createdAt) {}
}
