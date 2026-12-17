package kr.shkworld.shktown.core.transit;

/** 탑승을 거절하는 이유. 거절하면 돈과 위치는 바뀌지 않는다. */
public enum Refusal {
    /** 이 수단을 쓸 수 없다 (요금 설정 오류 또는 택시처럼 이동 흐름이 아직 없음). */
    MODE_UNAVAILABLE,
    /** 기절·도축장 세션 중 등 이용 불가 상태 (TRANSIT-REQ-006). */
    BLOCKED_STATE,
    /** 출발지나 도착지가 그 수단의 정류장·역이 아니다. */
    UNKNOWN_STATION,
    SAME_STATION,
    /** 버스: 두 정류장을 함께 지나는 노선이 없다. */
    NO_ROUTE,
    /** 잔액이 요금보다 적다 (TRANSIT-REQ-002). */
    INSUFFICIENT_FUNDS
}
