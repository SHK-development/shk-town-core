package kr.shkworld.shktown.core.transit;

import kr.shkworld.shktown.core.navigation.NavDestinations;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/** 정류장·역·승강장을 내비 목적지로 등록한다 (TRANSIT-REQ-055·068). */
public final class NavStations {
    private NavStations() {
    }

    /**
     * 목록에 보일 묶음 이름 (NAV-REQ-007).
     *
     * @param route    노선 번호를 이름으로 (01 → 01번 버스)
     * @param busStop  번호가 없는 노선의 이름
     * @param taxi     택시 승차장 묶음의 이름
     */
    public record Names(UnaryOperator<String> route, String busStop, String taxi) {
    }

    /** 정류장·역·승강장과 택시로 가는 건물을 내비 목적지로 쓰기 위한 {@code navigation.yml} 형식의 항목 (TRANSIT-REQ-055). 좌표는 같은 지점을 가리킨다. */
    public static List<Map<String, Object>> entries(TransitConfig config, Names names) {
        var network = config.network();
        var stations = Arrays.stream(TransitMode.values()).filter(TransitMode::boardable)
                .flatMap(mode -> network.stations(mode).stream());
        // 역을 따로 적지 않은 섬은 기차 승강장으로 안내한다
        var platforms = config.train().ends().stream().filter(end -> network.stations(TransitMode.TRAIN).stream()
                .noneMatch(station -> station.island().equals(end.island()))).map(TrainLine.End::platform);
        // 역은 건물 목록에도 있을 수 있다. 같은 지점은 한 번만 넣는다
        var buildings = network.stations(TransitMode.BUILDING).stream().filter(building -> Arrays.stream(TransitMode.values())
                .filter(TransitMode::boardable).noneMatch(mode -> network.station(mode, building.id()).isPresent()));
        return Stream.of(stations, platforms, buildings).flatMap(each -> each)
                .map(station -> Map.<String, Object>of("id", station.id(), "name", station.name(), "category",
                        station.mode().key(), "ref", station.id(), NavDestinations.GROUPS, groups(network, station, names)))
                .toList();
    }

    /** 버스 정류장은 지나는 노선마다, 택시 승차장은 모두 한 묶음이다. 역은 섬에 하나라 묶지 않는다. */
    private static List<Map<String, String>> groups(TransitNetwork network, Station station, Names names) {
        return switch (station.mode()) {
            case BUS -> network.routesServing(station.id()).stream()
                    .map(route -> Map.of("id", "route_" + route.id(), "name",
                            route.number().isEmpty() ? names.busStop() : names.route().apply(route.number())))
                    .toList();
            case TAXI -> List.of(Map.of("id", "taxi_stand", "name", names.taxi()));
            case TRAIN, BUILDING -> List.of();
        };
    }
}
