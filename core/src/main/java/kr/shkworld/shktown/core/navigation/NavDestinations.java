package kr.shkworld.shktown.core.navigation;

import kr.shkworld.shktown.core.location.LocationRegistry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * navigation.yml의 {@code destinations} 목록을 읽는다 (navigation.md NAV-REQ-001·002). 잘못된 항목(ID 형식, 중복 ID,
 * 모르는 분류·월드, 좌표 누락)은 경고를 남기고 그 항목만 건너뛴다. 좌표 대신 {@code ref: <지점 id>}를 쓰면 locations.yml
 * 지점의 월드·좌표를 쓴다 (locations.md LOC-REQ-005·006).
 */
public final class NavDestinations {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    private final Map<String, NavDestination> byId;
    private final List<String> warnings;

    private NavDestinations(Map<String, NavDestination> byId, List<String> warnings) {
        this.byId = Collections.unmodifiableMap(byId);
        this.warnings = List.copyOf(warnings);
    }

    public static NavDestinations empty() {
        return new NavDestinations(new LinkedHashMap<>(), List.of());
    }

    /**
     * @param entries    YAML 목록 항목 (Map)
     * @param knownWorld 서버에 있는 월드인가
     */
    public static NavDestinations parse(List<? extends Map<?, ?>> entries, Predicate<String> knownWorld) {
        return parse(entries, knownWorld, LocationRegistry.empty());
    }

    /**
     * @param locations {@code ref}를 풀 레지스트리. ref가 있는 항목은 world·x·y·z 대신 그 지점을 쓴다.
     */
    public static NavDestinations parse(List<? extends Map<?, ?>> entries, Predicate<String> knownWorld,
                                        LocationRegistry locations) {
        var byId = new LinkedHashMap<String, NavDestination>();
        var warnings = new ArrayList<String>();
        int index = 0;
        for (var entry : entries) {
            index++;
            var where = "destinations[" + index + "]";
            var id = text(entry, "id");
            if (!ID.matcher(id).matches()) {
                warnings.add(where + ": id는 영문·숫자·_·- 1~32자여야 합니다 (" + id + ")");
                continue;
            }
            if (byId.containsKey(id.toLowerCase(java.util.Locale.ROOT))) {
                warnings.add(where + ": 중복 id " + id);
                continue;
            }
            var name = text(entry, "name");
            if (name.isEmpty()) {
                warnings.add(where + " " + id + ": name이 없습니다");
                continue;
            }
            var category = NavCategory.parse(text(entry, "category"));
            if (category.isEmpty()) {
                warnings.add(where + " " + id + ": 모르는 category " + text(entry, "category"));
                continue;
            }
            String world;
            Double x;
            Double y;
            Double z;
            var ref = text(entry, "ref");
            if (entry.containsKey("ref")) {
                var point = locations.point(ref);
                if (point.isEmpty()) {
                    warnings.add(where + " " + id + ": " + locations.refProblem(ref, true));
                    continue;
                }
                world = point.get().world();
                x = point.get().x();
                y = point.get().y();
                z = point.get().z();
            } else {
                world = text(entry, "world");
                if (!knownWorld.test(world)) {
                    warnings.add(where + " " + id + ": 모르는 world " + world);
                    continue;
                }
                x = number(entry, "x");
                y = number(entry, "y");
                z = number(entry, "z");
                if (x == null || y == null || z == null) {
                    warnings.add(where + " " + id + ": x·y·z 좌표가 필요합니다");
                    continue;
                }
            }
            byId.put(id.toLowerCase(java.util.Locale.ROOT),
                    new NavDestination(id, name, category.get(), text(entry, "sub"), world, x, y, z));
        }
        return new NavDestinations(byId, warnings);
    }

    private static String text(Map<?, ?> entry, String key) {
        var value = entry.get(key);
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static Double number(Map<?, ?> entry, String key) {
        var value = entry.get(key);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value != null) {
            try {
                return Double.parseDouble(String.valueOf(value).trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    public List<String> warnings() {
        return warnings;
    }

    public int size() {
        return byId.size();
    }

    public List<NavDestination> all() {
        return List.copyOf(byId.values());
    }

    /** ID는 대소문자를 가리지 않는다. */
    public Optional<NavDestination> find(String id) {
        return Optional.ofNullable(byId.get(id.toLowerCase(java.util.Locale.ROOT)));
    }

    /** 같은 월드에 있는 그 분류의 목적지, 가까운 순. */
    public List<NavDestination> nearby(NavCategory category, String world, double x, double y, double z) {
        return byId.values().stream()
                .filter(destination -> destination.category() == category && destination.world().equals(world))
                .sorted(java.util.Comparator.comparingDouble(destination -> destination.distanceSquared(x, y, z)))
                .toList();
    }

    /**
     * 목적지 방향을 플레이어 시선 기준 화살표 8방향으로 (위가 정면). Minecraft yaw: 0 = +Z(남), 90 = -X(서).
     */
    public static String arrow(double dx, double dz, float yaw) {
        double target = Math.toDegrees(Math.atan2(-dx, dz));
        double relative = ((target - yaw) % 360 + 360 + 22.5) % 360;
        return List.of("↑", "↗", "→", "↘", "↓", "↙", "←", "↖").get((int) (relative / 45));
    }
}
