package kr.shkworld.shktown.core.transit;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** 정류장·역·승강장을 내비 목적지로 등록한다 (TRANSIT-REQ-055·068). */
public final class NavStations {
    private NavStations() {
    }

    /** 정류장·역·승강장(건물은 제외)을 내비 목적지로 쓰기 위한 {@code navigation.yml} 형식의 항목 (TRANSIT-REQ-055). 좌표는 같은 지점을 가리킨다. */
    public static List<Map<String, Object>> entries(TransitConfig config) {
        var network = config.network();
        var stations = Arrays.stream(TransitMode.values()).filter(TransitMode::boardable)
                .flatMap(mode -> network.stations(mode).stream());
        // 역을 따로 적지 않은 섬은 기차 승강장으로 안내한다
        var platforms = config.train().ends().stream().filter(end -> network.stations(TransitMode.TRAIN).stream()
                .noneMatch(station -> station.island().equals(end.island()))).map(TrainLine.End::platform);
        return Stream.concat(stations, platforms)
                .map(station -> Map.<String, Object>of("id", station.id(), "name", station.name(), "category",
                        station.mode().key(), "ref", station.id()))
                .toList();
    }
}
