package kr.shkworld.shktown.core.location;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * locations.yml의 지점·구역 레지스트리 (locations.md). 잘못된 항목(ID 형식, 중복 ID, 모르는 월드, 좌표 누락·숫자 아님,
 * kind 누락)은 경고를 남기고 그 항목만 건너뛴다 (LOC-REQ-004). 지점과 구역은 ID를 함께 쓴다: {@code ref: <id>}가
 * 어느 쪽을 가리키는지 모호하지 않도록 같은 ID를 둘 다 쓸 수 없다.
 */
public final class LocationRegistry {
    private static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,48}");
    private static final Pattern KIND = Pattern.compile("[a-z0-9_-]{1,32}");
    /** 버스 정류장의 노선도 블록 지점은 정류장 ID 뒤에 이것을 붙인다 (bus_cityhall_west_map, 더 있으면 bus_cityhall_west_map_2). */
    public static final String STOP_MAP = "_map";
    /** {@link #numbered}가 보는 번호 2~999 (앞에 0을 붙이지 않는다). */
    private static final Pattern NUMBER = Pattern.compile("[2-9]|[1-9][0-9]{1,2}");
    /** NPC와 지점이 이만큼(블록)보다 멀면 경고한다 (LOC-REQ-007). */
    public static final double NPC_TOLERANCE = 2.0;

    private final Map<String, String> worlds;
    private final Map<String, Point> points;
    private final Map<String, Zone> zones;
    private final List<String> warnings;

    private LocationRegistry(Map<String, String> worlds, Map<String, Point> points, Map<String, Zone> zones,
                             List<String> warnings) {
        this.worlds = Collections.unmodifiableMap(worlds);
        this.points = Collections.unmodifiableMap(points);
        this.zones = Collections.unmodifiableMap(zones);
        this.warnings = List.copyOf(warnings);
    }

    public static LocationRegistry empty() {
        return new LocationRegistry(Map.of(), Map.of(), Map.of(), List.of());
    }

    public static boolean validId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    /**
     * @param worlds     논리 월드 이름 → 실제 월드 이름 (없으면 빈 맵)
     * @param points     지점 ID → 항목 맵
     * @param zones      구역 ID → 항목 맵
     * @param knownWorld 서버에 있는 (실제) 월드인가
     */
    public static LocationRegistry parse(Map<?, ?> worlds, Map<?, ?> points, Map<?, ?> zones,
                                         Predicate<String> knownWorld) {
        var warnings = new ArrayList<String>();
        var worldNames = new LinkedHashMap<String, String>();
        for (var entry : worlds.entrySet()) {
            var logical = text(entry.getKey());
            var real = text(entry.getValue());
            if (logical.isEmpty() || real.isEmpty()) {
                warnings.add("worlds." + logical + ": 논리 월드 이름과 실제 월드 이름이 모두 필요합니다");
                continue;
            }
            worldNames.put(logical, real);
        }
        var parsedPoints = new LinkedHashMap<String, Point>();
        var parsedZones = new LinkedHashMap<String, Zone>();
        for (var entry : points.entrySet()) {
            var id = text(entry.getKey());
            var where = "points." + id;
            if (!checkId(id, where, parsedPoints, parsedZones, warnings)) {
                continue;
            }
            if (!(entry.getValue() instanceof Map<?, ?> map)) {
                warnings.add(where + ": 항목이 비어 있거나 형식이 맞지 않습니다");
                continue;
            }
            var point = point(id, map, where, worldNames, knownWorld, warnings);
            if (point != null) {
                parsedPoints.put(id, point);
            }
        }
        for (var entry : zones.entrySet()) {
            var id = text(entry.getKey());
            var where = "zones." + id;
            if (!checkId(id, where, parsedPoints, parsedZones, warnings)) {
                continue;
            }
            if (!(entry.getValue() instanceof Map<?, ?> map)) {
                warnings.add(where + ": 항목이 비어 있거나 형식이 맞지 않습니다");
                continue;
            }
            var zone = zone(id, map, where, worldNames, knownWorld, warnings);
            if (zone != null) {
                parsedZones.put(id, zone);
            }
        }
        return new LocationRegistry(worldNames, parsedPoints, parsedZones, warnings);
    }

    private static boolean checkId(String id, String where, Map<String, Point> points, Map<String, Zone> zones,
                                   List<String> warnings) {
        if (!validId(id)) {
            warnings.add(where + ": id는 소문자·숫자·_·- 1~48자여야 합니다 (" + id + ")");
            return false;
        }
        if (points.containsKey(id) || zones.containsKey(id)) {
            warnings.add(where + ": 중복 id " + id + " (지점과 구역은 id를 함께 씁니다)");
            return false;
        }
        return true;
    }

    private static Point point(String id, Map<?, ?> map, String where, Map<String, String> worlds,
                               Predicate<String> knownWorld, List<String> warnings) {
        var world = world(map, where, worlds, knownWorld, warnings);
        if (world == null) {
            return null;
        }
        var x = number(map, "x");
        var y = number(map, "y");
        var z = number(map, "z");
        if (x == null || y == null || z == null) {
            warnings.add(where + ": x·y·z 좌표가 숫자로 필요합니다");
            return null;
        }
        var yaw = map.get("yaw") == null ? Double.valueOf(0) : number(map, "yaw");
        var pitch = map.get("pitch") == null ? Double.valueOf(0) : number(map, "pitch");
        if (yaw == null || pitch == null) {
            warnings.add(where + ": yaw·pitch는 숫자여야 합니다");
            return null;
        }
        Integer npc = null;
        if (map.get("npc") != null) {
            var value = number(map, "npc");
            if (value == null || value != Math.floor(value) || value < 0) {
                warnings.add(where + ": npc는 0 이상의 정수 NPC ID여야 합니다");
                return null;
            }
            npc = value.intValue();
        }
        return new Point(id, world, x, y, z, yaw.floatValue(), pitch.floatValue(), npc, text(map.get("note")));
    }

    private static Zone zone(String id, Map<?, ?> map, String where, Map<String, String> worlds,
                             Predicate<String> knownWorld, List<String> warnings) {
        var kind = text(map.get("kind"));
        if (!KIND.matcher(kind).matches()) {
            warnings.add(where + ": kind가 없거나 형식이 맞지 않습니다 (소문자·숫자·_·- 1~32자): " + kind);
            return null;
        }
        var world = world(map, where, worlds, knownWorld, warnings);
        if (world == null) {
            return null;
        }
        var min = blockCoordinates(map.get("min"));
        var max = blockCoordinates(map.get("max"));
        if (min == null || max == null) {
            warnings.add(where + ": min·max는 [x, y, z] 세 정수여야 합니다");
            return null;
        }
        return new Zone(id, kind, world, min[0], min[1], min[2], max[0], max[1], max[2], text(map.get("note")));
    }

    /** 논리 월드 이름이면 실제 이름으로 풀고, 아니면 실제 이름으로 본다 (LOC-REQ-001). 모르는 월드면 null. */
    private static String world(Map<?, ?> map, String where, Map<String, String> worlds, Predicate<String> knownWorld,
                                List<String> warnings) {
        var name = text(map.get("world"));
        if (name.isEmpty()) {
            warnings.add(where + ": world가 없습니다");
            return null;
        }
        var real = worlds.getOrDefault(name, name);
        if (!knownWorld.test(real)) {
            warnings.add(where + ": 모르는 world " + name + (real.equals(name) ? "" : " (" + real + ")"));
            return null;
        }
        return real;
    }

    private static int[] blockCoordinates(Object value) {
        if (!(value instanceof List<?> list) || list.size() != 3) {
            return null;
        }
        var result = new int[3];
        for (int i = 0; i < 3; i++) {
            var number = number(list.get(i));
            if (number == null || number != Math.floor(number) || Math.abs(number) > Integer.MAX_VALUE) {
                return null;
            }
            result[i] = number.intValue();
        }
        return result;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static Double number(Map<?, ?> map, String key) {
        return number(map.get(key));
    }

    private static Double number(Object value) {
        if (value == null) {
            return null;
        }
        double result;
        if (value instanceof Number number) {
            result = number.doubleValue();
        } else {
            try {
                result = Double.parseDouble(String.valueOf(value).trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return Double.isFinite(result) ? result : null;
    }

    public List<String> warnings() {
        return warnings;
    }

    public List<Point> points() {
        return List.copyOf(points.values());
    }

    public List<Zone> zones() {
        return List.copyOf(zones.values());
    }

    /** 이 용도의 구역들. 어느 월드의 것인지는 가리지 않는다. */
    public List<Zone> zones(String kind) {
        return zones.values().stream().filter(zone -> zone.kind().equals(kind)).toList();
    }

    /** ID는 대소문자를 가리지 않는다. */
    public Optional<Point> point(String id) {
        return Optional.ofNullable(points.get(key(id)));
    }

    /**
     * 같은 시설을 여러 곳에 둘 때 {@code id}에 번호를 붙여 저장한 나머지 지점 ID: {@code <id>_2}, {@code <id>_3} … 번호 순서.
     * {@code id}가 {@code _1}로 끝나면 {@code _1}을 뗀 이름에 번호를 붙인다 (repair_merchant_1 → repair_merchant_2). 번호가 비어도
     * 저장된 것을 모두 찾는다. {@code id} 자신은 넣지 않는다.
     */
    public List<String> numbered(String id) {
        var first = key(id);
        var prefix = (first.endsWith("_1") ? first.substring(0, first.length() - 2) : first) + "_";
        return points.keySet().stream()
                .filter(each -> each.startsWith(prefix) && NUMBER.matcher(each.substring(prefix.length())).matches())
                .sorted(java.util.Comparator.comparingInt(each -> Integer.parseInt(each.substring(prefix.length()))))
                .toList();
    }

    public Optional<Zone> zone(String id) {
        return Optional.ofNullable(zones.get(key(id)));
    }

    /**
     * {@code ref: <id>}를 풀 수 없는 이유 (경고 문구용). 지점이 필요한데 구역을 가리키거나 그 반대, 또는 없는 id.
     * 풀 수 있는 ref에는 쓰지 않는다.
     */
    public String refProblem(String id, boolean wantPoint) {
        var key = key(id);
        if (wantPoint && zones.containsKey(key)) {
            return "ref " + id + "는 구역입니다 (지점이 필요합니다)";
        }
        if (!wantPoint && points.containsKey(key)) {
            return "ref " + id + "는 지점입니다 (구역이 필요합니다)";
        }
        return "locations.yml에 " + (wantPoint ? "지점 " : "구역 ") + id + "이(가) 없습니다";
    }

    /** 논리 월드 이름에 대응하는 실제 월드 이름 (POL-102). worlds에 없으면 실제 이름으로 보고 그대로 돌려준다. */
    public String realWorld(String name) {
        return worlds.getOrDefault(name, name);
    }

    /**
     * 같은 실제 월드를 쓰는 논리 이름들 (worlds 순서). 섬을 아직 나누지 않아 island1·island2가 한 월드일 때
     * /shkmap이 어느 이름을 쓸지 안내하려고 쓴다.
     */
    public List<String> logicalWorlds(String realWorld) {
        return worlds.entrySet().stream().filter(entry -> entry.getValue().equals(realWorld)).map(Map.Entry::getKey).toList();
    }

    /** 실제 월드 이름에 대응하는 논리 이름 (/shkmap 출력용). 없으면 실제 이름 그대로. */
    public String logicalWorld(String realWorld) {
        for (var entry : worlds.entrySet()) {
            if (entry.getValue().equals(realWorld)) {
                return entry.getKey();
            }
        }
        return realWorld;
    }

    /**
     * 읽기 전용 NPC 불일치 점검 (LOC-REQ-007): {@code npc}가 있는 지점마다 NPC 월드가 다르거나 거리가
     * {@value #NPC_TOLERANCE}블록을 넘으면 경고 문구를 돌려준다. NPC·지점은 바꾸지 않는다.
     */
    public List<String> npcWarnings(NpcLookup lookup) {
        var result = new ArrayList<String>();
        for (var point : points.values()) {
            if (point.npcId() == null) {
                continue;
            }
            var where = "points." + point.id() + " (NPC " + point.npcId() + ")";
            var position = lookup.position(point.npcId());
            if (position.isEmpty()) {
                result.add(where + ": Citizens에 이 NPC가 없습니다");
                continue;
            }
            var npc = position.get();
            if (!npc.world().equals(point.world())) {
                result.add(where + ": NPC가 다른 월드에 있습니다 (NPC " + npc.world() + ", 지점 " + point.world() + ")");
            } else {
                double distance = Math.sqrt(point.distanceSquared(npc.x(), npc.y(), npc.z()));
                if (distance > NPC_TOLERANCE) {
                    result.add(where + ": NPC가 지점에서 " + String.format(Locale.ROOT, "%.1f", distance)
                            + "블록 떨어져 있습니다 (허용 " + NPC_TOLERANCE + "블록)");
                }
            }
        }
        return result;
    }

    private static String key(String id) {
        return id.toLowerCase(Locale.ROOT);
    }
}
