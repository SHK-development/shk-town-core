package kr.shkworld.shktown.core.transit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 읽어 들인 정류장·승강장·역과 버스 노선. 둘 다 비어 있을 수 있다 (맵 확정 전, TRANSIT-REQ-022). 정류장 ID는 locations.yml
 * 지점 ID이고 대소문자를 가리지 않는다.
 */
public final class TransitNetwork {
    private static final TransitNetwork EMPTY = new TransitNetwork(List.of(), List.of());

    private final Map<TransitMode, Map<String, Station>> stations = new LinkedHashMap<>();
    private final List<BusRoute> routes;
    private final Map<String, List<Station>> maps;

    TransitNetwork(List<Station> stations, List<BusRoute> routes) {
        this(stations, routes, Map.of());
    }

    /** @param maps 버스 정류장 ID마다 우클릭하는 노선도 블록 */
    TransitNetwork(List<Station> stations, List<BusRoute> routes, Map<String, List<Station>> maps) {
        for (var mode : TransitMode.values()) {
            this.stations.put(mode, new LinkedHashMap<>());
        }
        for (var station : stations) {
            this.stations.get(station.mode()).put(station.id(), station);
        }
        this.routes = List.copyOf(routes);
        this.maps = Map.copyOf(maps);
    }

    public static TransitNetwork empty() {
        return EMPTY;
    }

    public static String key(String id) {
        return id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
    }

    public Optional<Station> station(TransitMode mode, String id) {
        return Optional.ofNullable(stations.get(mode).get(key(id)));
    }

    public List<Station> stations(TransitMode mode) {
        return List.copyOf(stations.get(mode).values());
    }

    /** 이 버스 정류장의 노선도 블록 (TRANSIT-REQ-058). 등록하지 않았으면 비어 있다. */
    public List<Station> maps(String stopId) {
        return maps.getOrDefault(key(stopId), List.of());
    }

    /** 이 블록을 노선도로 쓰는 버스 정류장. */
    public Optional<Station> stopByMap(String world, int x, int y, int z) {
        return maps.entrySet().stream().filter(entry -> entry.getValue().stream().anyMatch(map -> map.isBlock(world, x, y, z)))
                .findFirst().flatMap(entry -> station(TransitMode.BUS, entry.getKey()));
    }

    public List<BusRoute> routes() {
        return routes;
    }

    /** 두 정류장 사이를 바로 이동하는 노선 (시간표로 도는 노선은 버스를 타야 하므로 들어가지 않는다). */
    public List<BusRoute> directRoutes(String fromId, String toId) {
        var from = key(fromId);
        var to = key(toId);
        return routes.stream().filter(route -> !route.scheduled() && route.serves(from) && route.serves(to)).toList();
    }

    public Optional<BusRoute> route(String routeId) {
        return routes.stream().filter(route -> route.id().equals(routeId)).findFirst();
    }

    public List<BusRoute> routesServing(String stationId) {
        var id = key(stationId);
        var result = new ArrayList<BusRoute>();
        for (var route : routes) {
            if (route.serves(id)) {
                result.add(route);
            }
        }
        return Collections.unmodifiableList(result);
    }
}
