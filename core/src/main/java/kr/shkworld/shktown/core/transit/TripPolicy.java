package kr.shkworld.shktown.core.transit;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;

/**
 * 탑승 판정 (TRANSIT-REQ-001~003·006·011·012·021). Bukkit과 돈에 의존하지 않는다. 판정 순서는 이용 불가 상태 → 수단 →
 * 정류장 → 같은 정류장 → 노선이다. 라이센스는 묻지 않는다 (모든 유저, REQ-001).
 */
public final class TripPolicy {
    private final TransitConfig config;

    public TripPolicy(TransitConfig config) {
        this.config = config;
    }

    /** @param active 지금 플레이어가 놓인 상태 (이 중 설정이 막는 상태가 있으면 거절) */
    public TripDecision decide(TransitMode mode, String fromId, String toId, Set<BlockedState> active) {
        for (var state : active) {
            if (config.blocked().contains(state)) {
                return new TripDecision.Refused(Refusal.BLOCKED_STATE, state);
            }
        }
        var fare = config.fare(mode);
        if (fare.isEmpty()) {
            return new TripDecision.Refused(Refusal.MODE_UNAVAILABLE);
        }
        var network = config.network();
        var from = network.station(mode, fromId);
        var to = network.station(mode, toId);
        if (from.isEmpty() || to.isEmpty()) {
            return new TripDecision.Refused(Refusal.UNKNOWN_STATION);
        }
        if (from.get().id().equals(to.get().id())) {
            return new TripDecision.Refused(Refusal.SAME_STATION);
        }
        if (mode == TransitMode.BUS && !network.sharesRoute(from.get().id(), to.get().id())) {
            return new TripDecision.Refused(Refusal.NO_ROUTE);
        }
        return new TripDecision.Accepted(mode, fare.get(), from.get(), to.get());
    }

    /**
     * 잔액이 요금보다 적은가. 잔액을 읽지 못했으면(비어 있음) 부족하다고 단정하지 않고 출금에 맡긴다 (출금이 거절되면
     * 그때 부족으로 취소된다). 부족하면 차감하지 않는다 (REQ-002).
     */
    public static Optional<Refusal> fundsCheck(long fare, Optional<BigDecimal> balance) {
        return balance.isPresent() && balance.get().compareTo(BigDecimal.valueOf(fare)) < 0
                ? Optional.of(Refusal.INSUFFICIENT_FUNDS) : Optional.empty();
    }
}
