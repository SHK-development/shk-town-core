package kr.shkworld.shktown.core.civil;

import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.location.Zone;
import kr.shkworld.shktown.core.transit.BlockedState;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 경찰 순간이동 규칙 (CIVIL-REQ-024·026). Bukkit과 돈에 의존하지 않는다. {@code civil-service.yml}의
 * {@code police.teleport}를 읽고({@link #parse}), 설정이 가리키는 locations.yml 지점·구역을 풀어({@link #resolve})
 * 출발 가능 여부와 목적지를 판정한다.
 *
 * <p>출발은 본부·경찰서(출발 가능 시설)에서만 하고 파출소에서는 못 한다. 목적지는 설정한 모든 시설(파출소 포함)이다.
 * 좌표는 설정에 쓰지 않고 시설마다 locations.yml의 키({@code ref})만 쓴다: 지점이면 그 위치 {@code radius} 블록 안,
 * 구역이면 그 구역 안이 "그 시설에 있음"이다.
 */
public final class PoliceTeleport {
    private PoliceTeleport() {}

    /** 시설 종류. {@link #key}는 설정 값이자 메뉴 값(hq, office, post)이다. */
    public enum Kind {
        HQ("hq"), OFFICE("office"), POST("post");

        private final String key;

        Kind(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }

        /** 본부와 경찰서만 출발할 수 있다 (CIVIL-REQ-026). */
        public boolean canDepart() {
            return this != POST;
        }

        public static Optional<Kind> of(String text) {
            if (text == null) {
                return Optional.empty();
            }
            var lower = text.trim().toLowerCase(Locale.ROOT);
            for (var kind : values()) {
                if (kind.key.equals(lower)) {
                    return Optional.of(kind);
                }
            }
            return Optional.empty();
        }
    }

    /** 설정의 시설 한 줄. {@code radius}가 null이면 {@link Config#radius}를 쓴다. */
    public record Entry(String ref, String name, Kind kind, Integer radius) {}

    /**
     * @param fee        이용료(원, 1 이상) [확정] 500
     * @param radius     지점 시설에서 "그 시설에 있음"으로 보는 거리(블록) [임시]
     * @param searchRange 도착 지점에서 안전한 자리를 찾는 위아래 범위(블록) [임시]
     * @param blocked    이용할 수 없는 플레이어 상태 [임시]
     * @param entries    시설 목록 (비어 있으면 기능은 쉰다)
     */
    public record Config(long fee, int radius, int searchRange, Set<BlockedState> blocked,
                         List<Entry> entries) {
        public Config {
            blocked = Set.copyOf(blocked);
            entries = List.copyOf(entries);
        }
    }

    public static final long DEFAULT_FEE = 500;
    public static final int DEFAULT_RADIUS = 8;
    public static final int DEFAULT_SEARCH_RANGE = 3;
    static final int MAX_RADIUS = 128;
    static final int MAX_SEARCH_RANGE = 16;

    /** 설정이 없을 때 쓰는 값. 기본 파일(civil-service.yml)과 같다: 시설이 없어 기능이 쉰다. */
    public static Config defaults() {
        return new Config(DEFAULT_FEE, DEFAULT_RADIUS, DEFAULT_SEARCH_RANGE, EnumSet.allOf(BlockedState.class),
                List.of());
    }

    /**
     * {@code police.teleport} 구역을 읽는다. 잘못된 값은 경고를 남기고 기본값을 쓰며, 잘못된 시설은 그 항목만 건너뛴다.
     *
     * @param node     {@code police.teleport}의 맵 (없으면 빈 맵)
     * @param warnings 경고를 모은다
     */
    public static Config parse(Map<?, ?> node, List<String> warnings) {
        var base = defaults();
        return new Config(fee(node, warnings),
                bounded(node, "departure-radius", 1, MAX_RADIUS, base.radius(), warnings),
                bounded(node, "search-range", 0, MAX_SEARCH_RANGE, base.searchRange(), warnings),
                blocked(node, warnings), entries(node, warnings));
    }

    private static long fee(Map<?, ?> node, List<String> warnings) {
        var value = node.get("fee");
        if (value == null) {
            return DEFAULT_FEE;
        }
        var parsed = whole(value);
        if (parsed == null || parsed < 1) {
            warnings.add("teleport.fee: 1 이상의 정수여야 합니다 (" + value + "), 기본값 " + DEFAULT_FEE + " 사용");
            return DEFAULT_FEE;
        }
        return parsed;
    }

    private static int bounded(Map<?, ?> node, String key, int min, int max, int fallback, List<String> warnings) {
        var value = node.get(key);
        if (value == null) {
            return fallback;
        }
        var parsed = whole(value);
        if (parsed == null || parsed < min || parsed > max) {
            warnings.add("teleport." + key + ": " + min + "~" + max + "의 정수여야 합니다 (" + value + "), 기본값 " + fallback
                    + " 사용");
            return fallback;
        }
        return parsed.intValue();
    }

    private static Set<BlockedState> blocked(Map<?, ?> node, List<String> warnings) {
        var value = node.get("blocked-states");
        if (value == null) {
            return EnumSet.allOf(BlockedState.class);
        }
        if (!(value instanceof List<?> list)) {
            warnings.add("teleport.blocked-states: 목록이어야 합니다, 기본 목록 사용");
            return EnumSet.allOf(BlockedState.class);
        }
        var result = EnumSet.noneOf(BlockedState.class);
        for (var item : list) {
            var state = BlockedState.of(String.valueOf(item));
            if (state.isPresent()) {
                result.add(state.get());
            } else {
                warnings.add("teleport.blocked-states: 모르는 상태 " + item + " (건너뜀)");
            }
        }
        return result;
    }

    private static List<Entry> entries(Map<?, ?> node, List<String> warnings) {
        var value = node.get("facilities");
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            warnings.add("teleport.facilities: 목록이어야 합니다 (기능이 쉽니다)");
            return List.of();
        }
        var result = new ArrayList<Entry>();
        var seen = new LinkedHashSet<String>();
        int index = 0;
        for (var item : list) {
            index++;
            var where = "teleport.facilities[" + index + "]";
            if (!(item instanceof Map<?, ?> map)) {
                warnings.add(where + ": 항목 형식이 맞지 않습니다 (ref, name, kind 필요)");
                continue;
            }
            var ref = map.get("ref") == null ? "" : String.valueOf(map.get("ref")).trim().toLowerCase(Locale.ROOT);
            if (!LocationRegistry.validId(ref)) {
                warnings.add(where + ": ref는 locations.yml의 지점·구역 ID여야 합니다 (" + ref + ")");
                continue;
            }
            var kind = Kind.of(map.get("kind") == null ? null : String.valueOf(map.get("kind")));
            if (kind.isEmpty()) {
                warnings.add(where + " " + ref + ": kind는 hq, office, post 중 하나여야 합니다 (" + map.get("kind") + ")");
                continue;
            }
            if (!seen.add(ref)) {
                warnings.add(where + ": 중복 ref " + ref + " (건너뜀)");
                continue;
            }
            Integer radius = null;
            if (map.get("radius") != null) {
                var parsed = whole(map.get("radius"));
                if (parsed == null || parsed < 1 || parsed > MAX_RADIUS) {
                    warnings.add(where + " " + ref + ": radius는 1~" + MAX_RADIUS + "의 정수여야 합니다, 공통값 사용");
                } else {
                    radius = parsed.intValue();
                }
            }
            var name = map.get("name") == null ? "" : String.valueOf(map.get("name")).trim();
            result.add(new Entry(ref, name.isEmpty() ? ref : name, kind.get(), radius));
        }
        return result;
    }

    private static Long whole(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue() == Math.floor(number.doubleValue()) ? Long.valueOf(number.longValue()) : null;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // --- 시설 위치 풀기 ---

    /**
     * 풀린 시설. {@code zone}이 있으면 그 구역 안이 시설이고, 없으면 (x, y, z)에서 {@code radius} 블록 안이다.
     * 도착 위치는 지점이면 그 좌표와 방향, 구역이면 구역 바닥 중앙이다.
     */
    public record Place(String id, String name, Kind kind, String world, double x, double y, double z, float yaw,
                        float pitch, Zone zone, int radius) {
        public boolean contains(String world, double px, double py, double pz) {
            if (!this.world.equals(world)) {
                return false;
            }
            if (zone != null) {
                return zone.contains(world, (int) Math.floor(px), (int) Math.floor(py), (int) Math.floor(pz));
            }
            double dx = x - px, dy = y - py, dz = z - pz;
            return dx * dx + dy * dy + dz * dz <= (double) radius * radius;
        }

        double distanceSquared(double px, double py, double pz) {
            double dx = x - px, dy = y - py, dz = z - pz;
            return dx * dx + dy * dy + dz * dz;
        }
    }

    /** 레지스트리를 푼 결과. 풀지 못한 시설은 경고와 함께 빠진다. */
    public record Resolved(List<Place> places, List<String> warnings) {
        public Resolved {
            places = List.copyOf(places);
            warnings = List.copyOf(warnings);
        }

        public Optional<Place> place(String id) {
            if (id == null) {
                return Optional.empty();
            }
            var key = id.trim().toLowerCase(Locale.ROOT);
            return places.stream().filter(place -> place.id().equals(key)).findFirst();
        }

        /**
         * 플레이어가 지금 있는 시설. 여러 시설이 겹치면 가장 가까운 중심을 고른다 (겹치는 구역은 설정 실수이므로 결과만 정해 둔다).
         */
        public Optional<Place> at(String world, double x, double y, double z) {
            Place best = null;
            double bestDistance = Double.MAX_VALUE;
            for (var place : places) {
                if (place.contains(world, x, y, z)) {
                    double distance = place.distanceSquared(x, y, z);
                    if (best == null || distance < bestDistance) {
                        best = place;
                        bestDistance = distance;
                    }
                }
            }
            return Optional.ofNullable(best);
        }

        /** 본부 안인가. 등록한 본부가 없으면 비어 있다. */
        public Optional<Boolean> atHeadquarters(String world, double x, double y, double z) {
            var headquarters = places.stream().filter(place -> place.kind() == Kind.HQ).toList();
            return headquarters.isEmpty() ? Optional.empty()
                    : Optional.of(headquarters.stream().anyMatch(place -> place.contains(world, x, y, z)));
        }
    }

    /** 설정의 시설을 locations.yml로 푼다. 없는 키나 지점·구역이 아닌 키는 경고하고 그 시설만 건너뛴다. */
    public static Resolved resolve(Config config, LocationRegistry registry) {
        var places = new ArrayList<Place>();
        var warnings = new ArrayList<String>();
        for (var entry : config.entries()) {
            int radius = entry.radius() == null ? config.radius() : entry.radius();
            var point = registry.point(entry.ref());
            var zone = registry.zone(entry.ref());
            if (point.isPresent()) {
                var p = point.get();
                places.add(new Place(entry.ref(), entry.name(), entry.kind(), p.world(), p.x(), p.y(), p.z(), p.yaw(),
                        p.pitch(), null, radius));
            } else if (zone.isPresent()) {
                var z = zone.get();
                places.add(new Place(entry.ref(), entry.name(), entry.kind(), z.world(), (z.minX() + z.maxX() + 1) / 2.0,
                        z.minY(), (z.minZ() + z.maxZ() + 1) / 2.0, 0f, 0f, z, radius));
            } else {
                warnings.add("teleport.facilities " + entry.ref() + ": locations.yml에 이 키의 지점이나 구역이 없습니다 (건너뜀)");
            }
        }
        return new Resolved(places, warnings);
    }

    // --- 판정 ---

    /** 메뉴 값 {@code %shktown_police_tp_state%}. */
    public enum State {
        /** 출근 경찰이 아니다 (빈 값). */
        NOT_POLICE(""),
        /** 본부·경찰서에 있어 출발할 수 있다. */
        READY("ready"),
        /** 파출소에 있어 출발할 수 없다. */
        POST("post"),
        /** 어느 시설에도 없다. 메뉴는 이동 단추를 막는다 (명세 밖의 값). */
        AWAY("away");

        private final String key;

        State(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }
    }

    public static State state(boolean onDutyPolice, Optional<Place> here) {
        if (!onDutyPolice) {
            return State.NOT_POLICE;
        }
        return here.map(place -> place.kind().canDepart() ? State.READY : State.POST).orElse(State.AWAY);
    }

    public enum Refusal {
        /** 출근 중인 경찰이 아니다. */
        NOT_POLICE,
        /** 설정된 시설이 없어 기능이 쉰다. */
        IDLE,
        /** 기절 등 이용할 수 없는 상태다. */
        BLOCKED_STATE,
        UNKNOWN_DESTINATION,
        /** 어느 경찰 시설에도 있지 않다. */
        NOT_AT_FACILITY,
        /** 파출소에서는 출발할 수 없다. */
        FROM_POST,
        /** 이미 그 시설에 있다. */
        SAME_PLACE
    }

    public sealed interface Decision {
        record Accepted(Place from, Place to) implements Decision {}

        record Refused(Refusal reason, BlockedState state) implements Decision {
            public Refused(Refusal reason) {
                this(reason, null);
            }
        }
    }

    /**
     * 이동해도 되는가 (돈과 잔액은 보지 않는다). 순서: 출근 경찰 → 시설이 있음 → 이용 불가 상태 → 목적지 → 지금 있는 시설 →
     * 출발 가능 → 같은 시설.
     */
    public static Decision decide(Config config, Resolved resolved, boolean onDutyPolice, String destinationId,
                                  Optional<Place> here, Set<BlockedState> active) {
        if (!onDutyPolice) {
            return new Decision.Refused(Refusal.NOT_POLICE);
        }
        if (resolved.places().isEmpty()) {
            return new Decision.Refused(Refusal.IDLE);
        }
        for (var state : active) {
            if (config.blocked().contains(state)) {
                return new Decision.Refused(Refusal.BLOCKED_STATE, state);
            }
        }
        var destination = resolved.place(destinationId);
        if (destination.isEmpty()) {
            return new Decision.Refused(Refusal.UNKNOWN_DESTINATION);
        }
        if (here.isEmpty()) {
            return new Decision.Refused(Refusal.NOT_AT_FACILITY);
        }
        if (!here.get().kind().canDepart()) {
            return new Decision.Refused(Refusal.FROM_POST);
        }
        if (here.get().id().equals(destination.get().id())) {
            return new Decision.Refused(Refusal.SAME_PLACE);
        }
        return new Decision.Accepted(here.get(), destination.get());
    }

    // --- 메뉴 값 (PlaceholderAPI) ---

    /** 메뉴에 보여 주는 목적지 수. 메뉴 화면이 이만큼의 칸만 가진다. */
    public static final int MENU_SLOTS = 5;

    /**
     * {@code %shktown_police_tp_<key>%}의 값. 모르는 키는 null이다 (PlaceholderAPI가 자리표시자를 그대로 둔다).
     * {@code state}(ready|post|away|빈 값), {@code fee}(천 단위 쉼표, "원"은 메뉴가 붙인다), {@code fee_raw}(숫자 그대로),
     * {@code enough}(yes|no), {@code count}, {@code <n>_id|name|kind}
     * (n은 1부터 {@link #MENU_SLOTS}, 범위 밖이면 빈 문자열). 목적지 칸은 설정 순서이며 지금 있는 시설도 포함한다
     * (눌러도 {@link Refusal#SAME_PLACE}로 안내만 나온다).
     */
    public static String placeholder(String key, Config config, Resolved resolved, boolean onDutyPolice,
                                     Optional<Place> here, boolean enough) {
        switch (key) {
            case "state":
                return state(onDutyPolice, here).key();
            case "fee":
                return String.format(Locale.ROOT, "%,d", config.fee());
            case "fee_raw":
                return Long.toString(config.fee());
            case "enough":
                return enough ? "yes" : "no";
            case "count":
                return Integer.toString(resolved.places().size());
            default:
                break;
        }
        int cut = key.indexOf('_');
        if (cut <= 0) {
            return null;
        }
        int slot;
        try {
            slot = Integer.parseInt(key.substring(0, cut));
        } catch (NumberFormatException e) {
            return null;
        }
        var field = key.substring(cut + 1);
        if (!field.equals("id") && !field.equals("name") && !field.equals("kind")) {
            return null;
        }
        if (slot < 1 || slot > MENU_SLOTS || slot > resolved.places().size()) {
            return "";
        }
        var place = resolved.places().get(slot - 1);
        return switch (field) {
            case "id" -> place.id();
            case "name" -> place.name();
            default -> place.kind().key();
        };
    }
}
