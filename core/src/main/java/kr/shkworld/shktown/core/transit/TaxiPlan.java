package kr.shkworld.shktown.core.transit;

import java.util.List;

/**
 * 한 종류의 택시를 이용하는 조건 (TRANSIT-REQ-087~090).
 *
 * @param rates           요금
 * @param cooldownSeconds 도착한 뒤 같은 종류를 다시 부를 때까지의 시간
 * @param baseSeconds     거리와 상관없이 걸리는 이동 시간
 * @param blocksPerSecond 이만큼(블록) 갈 때마다 1초를 더한다
 * @param cells           등록된 내부 칸. 한 칸에 한 명이 탄다
 */
public record TaxiPlan(TaxiRates rates, int cooldownSeconds, int baseSeconds, int blocksPerSecond, List<Station> cells) {
    static final TaxiPlan NORMAL = new TaxiPlan(TaxiRates.NORMAL, 300, 3, 50, List.of());

    public TaxiPlan {
        cells = List.copyOf(cells);
    }

    /** 탑승한 뒤 도착까지 걸리는 시간. 나눈 값의 소수점 아래는 버린다. */
    public int rideSeconds(double distance) {
        return baseSeconds + (int) Math.floor(distance / blocksPerSecond);
    }
}
