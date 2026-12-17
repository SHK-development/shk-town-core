package kr.shkworld.shktown.core.transit;

/** 탑승 요청의 판정 결과. 돈이나 위치를 건드리기 전의 순수한 판단이다. */
public sealed interface TripDecision {
    /** 탈 수 있다. {@code fare}는 한 번만 차감할 금액(원)이다. */
    record Accepted(TransitMode mode, long fare, Station from, Station to) implements TripDecision {}

    record Refused(Refusal reason, BlockedState state) implements TripDecision {
        public Refused(Refusal reason) {
            this(reason, null);
        }
    }
}
