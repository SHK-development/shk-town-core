package kr.shkworld.shktown.core.transit;

import java.math.BigDecimal;
import java.util.Arrays;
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
        var state = blocked(active);
        if (state.isPresent()) {
            return state.get();
        }
        if (mode == TransitMode.TRAIN) {
            return new TripDecision.Refused(Refusal.MODE_UNAVAILABLE); // 표로 탄다 (TrainLine)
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
        if (mode == TransitMode.BUS && !from.get().island().equals(to.get().island())) {
            return new TripDecision.Refused(Refusal.OTHER_ISLAND);
        }
        if (mode == TransitMode.BUS && network.directRoutes(from.get().id(), to.get().id()).isEmpty()) {
            return new TripDecision.Refused(Refusal.NO_ROUTE);
        }
        var price = mode == TransitMode.BUS ? config.busFare(from.get().id(), to.get().id()) : fare;
        return new TripDecision.Accepted(mode, price.orElseThrow(), from.get(), to.get());
    }

    /**
     * 시간표로 도는 버스에 탈 때의 판정 (TRANSIT-REQ-057·058). 버스가 지금 서 있는지는 호출하는 쪽이 본다. 받아들이면
     * {@code to}는 객실이다.
     */
    public TripDecision decideBoarding(BusRoute route, String stopId, Set<BlockedState> active) {
        var state = blocked(active);
        if (state.isPresent()) {
            return state.get();
        }
        var fare = route.fare().or(config::busFare);
        if (fare.isEmpty()) {
            return new TripDecision.Refused(Refusal.MODE_UNAVAILABLE);
        }
        var stop = config.network().station(TransitMode.BUS, stopId);
        if (stop.isEmpty() || !route.serves(stop.get().id())) {
            return new TripDecision.Refused(Refusal.UNKNOWN_STATION);
        }
        return route.cabin().<TripDecision>map(cabin -> new TripDecision.Accepted(TransitMode.BUS, fare.get(), stop.get(),
                cabin.spot())).orElseGet(() -> new TripDecision.Refused(Refusal.NO_CABIN));
    }

    /** 지금 상태 때문에 이용할 수 없으면 그 까닭. */
    public Optional<TripDecision.Refused> blocked(Set<BlockedState> active) {
        return active.stream().filter(config.blocked()::contains).findFirst()
                .map(state -> new TripDecision.Refused(Refusal.BLOCKED_STATE, state));
    }

    /** 택시: 출발은 승강장, 도착은 승강장·정류장·역이고, 요금은 구간 거리로 계산한다. */
    private TripDecision decideTaxi(String fromId, String toId) {
        var from = config.network().station(TransitMode.TAXI, fromId);
        if (from.isEmpty()) {
            return new TripDecision.Refused(Refusal.UNKNOWN_STATION);
        }
        if (from.get().id().equals(TransitNetwork.key(toId))) {
            return new TripDecision.Refused(Refusal.SAME_STATION);
        }
        var key = TransitNetwork.key(toId);
        for (var option : TransitOptions.destinations(config, from.get())) {
            if (TransitNetwork.key(option.station().id()).equals(key)) {
                return new TripDecision.Accepted(TransitMode.TAXI, option.fare().orElseThrow(), from.get(), option.station());
            }
        }
        boolean elsewhere = Arrays.stream(TransitMode.values()).flatMap(mode -> config.network().station(mode, key).stream())
                .anyMatch(station -> !station.island().equals(from.get().island()));
        return new TripDecision.Refused(elsewhere ? Refusal.OTHER_ISLAND : Refusal.UNKNOWN_STATION);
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
