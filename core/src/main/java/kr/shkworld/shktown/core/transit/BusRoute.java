package kr.shkworld.shktown.core.transit;

import java.util.List;

/** 버스 노선: 정류장(지점 ID, 소문자)을 지나는 순서대로 (TRANSIT-REQ-012). 정류장은 2개 이상이다. */
public record BusRoute(String id, String name, List<String> stops) {
    public BusRoute {
        stops = List.copyOf(stops);
    }

    public boolean serves(String stationId) {
        return stops.contains(stationId);
    }
}
