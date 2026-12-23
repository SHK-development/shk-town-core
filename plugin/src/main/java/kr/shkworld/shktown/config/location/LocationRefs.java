package kr.shkworld.shktown.config.location;

import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.location.Point;
import kr.shkworld.shktown.core.location.Zone;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;

import java.util.Optional;
import java.util.function.Consumer;

/**
 * 콘텐츠 설정의 {@code ref: <id>}를 locations.yml 레지스트리에서 푼다 (LOC-REQ-005). 풀 수 없으면(없는 id, 지점·구역을
 * 잘못 가리킴) 경고를 남기고 빈 값을 돌려주므로 호출한 곳이 그 항목만 건너뛴다. 메인 스레드에서 설정을 읽을 때 쓴다.
 */
public final class LocationRefs {
    private static final String REF = "ref";

    private final LocationRegistry registry;
    private final Consumer<String> warn;

    public LocationRefs(LocationRegistry registry, Consumer<String> warn) {
        this.registry = registry;
        this.warn = warn;
    }

    /** 레지스트리 없이 읽을 때(기존 인라인 좌표만 쓰는 호출·테스트). {@code ref}는 모두 풀리지 않는다. */
    public static LocationRefs none() {
        return new LocationRefs(LocationRegistry.empty(), message -> { });
    }

    /** {@code path} 아래에 {@code ref}가 있으면 그 ID, 없으면 null. */
    public static String refAt(ConfigurationSection section, String path) {
        return section.getString(path.isEmpty() ? REF : path + "." + REF);
    }

    /** 호출한 쪽이 ref와 관련된 추가 검증(예: 월드 일치)에서 찾은 문제를 같은 경고 경로로 남긴다. */
    public void warn(String message) {
        warn.accept(message);
    }

    /** 경고 없이 찾는다. 없을 때의 안내를 호출한 쪽이 한 줄로 모아 남길 때 쓴다. */
    public Optional<Point> find(String ref) {
        return registry.point(ref);
    }

    public Optional<Point> point(String ref, String where) {
        var point = registry.point(ref);
        if (point.isEmpty()) {
            warn.accept(where + ": " + registry.refProblem(ref, true));
        }
        return point;
    }

    /**
     * @param expectedKind 콘텐츠가 기대하는 구역 kind. 다르면 경고만 하고 쓴다 (LOC-REQ-005). 빈 문자열이면 검사하지 않는다.
     */
    public Optional<Zone> zone(String ref, String where, String expectedKind) {
        var zone = registry.zone(ref);
        if (zone.isEmpty()) {
            warn.accept(where + ": " + registry.refProblem(ref, false));
        } else if (!expectedKind.isEmpty() && !zone.get().kind().equals(expectedKind)) {
            warn.accept(where + ": 구역 " + ref + "의 kind는 " + zone.get().kind() + "인데 " + expectedKind
                    + " 용도로 쓰입니다 (그대로 사용)");
        }
        return zone;
    }

    /**
     * 목록 항목이 {@code {ref: <id>}}이면 그 ID, 아니면(좌표 문자열 등) null. 블록 위치 목록(workbench.yml blocks,
     * theft-sites.yml vending)이 쓴다.
     */
    public static String refOf(Object entry) {
        return entry instanceof java.util.Map<?, ?> map && map.get(REF) != null ? String.valueOf(map.get(REF)).trim() : null;
    }

    /**
     * 지점이 놓인 블록의 키 "world,x,y,z" (world는 실제 월드 이름, 좌표는 내림). WorkbenchConfig·절도 자판기가 쓰는 블록 키와 같다.
     * 풀 수 없으면 경고하고 비어 있다.
     */
    public Optional<String> blockKey(String ref, String where) {
        return point(ref, where).map(point -> point.world() + "," + (int) Math.floor(point.x()) + ","
                + (int) Math.floor(point.y()) + "," + (int) Math.floor(point.z()));
    }

    /** {@code ref}와, 같은 시설로 번호를 붙여 저장한 지점들 ({@link LocationRegistry#numbered}). */
    public java.util.List<String> all(String ref) {
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(ref), registry.numbered(ref).stream()).toList();
    }

    /** 지점을 Bukkit 위치로. 그 월드가 지금 로드돼 있지 않으면 경고하고 비어 있다. */
    public Optional<Location> location(String ref, String where) {
        return point(ref, where).flatMap(point -> {
            var world = Bukkit.getWorld(point.world());
            if (world == null) {
                warn.accept(where + ": ref " + ref + "의 월드 " + point.world() + "이(가) 로드돼 있지 않습니다");
                return Optional.empty();
            }
            return Optional.of(new Location(world, point.x(), point.y(), point.z(), point.yaw(), point.pitch()));
        });
    }

    /**
     * {@code section}의 {@code path} 위치: {@code ref}가 있으면 레지스트리 지점, 없으면 기존 인라인 Bukkit 위치.
     * ref를 풀 수 없으면 비어 있다 (경고). 인라인도 없으면 null이 아니라 비어 있다.
     */
    public Optional<Location> location(ConfigurationSection section, String path, String where) {
        var ref = refAt(section, path);
        return ref != null ? location(ref, where) : Optional.ofNullable(section.getLocation(path));
    }
}
