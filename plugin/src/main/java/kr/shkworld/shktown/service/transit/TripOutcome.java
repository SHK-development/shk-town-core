package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.transit.BlockedState;
import kr.shkworld.shktown.core.transit.Refusal;
import kr.shkworld.shktown.core.transit.Station;

/** 한 번의 이용 요청 결과. 호출자(명령·이후 NPC/GUI)가 플레이어 안내와 로그를 정한다. */
public sealed interface TripOutcome {
    /** 이동 완료, 요금 확정. */
    record Arrived(Station to, long fare, java.util.UUID txId) implements TripOutcome {}

    /** 요금을 받기 전에 거절했다 (이용 불가 상태·잘못된 구간·잔액 부족). 돈·위치 변화 없음. */
    record Refused(Refusal reason, BlockedState state, long fare) implements TripOutcome {}

    /** 같은 플레이어의 이전 요청이 아직 처리 중이다. 아무것도 하지 않았다. */
    record Busy() implements TripOutcome {}

    /**
     * 같은 구간에 끝나지 않은 이전 거래(보류 포함)가 있어 운영진이 풀기 전에는 탈 수 없다. 아무것도 하지 않았다.
     * 진행 중 요청은 {@link Busy}가 먼저 막으므로 여기 오는 것은 보류·점검 대기 거래다.
     */
    record PendingEarlier(java.util.Optional<java.util.UUID> existing) implements TripOutcome {}

    /** 결제 확인을 쓸 수 없거나 의도 기록에 실패했다. 출금하지 않았다. 돈·위치 변화 없음. */
    record Unavailable() implements TripOutcome {}

    /** 요금은 빠졌으나 이동하지 못해 돌려줬다 (영수증 환불 확인). 플레이어는 출발 위치다. */
    record Refunded(String reason, long fare) implements TripOutcome {}

    /** 출금 여부 또는 환불을 확인하지 못해 거래를 보류했다. 운영진이 확인한다. */
    record Held(java.util.UUID txId) implements TripOutcome {}

    /** 결과를 기록하지 못했다 (거래가 INTENT로 남아 운영진이 확인한다). 이동했는지는 {@code moved}. */
    record RecordFailed(boolean moved, java.util.UUID txId) implements TripOutcome {}
}
