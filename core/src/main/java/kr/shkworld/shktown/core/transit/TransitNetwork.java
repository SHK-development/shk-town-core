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

    TransitNetwork(List<Station> stations, List<BusRoute> routes) {
        for (var mode : TransitMode.values()) {
            this.stations.put(mode, new LinkedHashMap<>());
        }
        for (var station : stations) {
            this.stations.get(station.mode()).put(station.id(), station);
        }
        this.routes = List.copyOf(routes);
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

    public List<BusRoute> routes() {
        return routes;
    }

    /** 두 정류장을 모두 지나는 노선이 있는가 (버스는 같은 노선 안에서만 이동한다). */
    public boolean sharesRoute(String fromId, String toId) {
        return !routesBetween(fromId, toId).isEmpty();
    }

    /** 두 정류장을 모두 지나는 노선. */
    public List<BusRoute> routesBetween(String fromId, String toId) {
        var from = key(fromId);
        var to = key(toId);
        return routes.stream().filter(route -> route.serves(from) && route.serves(to)).toList();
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
