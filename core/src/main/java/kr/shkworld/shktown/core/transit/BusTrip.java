package kr.shkworld.shktown.core.transit;

import java.util.Optional;

/**
 * 승객 한 명의 탑승. 어디서 내릴지만 다루고 Bukkit에 의존하지 않는다. 요금 한 번에 최대 한 바퀴다: 탄 정류장으로 돌아오면
 * 목적지와 상관없이 내린다.
 */
public final class BusTrip {
    /** 새 정류장에 도착했다. {@code alight}면 여기서 내린다. */
    public record Arrival(String stopId, boolean alight) {
    }

    private final BusRoute route;
    private final BusSchedule schedule;
    private final long boardedLeg;
    /** 도착 처리를 마친 마지막 구간. */
    private long leg;
    private String destination;
    private boolean bell;

    public BusTrip(BusRoute route, long boardedLeg, String destination) {
        this.route = route;
        this.schedule = new BusSchedule(route);
        this.boardedLeg = boardedLeg;
        this.leg = boardedLeg;
        this.destination = destination;
    }

    public BusRoute route() {
        return route;
    }

    public String destination() {
        return destination;
    }

    /** 하차 벨을 눌러 다음 정류장에서 내리는가. */
    public boolean bell() {
        return bell;
    }

    public String currentStop() {
        return schedule.stopOf(leg);
    }

    public String nextStop() {
        return schedule.stopOf(leg + 1);
    }

    public BusSchedule.Phase phase(long tick) {
        return schedule.at(tick);
    }

    /** 다음 도착 하나를 처리한다. 틱이 밀려 여러 정류장을 지났으면 부를 때마다 하나씩, 빠짐없이 돌려준다. */
    public Optional<Arrival> advance(long tick) {
        if (schedule.at(tick).leg() <= leg) {
            return Optional.empty();
        }
        leg++;
        var stop = schedule.stopOf(leg);
        return Optional.of(new Arrival(stop, bell || stop.equals(destination) || leg >= boardedLeg + schedule.lap()));
    }

    /** 탄 정류장을 떠난 뒤 정차 중이라 바로 내릴 수 있는가. */
    public boolean canAlightNow(long tick) {
        var now = schedule.at(tick);
        return now.stopped() && now.leg() == leg && leg > boardedLeg;
    }

    /** 하차 벨을 누르거나 취소한다. @return 누른 상태면 true */
    public boolean toggleBell() {
        bell = !bell;
        return bell;
    }

    /** 내릴 곳을 바꾼다. 노선에 없거나 이번 한 바퀴에서 이미 지났으면 바꾸지 않고 false. */
    public boolean redirect(String stopId) {
        long next = schedule.nextLeg(leg + 1, stopId);
        if (next < 0 || next > boardedLeg + schedule.lap()) {
            return false;
        }
        destination = stopId;
        bell = false;
        return true;
    }
}
