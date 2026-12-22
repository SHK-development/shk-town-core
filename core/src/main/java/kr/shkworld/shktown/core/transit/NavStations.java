package kr.shkworld.shktown.core.transit;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** 정류장·역·승강장을 내비 목적지로 등록한다 (TRANSIT-REQ-055·068). */
public final class NavStations {
    private NavStations() {
    }

    /** 정류장·역·승강장(건물은 제외)을 내비 목적지로 쓰기 위한 {@code navigation.yml} 형식의 항목 (TRANSIT-REQ-055). 좌표는 같은 지점을 가리킨다. */
    public static List<Map<String, Object>> entries(TransitNetwork network) {
        return Arrays.stream(TransitMode.values()).filter(TransitMode::boardable).flatMap(mode -> network.stations(mode).stream())
                .map(station -> Map.<String, Object>of("id", station.id(), "name", station.name(), "category",
                        station.mode().key(), "ref", station.id()))
                .toList();
    }
}
