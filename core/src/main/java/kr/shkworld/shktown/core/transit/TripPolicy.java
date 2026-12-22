package kr.shkworld.shktown.core.transit;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * 탑승 판정 (TRANSIT-REQ-001~003·006·011·012·021). Bukkit과 돈에 의존하지 않는다. 판정 순서는 이용 불가 상태 → 수단 →
 * 정류장 → 같은 정류장 → 노선이다. 라이센스는 묻지 않는다 (모든 유저, REQ-001).
 */
public final class TripPolicy {
    private final TransitConfig config;
    private final Function<Set<String>, List<Station>> taxiExtras;

    /**
     * @param taxiExtras 택시 목적지 중 transit.yml에 없는 분류(공공기관 등)를 가져오는 함수 ({@link TransitOptions#destinations}).
     *                   목록·판정·결제가 같은 목적지를 보도록 모든 호출자가 같은 함수를 넘긴다 (인자 없는 생성자를 두지 않는 이유)
     */
    public TripPolicy(TransitConfig config, Function<Set<String>, List<Station>> taxiExtras) {
        this.config = config;
        this.taxiExtras = taxiExtras;
    }

    /** @param active 지금 플레이어가 놓인 상태 (이 중 설정이 막는 상태가 있으면 거절) */
    public TripDecision decide(TransitMode mode, String fromId, String toId, Set<BlockedState> active) {
        for (var state : active) {
            if (config.blocked().contains(state)) {
                return new TripDecision.Refused(Refusal.BLOCKED_STATE, state);
            }
        }
        if (mode == TransitMode.TAXI) {
            return decideTaxi(fromId, toId);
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
        // 버스는 섬(월드) 간 이동을 하지 않는다 (POL-104). 설정 읽기에서 이미 걸러지지만 판정에서도 막는다.
        if (mode == TransitMode.BUS && (!from.get().world().equals(to.get().world())
                || !network.sharesRoute(from.get().id(), to.get().id()))) {
            return new TripDecision.Refused(Refusal.NO_ROUTE);
        }
        var price = mode == TransitMode.BUS ? config.busFare(from.get().id(), to.get().id()) : fare;
        return new TripDecision.Accepted(mode, price.orElseThrow(), from.get(), to.get());
    }

    /** 택시: 출발은 승강장, 도착은 승강장·정류장·역·설정한 분류의 목적지이고, 요금은 구간 거리로 계산한다. */
    private TripDecision decideTaxi(String fromId, String toId) {
        var from = config.network().station(TransitMode.TAXI, fromId);
        if (from.isEmpty()) {
            return new TripDecision.Refused(Refusal.UNKNOWN_STATION);
        }
        if (from.get().id().equals(TransitNetwork.key(toId))) {
            return new TripDecision.Refused(Refusal.SAME_STATION);
        }
        var key = TransitNetwork.key(toId);
        for (var option : TransitOptions.destinations(config, from.get(), taxiExtras)) {
            if (TransitNetwork.key(option.station().id()).equals(key)) {
                return new TripDecision.Accepted(TransitMode.TAXI, option.fare().orElseThrow(), from.get(), option.station());
            }
        }
        return new TripDecision.Refused(Refusal.UNKNOWN_STATION);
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
