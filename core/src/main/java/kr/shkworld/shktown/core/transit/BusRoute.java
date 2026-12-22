package kr.shkworld.shktown.core.transit;

import java.util.List;
import java.util.Optional;

/**
 * 버스 노선: 정류장(지점 ID, 소문자)을 지나는 순서대로 (TRANSIT-REQ-012·053). 정류장은 2개 이상이다.
 *
 * @param number      노선 번호 표시 (예: 01). 비어 있을 수 있다
 * @param loop        true면 마지막 정류장 다음에 첫 정류장으로 돌아오는 순환, false면 온 길을 되돌아가는 왕복
 * @param fare        이 노선만의 요금. 비어 있으면 bus.fare
 * @param moveSeconds 정류장 사이 이동 시간
 * @param stopSeconds 정류장에 서 있는 시간 (이때만 타고 내린다)
 * @param cabin       승객이 타고 있을 객실. 비어 있으면 정차할 때마다 승객을 그 정류장으로 옮긴다
 */
public record BusRoute(String id, String number, String name, List<String> stops, boolean loop, Optional<Long> fare,
                       int moveSeconds, int stopSeconds, Optional<Cabin> cabin) {
    public static final int DEFAULT_MOVE_SECONDS = 3;
    public static final int DEFAULT_STOP_SECONDS = 2;

    /** 객실 자리와, 그 자리에서 이만큼(블록) 멀어지면 버스에서 벗어난 것으로 보는 반경. */
    public record Cabin(Station spot, double radius) {
    }

    public BusRoute {
        stops = List.copyOf(stops);
    }

    /** 기본 시간으로 도는 순환 노선 (객실·노선 요금 없음). */
    public BusRoute(String id, String name, List<String> stops) {
        this(id, "", name, stops, true, Optional.empty(), DEFAULT_MOVE_SECONDS, DEFAULT_STOP_SECONDS, Optional.empty());
    }

    public boolean serves(String stationId) {
        return stops.contains(stationId);
    }

    /** 화면에 보이는 노선 이름: 번호가 있으면 앞에 붙인다. */
    public String label() {
        return number.isEmpty() ? name : number + " " + name;
    }
}
