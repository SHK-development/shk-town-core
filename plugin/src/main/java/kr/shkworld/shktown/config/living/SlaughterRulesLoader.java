package kr.shkworld.shktown.config.living;

import kr.shkworld.shktown.config.ServerYaml;
import kr.shkworld.shktown.config.location.LocationRefs;
import kr.shkworld.shktown.core.living.slaughter.PenRooms;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules.Animal;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules.ByProduct;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules.Health;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules.Pen;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules.Point;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules.Tickets;
import org.bukkit.configuration.ConfigurationSection;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static kr.shkworld.shktown.core.living.slaughter.SlaughterRules.MAX_GRADE;
import static kr.shkworld.shktown.core.living.slaughter.SlaughterRules.MIN_GRADE;
import static kr.shkworld.shktown.core.living.slaughter.SlaughterRules.basisPoints;

/** {@link SlaughterRules}를 {@code skinning.yml}에서 읽고 검증한다. 형식이 잘못되면 예외 (도축만 꺼짐). */
public final class SlaughterRulesLoader {
    private SlaughterRulesLoader() {}

    /** 위치 레지스트리 없이 읽는다: 우리의 {@code ref:}는 풀리지 않는다 (인라인 좌표만). */
    public static SlaughterRules load(ConfigurationSection config) {
        return load(config, LocationRefs.none());
    }

    /** @param refs 우리 spawn·entry·exit의 {@code {ref: <지점 id>}}를 푸는 위치 레지스트리 */
    public static SlaughterRules load(ConfigurationSection config, LocationRefs refs) {
        var animals = new LinkedHashMap<String, Animal>();
        var tags = new HashSet<String>();
        var section = require(config, "animals");
        for (String key : section.getKeys(false)) {
            var a = require(section, key);
            var byProducts = new ArrayList<ByProduct>();
            var byProductSection = a.getConfigurationSection("by-products");
            if (byProductSection != null) {
                for (String item : byProductSection.getKeys(false)) {
                    byProducts.add(new ByProduct(item, basisPoints(a.getCurrentPath() + ".by-products." + item,
                            byProductSection.getDouble(item))));
                }
            }
            var animal = new Animal(key, text(a, "name"), text(a, "mob"), text(a, "tag"), positive(a, "tickets"),
                    nonNegative(a, "attack"), positive(a, "xp"), text(a, "meat"), byProducts);
            if (!tags.add(animal.tag())) {
                throw new IllegalArgumentException("여러 동물에 같은 태그: " + animal.tag());
            }
            animals.put(key, animal);
        }
        if (animals.isEmpty()) {
            throw new IllegalArgumentException("도축 설정 animals가 비어 있습니다.");
        }
        var extra = new HashMap<Integer, Integer>();
        var extraSection = require(config, "extra-meat-chance");
        for (int grade = MIN_GRADE; grade <= MAX_GRADE; grade++) {
            if (!extraSection.contains(String.valueOf(grade))) {
                throw new IllegalArgumentException("도축 extra-meat-chance에 " + grade + "급이 없습니다.");
            }
            extra.put(grade, basisPoints("extra-meat-chance." + grade, extraSection.getDouble(String.valueOf(grade))));
        }
        var ticketSection = require(config, "tickets");
        var tickets = new Tickets(positive(ticketSection, "basic-price"), positive(ticketSection, "basic-daily"),
                positive(ticketSection, "extra-price"));
        var session = require(config, "session");
        var healthSection = require(config, "health");
        var health = new Health(positive(healthSection, "max"), nonNegative(healthSection, "fatal"));
        if (health.fatal() >= health.max()) {
            throw new IllegalArgumentException("도축 health.fatal은 max보다 작아야 합니다.");
        }
        var zone = ZoneId.of(text(config, "timezone"));
        var pens = new ArrayList<>(pens(config, animals, refs));
        pens.addAll(roomPens(config, animals, refs));
        warnOverlaps(pens, refs);
        return new SlaughterRules(animals, extra, tickets, positive(session, "daily-entries"),
                positive(session, "animals"), positive(session, "seconds"), health, positive(config, "experience-cap"),
                zone, pens);
    }

    private static final double DEFAULT_SPREAD = 3;

    private static final List<String> PEN_POINTS = List.of("spawn", "entry", "exit");

