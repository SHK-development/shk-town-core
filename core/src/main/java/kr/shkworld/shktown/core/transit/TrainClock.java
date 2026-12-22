package kr.shkworld.shktown.core.transit;

/** 기차 출발 시각 (TRANSIT-REQ-094). 양쪽 역에서 시계의 매 {@code interval}초(기본 60초, 매분 00초)에 함께 출발한다. */
public record TrainClock(int intervalSeconds) {
    /** 이 시각에 신청한 사람이 탈 기차의 출발 시각(ms). 정각에 신청하면 다음 기차다. */
    public long nextDeparture(long nowMillis) {
        long interval = intervalSeconds * 1000L;
        return (Math.floorDiv(nowMillis, interval) + 1) * interval;
    }

    /** 출발까지 남은 초 (올림). 지났으면 0. */
    public static int secondsUntil(long departure, long nowMillis) {
        return (int) Math.max(0, Math.ceilDiv(departure - nowMillis, 1000L));
    }
}
