package kr.shkworld.shktown.core.transit;

import java.util.ArrayList;
import java.util.List;

/**
 * 한 노선의 가상 버스 시간표. 실제 차량 없이 서버 틱만으로 버스 위치를 정하므로, 아무도 타지 않을 때는 할 일이 없고 모든
 * 플레이어가 같은 버스를 본다. 버스는 정류장마다 정차(stop) 뒤 이동(move)하며, 이 한 묶음을 구간(leg)이라 한다. 구간 번호는
 * 틱 0부터 계속 늘어난다.
 */
public final class BusSchedule {
    private static final int TICKS = 20;

    /**
     * 어느 틱의 버스.
     *
     * @param leg       구간 번호
     * @param stopped   정차 중인가 (false면 다음 정류장으로 이동 중)
     * @param ticksLeft 정차 중이면 출발까지, 이동 중이면 다음 정류장 도착까지 남은 틱 (1 이상)
     */
    public record Phase(long leg, boolean stopped, int ticksLeft) {
    }

    /** 한 바퀴 동안 서는 순서. 왕복이면 끝에서 되돌아오는 길도 들어간다. */
    private final List<String> visits;
    private final int stopTicks;
    private final int legTicks;

    public BusSchedule(BusRoute route) {
        var order = new ArrayList<>(route.stops());
        if (route.mode() == BusRoute.Mode.SHUTTLE) {
            for (int i = route.stops().size() - 2; i > 0; i--) {
                order.add(route.stops().get(i));
            }
        }
        visits = List.copyOf(order);
        stopTicks = route.stopSeconds() * TICKS;
        legTicks = stopTicks + route.moveSeconds() * TICKS;
    }

    /** 한 바퀴의 구간 수. */
    public int lap() {
        return visits.size();
    }

    public Phase at(long tick) {
        int offset = (int) Math.floorMod(tick, (long) legTicks);
        boolean stopped = offset < stopTicks;
        return new Phase(Math.floorDiv(tick, (long) legTicks), stopped, (stopped ? stopTicks : legTicks) - offset);
    }

    /** 이 구간에 정차하는 정류장. */
    public String stopOf(long leg) {
        return visits.get((int) Math.floorMod(leg, (long) visits.size()));
    }

    /** {@code leg}부터(포함) 처음으로 이 정류장에 서는 구간. 노선에 없는 정류장이면 -1. */
    public long nextLeg(long leg, String stopId) {
        for (long candidate = leg; candidate < leg + visits.size(); candidate++) {
            if (stopOf(candidate).equals(stopId)) {
                return candidate;
            }
        }
        return -1;
    }

    /** 이 정류장에서 다음에 탈 수 있는 구간. 지금 그곳에 정차 중이면 지금 구간이다. 노선에 없으면 -1. */
    public long boardingLeg(long tick, String stopId) {
        var now = at(tick);
        return nextLeg(now.stopped() ? now.leg() : now.leg() + 1, stopId);
    }

    /** 그 구간의 정차가 시작될 때까지 남은 틱. 이미 시작했으면 0. */
    public long ticksUntil(long tick, long leg) {
        return Math.max(0, leg * legTicks - tick);
    }

    /** 틱을 화면의 초로 (올림). */
    public static int seconds(long ticks) {
        return (int) ((ticks + TICKS - 1) / TICKS);
    }
}
