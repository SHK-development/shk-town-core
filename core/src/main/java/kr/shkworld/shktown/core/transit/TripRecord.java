package kr.shkworld.shktown.core.transit;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * 교통 이용 한 건의 기록 (TRANSIT-REQ-097). 버스와 택시는 {@code id}가 경제 거래 ID와 같아 결제·환불·국고 귀속을 한 번에 대조할 수
 * 있다. 소멸액은 {@code fare - refunded - treasury}다.
 *
 * @param route    버스 노선. 다른 수단이면 빈 값
 * @param cell     배정한 택시 칸. 다른 수단이면 빈 값
 * @param distance 택시 요금을 매긴 거리(블록)
 * @param tickets  산 기차표 또는 쓴 기차표 수
 * @param fare     받은 금액. 거절했거나 표를 쓴 이용은 0
 */
public record TripRecord(UUID id, Kind kind, UUID playerId, String playerName, String route, String fromId, String toId,
                         String cell, int distance, int tickets, long fare, long refunded, long treasury, State state,
                         String reason, long requestedAt, OptionalLong boardedAt, OptionalLong endedAt) {
    public enum Kind {
        BUS("버스"), TAXI("일반 택시"), VIP_TAXI("VIP 택시"),
        /** 기차 탑승 (표 사용). */
        TRAIN("기차"),
        /** 기차표 구매. */
        TICKET("기차표 구매"),
        /** 정류장을 골라 바로 이동하는 2섬 임시 버스. */
        DIRECT_BUS("바로 이동 버스");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public static Kind of(TaxiKind kind) {
            return kind == TaxiKind.VIP ? VIP_TAXI : TAXI;
        }
    }

    /** 진행 상태. {@link #open}이 아니게 되면 다시 바뀌지 않는다. */
    public enum State {
        /** 신청하고 기다린다. */
        REQUESTED("대기"),
        /** 내부 공간에 탔다. */
        BOARDED("탑승"),
        COMPLETED("완료"),
        /** 이용자가 타기 전에 그만뒀다. */
        CANCELLED("취소"),
        /** 서버가 이동시키지 못해 돌려줬다. */
        FAILED("이동 실패"),
        /** 신청을 받지 않았다. 돈도 표도 움직이지 않았다. */
        REFUSED("거절"),
        /** 돌려줬는지 확인하지 못해 관리자 확인을 기다린다. */
        HELD("보류");

        private final String label;

        State(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public boolean open() {
            return this == REQUESTED || this == BOARDED;
        }
    }

    /** 새로 신청한 이용. */
    public static TripRecord requested(UUID id, Kind kind, UUID playerId, String playerName, String route, String fromId,
                                       String toId, String cell, int distance, long fare, long now) {
        return new TripRecord(id, kind, playerId, playerName, route, fromId, toId, cell, distance, 0, fare, 0, 0,
                State.REQUESTED, "", now, OptionalLong.empty(), OptionalLong.empty());
    }

    /** 받지 않은 신청. */
    public TripRecord refused(String why) {
        return new TripRecord(id, kind, playerId, playerName, route, fromId, toId, "", distance, tickets, 0, 0, 0,
                State.REFUSED, why, requestedAt, OptionalLong.empty(), OptionalLong.of(requestedAt));
    }

    /** 배정한 택시 칸을 적는다. */
    public TripRecord withCell(String assigned) {
        return new TripRecord(id, kind, playerId, playerName, route, fromId, toId, assigned, distance, tickets, fare, refunded,
                treasury, state, reason, requestedAt, boardedAt, endedAt);
    }

    /** 쓰거나 산 기차표 수를 적는다. */
    public TripRecord withTickets(int count) {
        return new TripRecord(id, kind, playerId, playerName, route, fromId, toId, cell, distance, count, fare, refunded,
                treasury, state, reason, requestedAt, boardedAt, endedAt);
    }

    /** 이 이용으로 소멸한 금액. 끝나지 않았으면 없다. */
    public Optional<Long> burned() {
        return state.open() || state == State.HELD ? Optional.empty() : Optional.of(fare - refunded - treasury);
    }
}
