package kr.shkworld.shktown.core.transit;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 택시 약도 설정 (TRANSIT-REQ-071, transit.yml {@code taxi.map-file}). 그림이 담는 게임 범위와 구역을 정하며, 화면 위 자리는
 * {@link TaxiMapPlan}이 계산한다. 설정이 없으면 약도 없이 목록 화면을 쓴다.
 *
 * @param island       약도가 그린 섬. 다른 섬의 승강장에서는 목록 화면을 쓴다
 * @param overview     섬 전체 그림
 * @param bus          버스 정류장과 기차역을 한 장에 보이는 그림
 * @param busLegend    버스 지도 아래 안내 (비우면 보이지 않는다)
 * @param zones        구역. 화면에 이 순서대로 나온다
 * @param markers      표식 그림
 * @param routeMarkers 버스 노선 id → 표식 그림
 */
public record TaxiMap(String island, Sheet overview, Sheet bus, String busLegend, List<Zone> zones, Markers markers,
                      Map<String, String> routeMarkers) {
    /** 구역 단추는 2열 3행이다. */
    public static final int MAX_ZONES = 6;
    /** 확인 화면에 쓰는 절반 크기 그림의 이름 끝. */
    static final String SMALL = "_small";

    public TaxiMap {
        zones = List.copyOf(zones);
        routeMarkers = Map.copyOf(routeMarkers);
    }

    /** 게임 좌표 사각형 (블록). 서쪽·북쪽 끝은 포함하고 동쪽·남쪽 끝은 포함하지 않는다. */
    public record Area(double x1, double z1, double x2, double z2) {
        public boolean contains(double x, double z) {
            return x >= x1 && x < x2 && z >= z1 && z < z2;
        }

        boolean overlaps(Area other) {
            return x1 < other.x2 && other.x1 < x2 && z1 < other.z2 && other.z1 < z2;
        }
    }

    /**
     * 지도 그림 한 장.
     *
     * @param image Glyphwork 그림 이름
     * @param view  그림이 담는 게임 범위
     */
    public record Sheet(String image, Area view) {
        public String small() {
            return image + SMALL;
        }
    }

    /** @param range 이 구역에 속하는 게임 범위 */
    public record Zone(String key, String name, Area range, Sheet sheet) {
    }

    /**
     * 표식 그림.
     *
     * @param hub  여러 노선이 함께 서는 정류장
     * @param off  지금 고를 수 없는 곳
     * @param here 지금 위치
     */
    public record Markers(String building, String stand, String hub, String rail, String off, String here) {
        static final Markers DEFAULT = new Markers("taxi_map/marker_building", "taxi_map/marker_stand", "taxi_map/marker_bus_hall",
                "taxi_map/marker_rail", "taxi_map/marker_off", "taxi_map/here");
    }

    public Optional<Zone> zone(String key) {
        return zones.stream().filter(zone -> zone.key().equals(key)).findFirst();
    }

    public Optional<Zone> zoneAt(double x, double z) {
        return zones.stream().filter(zone -> zone.range().contains(x, z)).findFirst();
    }

    /** 화면에 쓰는 모든 그림. 하나라도 없으면 빈칸으로 보이므로 열기 전에 확인한다. */
    public List<String> images() {
        var images = new java.util.LinkedHashSet<>(List.of(overview.image(), bus.image(), bus.small(), markers.building(),
                markers.stand(), markers.hub(), markers.rail(), markers.off(), markers.here()));
        zones.forEach(zone -> {
            images.add(zone.sheet().image());
            images.add(zone.sheet().small());
        });
        images.addAll(routeMarkers.values());
        return List.copyOf(images);
    }
}
