package kr.shkworld.shktown.core.transit;

/** 탑승을 거절하는 이유. 거절하면 돈과 위치는 바뀌지 않는다. */
public enum Refusal {
    /** 이 수단을 쓸 수 없다 (요금 설정 오류). */
    MODE_UNAVAILABLE,
    /** 기절·도축장 세션 중 등 이용 불가 상태 (TRANSIT-REQ-006). */
    BLOCKED_STATE,
    /** 출발지나 도착지가 그 수단의 정류장·역이 아니다. */
    UNKNOWN_STATION,
    SAME_STATION,
    /** 버스: 두 정류장을 바로 오가는 노선이 없다. */
    NO_ROUTE,
    /** 버스·택시: 다른 섬으로 가지 않는다 (TRANSIT-REQ-061·065). */
    OTHER_ISLAND,
    /** 순환버스: 객실이 등록되지 않았다 (TRANSIT-REQ-058). */
    NO_CABIN,
    /** 잔액이 요금보다 적다 (TRANSIT-REQ-002). */
    INSUFFICIENT_FUNDS
}