    /**
     * 우리 목록은 비어 있을 수 있다 (맵 제작 전: 입장 명령만 "준비 중"). id는 겹치면 안 된다. spawn·entry·exit는
     * 좌표 목록 대신 {@code {ref: <지점 id>}}를 쓸 수 있다 (locations.md). 이때 world는 생략할 수 있고(첫 ref 지점의 월드),
     * 있으면 모든 ref 지점이 그 월드여야 한다. 풀 수 없거나 월드가 다른 우리는 경고하고 그 우리만 건너뛴다.
     */
    private static List<Pen> pens(ConfigurationSection config, Map<String, Animal> animals, LocationRefs refs) {
        var result = new ArrayList<Pen>();
        var ids = new HashSet<String>();
        for (var raw : config.getMapList("pens")) {
            var map = new LinkedHashMap<String, Object>();
            raw.forEach((k, v) -> map.put(String.valueOf(k), v));
            String id = String.valueOf(map.getOrDefault("id", ""));
            String animal = String.valueOf(map.getOrDefault("animal", ""));
            String world = String.valueOf(map.getOrDefault("world", ""));
            var refPoints = refPoints(refs, id, map);
            if (refPoints == null) {
                continue;
            }
            if (world.isBlank() && !refPoints.isEmpty()) {
                world = refPoints.values().iterator().next().world();
            }
            if (id.isBlank() || world.isBlank() || !animals.containsKey(animal)) {
                throw new IllegalArgumentException("도축 우리 설정이 잘못되었습니다 (id·world 필요, animal은 animals의 키): " + map);
            }
            if (!ids.add(id)) {
                throw new IllegalArgumentException("중복된 도축 우리 id: " + id);
            }
            var penWorld = world;
            if (refPoints.values().stream().anyMatch(found -> !found.world().equals(penWorld))) {
                refs.warn("skinning.yml pens[" + id + "]: ref 지점의 월드가 우리 world(" + world + ")와 다릅니다. 이 우리를 건너뜁니다.");
                continue;
            }
            result.add(new Pen(id, animal, world, penPoint(id, map, "spawn", refPoints), spread(id, map),
                    penPoint(id, map, "entry", refPoints), penPoint(id, map, "exit", refPoints)));
        }
        return result;
    }

    private static final int MAX_ROOMS = 100;

    /**
     * {@code pen-rooms.<동물>: {count, spread}}: 방 하나를 같은 간격으로 복사해 지은 우리들. 지점은 정해진 ID로 찾는다.
     * {@code pen_<동물>_1_spawn|entry|exit}와 간격을 재는 {@code pen_<동물>_2_spawn}. 등록이 모자라면 경고하고, 1번 방만이라도
     * 쓸 수 있으면 1번 방만 연다. {@code pens}에 직접 적은 동물은 그 목록만 쓰고, 방 지점까지 등록돼 있으면 무시했다고
     * 알린다. 구간이 없는 예전 설정 파일은 배포 기본값을 쓴다.
     */
    private static List<Pen> roomPens(ConfigurationSection config, Map<String, Animal> animals, LocationRefs refs) {
        var section = ServerYaml.sectionOrDefault(config, "pen-rooms");
        if (section == null) {
            return List.of();
        }
        var listed = new HashSet<String>();
        config.getMapList("pens").forEach(raw -> listed.add(String.valueOf(raw.get("animal"))));
        var result = new ArrayList<Pen>();
        for (String animal : section.getKeys(false)) {
            var room = require(section, animal);
            if (!animals.containsKey(animal)) {
                throw new IllegalArgumentException("도축 pen-rooms의 동물은 animals의 키여야 합니다: " + animal);
            }
            int count = positive(room, "count");
            if (count > MAX_ROOMS) {
                throw new IllegalArgumentException("도축 pen-rooms." + animal + ".count는 " + MAX_ROOMS + " 이하입니다: " + count);
            }
            double spread = spread(animal, room.getValues(false));
            if (!listed.contains(animal)) {
                result.addAll(rooms(animal, count, spread, refs));
            } else if (refs.find("pen_" + animal + "_1_spawn").isPresent()) {
                refs.warn("skinning.yml pens에 " + animal + " 우리가 직접 적혀 있어 등록한 pen_" + animal
                        + "_1_spawn 등 방 지점을 쓰지 않습니다. 복사한 방을 열려면 pens에서 " + animal + " 줄을 지우세요.");
            }
        }
        return result;
    }

    private static List<Pen> rooms(String animal, int count, double spread, LocationRefs refs) {
        String where = "skinning.yml pen-rooms." + animal;
        String first = "pen_" + animal + "_1_";
        var missing = PEN_POINTS.stream().map(key -> first + key).filter(id -> refs.find(id).isEmpty()).toList();
        if (!missing.isEmpty()) {
            refs.warn(where + ": 지점 " + String.join(", ", missing) + "이(가) 없어 우리를 열지 않습니다. /shkmap set <지점> <사유>로 등록하세요.");
            return List.of();
        }
        var spawn = refs.find(first + "spawn").orElseThrow();
        var entry = refs.find(first + "entry").orElseThrow();
        var exit = refs.find(first + "exit").orElseThrow();
        if (!entry.world().equals(spawn.world()) || !exit.world().equals(spawn.world())) {
            refs.warn(where + ": 1번 방의 생성·입장·퇴장 지점이 서로 다른 월드에 있어 우리를 열지 않습니다.");
            return List.of();
        }
        var room = new Pen(PenRooms.id(animal, 1), animal, spawn.world(), penPoint(spawn), spread, penPoint(entry), penPoint(exit));
        if (count == 1) {
            return List.of(room);
        }
        String secondId = "pen_" + animal + "_2_spawn";
        var second = refs.find(secondId);
        if (second.isEmpty() || !second.get().world().equals(spawn.world())) {
            refs.warn(where + ": 방 간격을 잴 지점 " + secondId + "이(가) 1번 방과 같은 월드에 없어 1번 방만 엽니다.");
            return List.of(room);
        }
        var step = PenRooms.Step.between(room.spawn(), penPoint(second.get()));
        if (step.isZero()) {
            refs.warn(where + ": " + secondId + "이(가) 1번 방과 같은 자리라 1번 방만 엽니다.");
            return List.of(room);
        }
        if (step.overlaps(spread)) {
            refs.warn(where + ": 방 간격이 좁아 이웃한 방의 동물 생성 범위(spread " + spread + ")가 겹칩니다.");
        }
        return PenRooms.copies(room, step, count);
    }

