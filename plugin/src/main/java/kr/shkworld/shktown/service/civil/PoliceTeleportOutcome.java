package kr.shkworld.shktown.service.civil;

import kr.shkworld.shktown.core.civil.PoliceTeleport;
import kr.shkworld.shktown.core.transit.BlockedState;

import java.util.Optional;
import java.util.UUID;

/** 경찰 이동 한 번의 결과. 명령과 이후 UI가 같은 문구를 쓰도록 {@link PoliceTeleportMessages}가 문구로 바꾼다. */
public sealed interface PoliceTeleportOutcome {
    /** 이동 완료, 이용료 확정. */
    record Arrived(PoliceTeleport.Place to, long fee, UUID txId) implements PoliceTeleportOutcome {}

    /** 이용료를 받기 전에 거절했다. 돈·위치 변화 없음. {@code state}는 이용 불가 상태일 때만 있다. */
    record Refused(PoliceTeleport.Refusal reason, BlockedState state, long fee) implements PoliceTeleportOutcome {}

    /** 잔액이 이용료보다 적다. 돈·위치 변화 없음. */
    record InsufficientFunds(long fee) implements PoliceTeleportOutcome {}

    /** 같은 플레이어의 이전 요청이 아직 처리 중이다. 아무것도 하지 않았다. */
    record Busy() implements PoliceTeleportOutcome {}

    /** 같은 구간에 끝나지 않은 이전 거래(보류 포함)가 있어 운영진이 풀기 전에는 쓸 수 없다. */
    record PendingEarlier(Optional<UUID> existing) implements PoliceTeleportOutcome {}

    /** 결제 확인을 쓸 수 없거나 의도 기록에 실패했다. 출금하지 않았다. */
    record Unavailable() implements PoliceTeleportOutcome {}

    /** 이용료는 빠졌으나 이동하지 못해 돌려줬다. 플레이어는 출발 위치다. */
    record Refunded(String reason, long fee) implements PoliceTeleportOutcome {}

    /** 출금 여부 또는 환불을 확인하지 못해 거래를 보류했다. 운영진이 확인한다. */
    record Held(UUID txId) implements PoliceTeleportOutcome {}

    /** 결과를 기록하지 못했다 (거래가 INTENT로 남아 운영진이 확인한다). 이동했는지는 {@code moved}. */
    record RecordFailed(boolean moved, UUID txId) implements PoliceTeleportOutcome {}
}
