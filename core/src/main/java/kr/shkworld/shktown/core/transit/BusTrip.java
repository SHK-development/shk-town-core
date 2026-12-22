package kr.shkworld.shktown.core.transit;

import java.util.Optional;

/**
 * 승객 한 명의 탑승. 어디서 내릴지만 다루고 Bukkit에 의존하지 않는다. 하차벨을 누르거나 내릴 곳을 예약하지 않으면 계속 타고
 * 있다가, 종점({@link Hub})에 정한 횟수만큼 도착하면 내린다 (TRANSIT-REQ-083·084).
 */
public final class BusTrip {
    /**
     * 종점. 탄 순간은 세지 않는다.
     *
     * @param stopId      비어 있으면 횟수 제한이 없다
     * @param warnVisits  이만큼 도착하면 다음 도착 때 내린다고 알린다
     * @param forceVisits 이만큼 도착하면 예약과 상관없이 내린다
     */
    public record Hub(String stopId, int warnVisits, int forceVisits) {
        public static final Hub NONE = new Hub("", 0, 0);
    }

    /**
     * 새 정류장에 도착했다.
     *
     * @param alight    여기서 내린다
     * @param forced    종점 도착 횟수를 다 써서 내린다
     * @param lastVisit 다음에 종점에 도착하면 내린다고 알릴 때다
     */
    public record Arrival(String stopId, boolean alight, boolean forced, boolean lastVisit) {
    }

    /** 하차벨을 누른 결과. */
    public enum Bell {
        /** 정차 중이라 지금 정류장에서 내린다. */
        NOW,
        /** 다음 정류장에서 내린다. */
        ON,
        /** 눌렀던 벨을 껐다. */
        OFF
    }

    private final BusRoute route;
    private final BusSchedule schedule;
    private final Hub hub;
    /** 도착 처리를 마친 마지막 구간. */
    private long leg;
    private String destination = "";
    private boolean bell;
    /** 내리려던 정류장에 자리가 없었다. 승객이 끌 수 없다. */
    private boolean retry;
    private int hubVisits;

    /** @param boardedLeg 버스가 서 있을 때 탄 구간 */
    public BusTrip(BusRoute route, long boardedLeg, Hub hub) {
        this.route = route;
        this.hub = hub;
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

    /** 종점에 도착한 횟수. */
    public int hubVisits() {
        return hubVisits;
    }

    /** 다음에 종점에 도착하면 내리는가. */
    public boolean lastLoop() {
        return !hub.stopId().isEmpty() && hubVisits >= hub.warnVisits();
    }

    /** 이 정류장에 다음으로 도착할 때까지 남은 틱. */
    public long ticksUntil(long tick, String stopId) {
        return schedule.ticksUntil(tick, schedule.nextLeg(leg + 1, stopId));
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
        boolean atHub = stop.equals(hub.stopId());
        hubVisits += atHub ? 1 : 0;
        boolean forced = atHub && hubVisits >= hub.forceVisits();
        return Optional.of(new Arrival(stop, forced || retry || bell || stop.equals(destination), forced,
                atHub && hubVisits == hub.warnVisits()));
    }

    /**
     * 하차벨을 누른다. 예약이 있으면 지운다. 정차 중이면 지금 정류장({@link #currentStop})에서 내리고, 이동 중이면 다음 도착 때
     * 내리며 다시 누르면 꺼진다.
     */
    public Bell ring(long tick) {
        destination = "";
        var now = schedule.at(tick);
        if (now.stopped() && now.leg() == leg) {
            return Bell.NOW;
        }
        bell = !bell;
        return bell ? Bell.ON : Bell.OFF;
    }

    /** 이번 정류장에서 내리지 못했을 때 다음 정류장에서 다시 내리게 한다. */
    public void alightAtNextStop() {
        retry = true;
    }

    /** 내릴 정류장을 예약하고 눌러 둔 하차벨을 끈다. 예약한 정류장을 다시 고르면 취소한다. @return 노선에 없는 정류장이면 바꾸지 않고 false */
    public boolean reserve(String stopId) {
        if (!route.serves(stopId)) {
            return false;
        }
        bell = false;
        destination = stopId.equals(destination) ? "" : stopId;
        return true;
    }
}