    /** 서로 다른 동물의 우리가 겹치면 동물 쌍마다 한 번 알린다 (같은 동물의 복사 간격은 {@link #rooms}가 본다). */
    private static void warnOverlaps(List<Pen> pens, LocationRefs refs) {
        var told = new HashSet<String>();
        for (int i = 0; i < pens.size(); i++) {
            for (int j = i + 1; j < pens.size(); j++) {
                var a = pens.get(i);
                var b = pens.get(j);
                if (!a.animal().equals(b.animal()) && PenRooms.overlap(a, b) && told.add(a.animal() + "," + b.animal())) {
                    refs.warn("skinning.yml: 도축 우리 " + a.id() + ", " + b.id()
                            + "의 동물 생성 범위가 겹칩니다. 방 위치나 count를 확인하세요.");
                }
            }
        }
    }

    private static Point penPoint(kr.shkworld.shktown.core.location.Point at) {
        return new Point(at.x(), at.y(), at.z(), at.yaw());
    }

    /** 우리의 {@code {ref: ...}} 지점을 푼다. 하나라도 풀 수 없으면(경고를 남김) null, ref가 없으면 빈 맵. */
    private static Map<String, kr.shkworld.shktown.core.location.Point> refPoints(LocationRefs refs, String pen,
                                                                                  Map<String, Object> map) {
        var found = new LinkedHashMap<String, kr.shkworld.shktown.core.location.Point>();
        boolean failed = false;
        for (var key : PEN_POINTS) {
            if (map.get(key) instanceof Map<?, ?> value && value.containsKey("ref")) {
                var point = refs.point(String.valueOf(value.get("ref")).trim(), "skinning.yml pens[" + pen + "]." + key);
                if (point.isPresent()) {
                    found.put(key, point.get());
                } else {
                    failed = true;
                }
            }
        }
        return failed ? null : found;
    }

    private static Point penPoint(String pen, Map<String, Object> map, String key,
                                  Map<String, kr.shkworld.shktown.core.location.Point> refPoints) {
        var ref = refPoints.get(key);
        return ref == null ? point(pen, map, key) : penPoint(ref);
    }

    /** spread는 선택이다 (기본 {@value #DEFAULT_SPREAD}블록). 0이면 spawn 한 점에 생성한다. */
    private static double spread(String pen, Map<String, Object> map) {
        Object value = map.get("spread");
        if (value == null) {
            return DEFAULT_SPREAD;
        }
        if (!(value instanceof Number number) || number.doubleValue() < 0 || number.doubleValue() > 32) {
            throw new IllegalArgumentException("도축 우리 " + pen + "의 spread는 0~32 사이 숫자입니다: " + value);
        }
        return number.doubleValue();
    }

    private static Point point(String pen, Map<String, Object> map, String key) {
        if (!(map.get(key) instanceof List<?> list) || list.size() < 3 || list.size() > 4) {
            throw new IllegalArgumentException("도축 우리 " + pen + "의 " + key + "는 [x, y, z] 또는 [x, y, z, yaw]입니다.");
        }
        var values = new double[4];
        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof Number number)) {
                throw new IllegalArgumentException("도축 우리 " + pen + "의 " + key + "에 숫자가 아닌 값이 있습니다.");
            }
            values[i] = number.doubleValue();
        }
        return new Point(values[0], values[1], values[2], (float) values[3]);
    }

    private static ConfigurationSection require(ConfigurationSection section, String key) {
        var child = section.getConfigurationSection(key);
        if (child == null) {
            throw new IllegalArgumentException("필수 설정이 비어 있습니다: " + path(section, key));
        }
        return child;
    }

    private static String text(ConfigurationSection section, String key) {
        String value = section.getString(key, "");
        if (value.isBlank()) {
            throw new IllegalArgumentException("필수 설정이 비어 있습니다: " + path(section, key));
        }
        return value;
    }

    private static int positive(ConfigurationSection section, String key) {
        int value = kr.shkworld.shktown.config.ConfigInts.require(section, key);
        if (value <= 0) {
            throw new IllegalArgumentException("양수 설정이 필요합니다: " + path(section, key));
        }
        return value;
    }

    private static int nonNegative(ConfigurationSection section, String key) {
        if (!section.isInt(key) || section.getInt(key) < 0) {
            throw new IllegalArgumentException("0 이상의 정수 설정이 필요합니다: " + path(section, key));
        }
        return section.getInt(key);
    }

    private static String path(ConfigurationSection section, String key) {
        return section.getCurrentPath().isEmpty() ? key : section.getCurrentPath() + "." + key;
    }
}
