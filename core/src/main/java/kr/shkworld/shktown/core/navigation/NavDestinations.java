package kr.shkworld.shktown.core.navigation;

import kr.shkworld.shktown.core.location.LocationRegistry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * navigation.yml의 {@code destinations} 목록을 읽는다 (navigation.md NAV-REQ-001·002). 잘못된 항목(ID 형식, 중복 ID,
 * 모르는 분류·월드, 좌표 누락)은 경고를 남기고 그 항목만 건너뛴다. 좌표 대신 {@code ref: <지점 id>}를 쓰면 locations.yml
 * 지점의 월드·좌표를 쓴다 (locations.md LOC-REQ-005·006).
 */
public final class NavDestinations {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    /** 항목에서 묶음({@link NavDestination#groups})을 적는 키. 교통 설정이 만드는 항목({@code NavStations})이 쓴다. */
    public static final String GROUPS = "groups";
    private static final Set<Optional<NavCategory>> TRANSIT =
            Set.of(Optional.of(NavCategory.BUS), Optional.of(NavCategory.TAXI), Optional.of(NavCategory.TRAIN),
                    Optional.of(NavCategory.BUILDING));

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
     * 같은 시설을 번호로 여러 곳에 저장했으면({@link LocationRegistry#numbered}) 그만큼 목적지를 더하고 한 묶음으로 둔다: 이름은
     * 같고 id 뒤에 번호가 붙는다. 목록에 이미 있는 id나 ref는 더하지 않는다. 교통 지점은 번호가 다른 역·승차장을 뜻하므로 늘리지 않는다.
     */
    private static List<Map<?, ?>> withNumbered(List<? extends Map<?, ?>> entries, LocationRegistry locations) {
        var ids = new java.util.HashSet<String>();
        var refs = new java.util.HashSet<String>();
        for (var entry : entries) {
            ids.add(text(entry, "id").toLowerCase(java.util.Locale.ROOT));
            refs.add(text(entry, "ref").toLowerCase(java.util.Locale.ROOT));
        }
        var result = new ArrayList<Map<?, ?>>();
        for (var entry : entries) {
            var added = new ArrayList<Map<?, ?>>();
            boolean numbered = entry.containsKey("ref") && !TRANSIT.contains(NavCategory.parse(text(entry, "category")));
            var group = List.of(Map.of("id", text(entry, "id"), "name", text(entry, "name")));
            for (var ref : numbered ? locations.numbered(text(entry, "ref")) : List.<String>of()) {
                var number = ref.substring(ref.lastIndexOf('_') + 1);
                var id = text(entry, "id") + "_" + number;
                if (refs.add(ref) && ids.add(id.toLowerCase(java.util.Locale.ROOT))) {
                    var copy = new LinkedHashMap<Object, Object>(entry);
                    copy.put("id", id);
                    copy.put("ref", ref);
                    copy.put(GROUPS, group);
                    added.add(copy);
                }
            }
            if (added.isEmpty()) {
                result.add(entry);
            } else {
                var first = new LinkedHashMap<Object, Object>(entry);
                first.put(GROUPS, group);
                result.add(first);
                result.addAll(added);
            }
        }
        return result;
    }

    /**
     * @param locations {@code ref}를 풀 레지스트리. ref가 있는 항목은 world·x·y·z 대신 그 지점을 쓴다.
     */
    public static NavDestinations parse(List<? extends Map<?, ?>> entries, Predicate<String> knownWorld,
                                        LocationRegistry locations) {
        var byId = new LinkedHashMap<String, NavDestination>();
        var warnings = new ArrayList<String>();
        int index = 0;
        for (var entry : withNumbered(entries, locations)) {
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
                    new NavDestination(id, name, category.get(), text(entry, "sub"), world, x, y, z, groups(entry)));
        }
        return new NavDestinations(byId, warnings);
    }

    private static List<NavDestination.Group> groups(Map<?, ?> entry) {
        var result = new ArrayList<NavDestination.Group>();
        if (entry.get(GROUPS) instanceof List<?> list) {
            for (var each : list) {
                if (each instanceof Map<?, ?> group && !text(group, "id").isEmpty() && !text(group, "name").isEmpty()) {
                    result.add(new NavDestination.Group(text(group, "id"), text(group, "name")));
                }
            }
        }
        return result;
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

    /** 목록 한 줄. 묶음이면 id와 이름은 묶음의 것이고 {@code destination}은 그중 가장 가까운 곳이다. */
    public record Row(String id, String name, NavDestination destination) {
        /** 묶음 줄이 가리키는 곳의 이름(예: 01번 버스 → 시청역). 줄 이름과 같으면 세부 분류. */
        public String sub() {
            return destination.name().equals(name) ? destination.sub() : destination.name();
        }
    }

    /** 같은 섬에 있는 그 분류의 목적지, 가까운 순. 묶음은 가장 가까운 한 곳만 한 줄로 나온다. */
    public List<Row> nearby(NavCategory category, NavIslands islands, String world, double x, double y, double z) {
        var rows = new LinkedHashMap<String, Row>();
        byId.values().stream()
                .filter(destination -> destination.category() == category
                        && islands.same(world, x, destination.world(), destination.x()))
                .sorted(java.util.Comparator.comparingDouble(destination -> destination.distanceSquared(x, y, z)))
                .forEach(destination -> {
                    if (destination.groups().isEmpty()) {
                        rows.putIfAbsent(key(destination.id()), new Row(destination.id(), destination.name(), destination));
                    }
                    for (var group : destination.groups()) {
                        rows.putIfAbsent(key(group.id()), new Row(group.id(), group.name(), destination));
                    }
                });
        return List.copyOf(rows.values());
    }

    /** 명령에 적은 ID의 목적지. 묶음 ID면 같은 섬에서 가장 가까운 곳, 이 섬에 없으면 ID가 같은 목적지. */
    public Optional<NavDestination> resolve(String id, NavIslands islands, String world, double x, double y, double z) {
        return byId.values().stream()
                .filter(destination -> destination.groups().stream().anyMatch(group -> group.id().equalsIgnoreCase(id))
                        && islands.same(world, x, destination.world(), destination.x()))
                .min(java.util.Comparator.comparingDouble(destination -> destination.distanceSquared(x, y, z)))
                .or(() -> find(id));
    }

    private static String key(String id) {
        return id.toLowerCase(java.util.Locale.ROOT);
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
