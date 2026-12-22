package kr.shkworld.shktown.core.transit;

import java.util.Optional;

/**
 * 승객 한 명의 탑승. 어디서 내릴지만 다루고 Bukkit에 의존하지 않는다. 하차벨을 누르거나 내릴 곳을 예약하지 않으면 계속 타고
 * 있는다 (TRANSIT-REQ-059·060).
 */
public final class BusTrip {
    /** 새 정류장에 도착했다. {@code alight}면 여기서 내린다. */
    public record Arrival(String stopId, boolean alight) {
    }

    private final BusRoute route;
    private final BusSchedule schedule;
    /** 도착 처리를 마친 마지막 구간. */
    private long leg;
    private String destination = "";
    private boolean bell;

    /** @param boardedLeg 버스가 서 있을 때 탄 구간 */
    public BusTrip(BusRoute route, long boardedLeg) {
        this.route = route;
        this.schedule = new BusSchedule(route);
        this.leg = boardedLeg;
    }

    public BusRoute route() {
        return route;
    }

    /** 내리기로 예약한 정류장. 없으면 빈 값. */
    public String destination() {
        return destination;
    }

    /** 하차벨을 눌러 다음 정류장에서 내리는가. */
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
        var stop = currentStop();
        return Optional.of(new Arrival(stop, bell || stop.equals(destination)));
    }

    /**
     * 하차벨을 누른다. 한 번 누르면 취소되지 않는다.
     *
     * @return true면 정차 중이라 지금 이 정류장({@link #currentStop})에서 내린다. false면 다음 도착 때 내린다
     */
    public boolean ring(long tick) {
        var now = schedule.at(tick);
        if (now.stopped() && now.leg() == leg) {
            return true;
        }
        bell = true;
        return false;
    }

    /** 이번 정류장에서 내리지 못했을 때 다음 정류장에서 다시 내리게 한다. */
    public void alightAtNextStop() {
        bell = true;
    }

    /** 내릴 정류장을 예약한다. 예약한 정류장을 다시 고르면 취소한다. @return 노선에 없는 정류장이면 바꾸지 않고 false */
    public boolean reserve(String stopId) {
        if (!route.serves(stopId)) {
            return false;
        }
        destination = stopId.equals(destination) ? "" : stopId;
        return true;
    }
}
