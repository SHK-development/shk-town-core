package kr.shkworld.shktown.config.location;

import kr.shkworld.shktown.config.living.FarmingRulesLoader;
import kr.shkworld.shktown.config.living.LivingJobOffers;
import kr.shkworld.shktown.config.living.SlaughterRulesLoader;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules;
import kr.shkworld.shktown.core.location.LocationRegistry;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 콘텐츠 설정의 {@code ref:}가 locations.yml 레지스트리로 풀리고, 풀 수 없으면 그 항목만 경고하고 건너뛰는지 (LOC-REQ-005·006). */
class LocationRefsLoadersTest {
    private final List<String> warnings = new ArrayList<>();
    private final LocationRefs refs = new LocationRefs(registry(), warnings::add);

    private static LocationRegistry registry() {
        return LocationRegistry.parse(Map.of("city", "real_world"), Map.of(
                        "pen_spawn", Map.of("world", "city", "x", 10.5, "y", 64, "z", 20.5, "yaw", 90),
                        "pen_entry", Map.of("world", "city", "x", 12.5, "y", 64, "z", 20.5, "yaw", -90),
                        "pen_exit", Map.of("world", "city", "x", 30.5, "y", 64, "z", 20.5),
                        "other_world_point", Map.of("world", "nether", "x", 1, "y", 2, "z", 3)),
                Map.of("lake", Map.of("kind", "fishing", "world", "city", "min", List.of(10, 70, 10), "max", List.of(0, 60, 0)),
                        "farm", Map.of("kind", "farming", "world", "city", "min", List.of(0, 60, 0), "max", List.of(100, 70, 100))),
                world -> world.equals("real_world") || world.equals("nether"));
    }

    private static YamlConfiguration yaml(String text) throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return yaml;
    }

    private static YamlConfiguration resource(String name) throws Exception {
        var yaml = new YamlConfiguration();
        try (var reader = new InputStreamReader(Objects.requireNonNull(
                LocationRefsLoadersTest.class.getResourceAsStream("/" + name)), StandardCharsets.UTF_8)) {
            yaml.load(reader);
        }
        return yaml;
    }

    @Test
    void 납품_장소는_구역_ref로_받고_없는_ref는_그_장소만_건너뛴다() throws Exception {
        var offers = LivingJobOffers.load(yaml("""
                delivery:
                  timezone: Asia/Seoul
                  ends:
                    a: {item: 'shktown:x', amount: 1, money: 1}
                  places:
                    - {name: '낚시터', ref: lake}
                    - {name: '없는곳', ref: nowhere}
                    - {name: '인라인', world: w, min: [0, 0, 0], max: [1, 1, 1]}
                """), refs, "fishing");

        var delivery = offers.delivery().orElseThrow();
        assertEquals(2, delivery.places().size());
        assertTrue(delivery.atPlace("real_world", 5, 65, 5), "구역은 min·max 순서와 무관하게 정규화");
        assertFalse(delivery.atPlace("real_world", 11, 65, 5));
        assertTrue(delivery.atPlace("w", 1, 1, 1), "인라인 좌표는 그대로");
        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst().contains("nowhere"), warnings.getFirst());
    }

    @Test
    void 구역_kind가_기대와_달라도_경고만_하고_쓴다() throws Exception {
        var offers = LivingJobOffers.load(yaml("""
                delivery:
                  timezone: Asia/Seoul
                  ends:
                    a: {item: 'shktown:x', amount: 1, money: 1}
                  places:
                    - {name: '밭', ref: farm}
                """), refs, "mining");

        assertTrue(offers.delivery().orElseThrow().atPlace("real_world", 50, 65, 50));
        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst().contains("farming") && warnings.getFirst().contains("mining"), warnings.getFirst());
    }

    @Test
    void 납품_장소_ref에도_이름은_필요하고_지점_ref는_거부한다() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> LivingJobOffers.load(yaml("""
                delivery:
                  timezone: Asia/Seoul
                  ends:
                    a: {item: 'shktown:x', amount: 1, money: 1}
                  places:
                    - {ref: lake}
                """), refs, "fishing"));
        var offers = LivingJobOffers.load(yaml("""
                delivery:
                  timezone: Asia/Seoul
                  ends:
                    a: {item: 'shktown:x', amount: 1, money: 1}
                  places:
                    - {name: '지점', ref: pen_spawn}
                """), refs, "fishing");
        assertTrue(offers.delivery().orElseThrow().places().isEmpty());
        assertTrue(warnings.getFirst().contains("지점"), warnings.getFirst());
    }

    @Test
    void 농사_구역은_ref로_받는다() throws Exception {
        var config = resource("farming.yml");
        config.set("zone.ref", "farm");
        config.set("plots", List.of(Map.of("id", "A1", "x", 10, "y", 64, "z", 10)));

        var rules = FarmingRulesLoader.load(config, refs);

        assertEquals("real_world", rules.zone().world());
        assertEquals(100, rules.zone().maxX());
        assertEquals("real_world", rules.plots().getFirst().world());
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void 농사_구역_ref를_풀_수_없으면_경고하고_밭이_있으면_거부한다() throws Exception {
        var config = resource("farming.yml");
        config.set("zone.ref", "nowhere");
        assertNull(FarmingRulesLoader.load(config, refs).zone(), "밭이 없으면 구역 없이 읽는다");
        assertEquals(1, warnings.size());

        config.set("plots", List.of(Map.of("id", "A1", "x", 10, "y", 64, "z", 10)));
        assertThrows(IllegalArgumentException.class, () -> FarmingRulesLoader.load(config, refs));
    }

    @Test
    void 도축_우리는_지점_ref로_받고_world는_ref_지점에서_가져온다() throws Exception {
        var config = resource("skinning.yml");
        config.set("pen-rooms", null); // 직접 적은 우리만 본다
        config.set("pens", List.of(Map.of("id", "c1", "animal", "chicken",
                "spawn", Map.of("ref", "pen_spawn"), "entry", Map.of("ref", "pen_entry"), "exit", Map.of("ref", "pen_exit"))));

        var pen = SlaughterRulesLoader.load(config, refs).pens().getFirst();

        assertEquals("real_world", pen.world());
        assertEquals(10.5, pen.spawn().x());
        assertEquals(90f, pen.spawn().yaw());
        assertEquals(-90f, pen.entry().yaw());
        assertEquals(30.5, pen.exit().x());
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void 도축_우리는_ref와_인라인을_섞을_수_있다() throws Exception {
        var config = resource("skinning.yml");
        config.set("pens", List.of(Map.of("id", "c1", "animal", "chicken", "world", "real_world",
                "spawn", Map.of("ref", "pen_spawn"), "entry", List.of(1, 2, 3, 4), "exit", List.of(5, 6, 7))));

        var pen = SlaughterRulesLoader.load(config, refs).pens().getFirst();

        assertEquals(10.5, pen.spawn().x());
        assertEquals(1, pen.entry().x());
        assertEquals(4f, pen.entry().yaw());
        assertEquals(5, pen.exit().x());
    }

    @Test
    void 도축_우리는_풀_수_없거나_월드가_다르면_그_우리만_건너뛴다() throws Exception {
        var config = resource("skinning.yml");
        config.set("pen-rooms", null); // 직접 적은 우리만 본다
        config.set("pens", List.of(
                Map.of("id", "bad_ref", "animal", "chicken", "spawn", Map.of("ref", "nowhere"),
                        "entry", Map.of("ref", "pen_entry"), "exit", Map.of("ref", "pen_exit")),
                Map.of("id", "bad_world", "animal", "chicken", "world", "real_world",
                        "spawn", Map.of("ref", "other_world_point"), "entry", Map.of("ref", "pen_entry"),
                        "exit", Map.of("ref", "pen_exit")),
                Map.of("id", "ok", "animal", "chicken", "spawn", Map.of("ref", "pen_spawn"),
                        "entry", Map.of("ref", "pen_entry"), "exit", Map.of("ref", "pen_exit"))));

        var pens = SlaughterRulesLoader.load(config, refs).pens();

        assertEquals(List.of("ok"), pens.stream().map(pen -> pen.id()).toList());
        assertEquals(2, warnings.size());
    }

    @Test
    void 레지스트리_없이_읽는_기존_경로는_인라인_좌표만_받는다() throws Exception {
        var config = resource("skinning.yml");
        config.set("pens", List.of(Map.of("id", "c1", "animal", "chicken", "spawn", Map.of("ref", "x"),
                "entry", Map.of("ref", "y"), "exit", Map.of("ref", "z"))));
        assertTrue(SlaughterRulesLoader.load(config).pens().isEmpty());
    }

    @Test
    void refAt은_섹션_아래의_ref를_읽는다() throws Exception {
        var section = yaml("a: {ref: bank}\nb: {x: 1}");
        assertEquals("bank", LocationRefs.refAt(section, "a"));
        assertNull(LocationRefs.refAt(section, "b"));
        assertNull(LocationRefs.refAt(section, "none"));
    }

    @Test
    void 위치_ref는_없는_지점이면_경고하고_비어_있다() {
        assertTrue(refs.point("nowhere", "자리").isEmpty());
        assertTrue(refs.zone("pen_spawn", "자리", "").isEmpty(), "지점을 구역으로 쓰면 거부");
        assertEquals(2, warnings.size());
        assertTrue(refs.point("PEN_SPAWN", "자리").isPresent(), "ID는 대소문자 무시");
    }

    @Test
    void 로케이션스_맵은_중첩_섹션을_맵으로_바꾼다() throws Exception {
        var map = Locations.map(yaml("points:\n  a: {world: city, x: 1, y: 2, z: 3}\n").getConfigurationSection("points"));
        assertTrue(map.get("a") instanceof Map<?, ?>);
        assertEquals("city", ((Map<?, ?>) map.get("a")).get("world"));
        assertTrue(Locations.map(null).isEmpty());
    }

    @Test
    void 기본_locations_yml은_기본_논리_월드만_두고_비어_있다() throws Exception {
        var config = resource("locations.yml");
        var parsed = LocationRegistry.parse(Locations.map(config.getConfigurationSection("worlds")),
                Locations.map(config.getConfigurationSection("points")),
                Locations.map(config.getConfigurationSection("zones")), world -> true);
        assertEquals("world", config.getString("worlds.city"));
        assertTrue(parsed.points().isEmpty());
        assertTrue(parsed.zones().isEmpty());
        assertTrue(parsed.warnings().isEmpty());
    }

    /** 방 하나를 지어 복사한 우리: 1번 방 지점 셋과 2번 방 생성 지점만으로 나머지 방이 만들어진다. 배포 기본 설정 그대로 쓴다. */
    private List<SlaughterRules.Pen> rooms(Map<String, Object> points, String pens) throws Exception {
        var config = resource("skinning.yml");
        if (!pens.isEmpty()) {
            config.set("pens", yaml(pens).getMapList("pens"));
        }
        var registry = LocationRegistry.parse(Map.of(), points, Map.of(), world -> true);
        return SlaughterRulesLoader.load(config, new LocationRefs(registry, warnings::add)).pens();
    }

    private static Map<String, Object> at(String world, double x, double y, double z, float yaw) {
        return Map.of("world", world, "x", x, "y", y, "z", z, "yaw", yaw);
    }

    private static Map<String, Object> firstPigRoom() {
        return new HashMap<>(Map.of("pen_pig_1_spawn", at("island2", 10.7, 64, 20.5, 0),
                "pen_pig_1_entry", at("island2", 10.5, 64, 15.5, 90), "pen_pig_1_exit", at("island2", 0.5, 64, 0.5, 180)));
    }

    @Test
    void 복사한_방은_지점_네_개로_모두_열리고_퇴장은_함께_쓴다() throws Exception {
        var points = firstPigRoom();
        // 블록 안에서 다르게 서도(10.7 → 26.2) 간격은 블록 단위 16이다
        points.put("pen_pig_2_spawn", at("island2", 26.2, 64, 20.9, 45));
        var pens = rooms(points, "");

        assertEquals(List.of("pig-1", "pig-2", "pig-3", "pig-4", "pig-5"), pens.stream().map(pen -> pen.id()).toList());
        var last = pens.getLast();
        assertEquals("island2", last.world());
        assertEquals(new SlaughterRules.Point(74.7, 64, 20.5, 0), last.spawn());
        assertEquals(new SlaughterRules.Point(74.5, 64, 15.5, 90), last.entry());
        assertTrue(pens.stream().allMatch(pen -> pen.exit().equals(pens.getFirst().exit())));
        assertEquals(2, warnings.size(), "등록하지 않은 닭·소만 한 줄씩 알린다: " + warnings);
    }

    @Test
    void 간격을_잴_수_없으면_1번_방만_연다() throws Exception {
        assertEquals(List.of("pig-1"), rooms(firstPigRoom(), "").stream().map(pen -> pen.id()).toList());
        assertTrue(warnings.stream().anyMatch(line -> line.contains("pen_pig_2_spawn")), warnings.toString());

        var sameSpot = firstPigRoom();
        sameSpot.put("pen_pig_2_spawn", at("island2", 10.1, 64, 20.1, 0));
        assertEquals(1, rooms(sameSpot, "").size());
        var otherWorld = firstPigRoom();
        otherWorld.put("pen_pig_2_spawn", at("island1", 26.5, 64, 20.5, 0));
        assertEquals(1, rooms(otherWorld, "").size());
    }

    @Test
    void 일번_방_지점이_모자라면_열지_않고_빠진_지점을_알린다() throws Exception {
        var points = firstPigRoom();
        points.remove("pen_pig_1_exit");
        assertTrue(rooms(points, "").isEmpty());
        assertTrue(warnings.stream().anyMatch(line -> line.contains("pen_pig_1_exit") && !line.contains("pen_pig_1_entry")),
                warnings.toString());
    }

    @Test
    void 직접_적은_동물은_그_목록만_쓴다() throws Exception {
        var points = firstPigRoom();
        points.put("pen_pig_2_spawn", at("island2", 26.5, 64, 20.5, 0));
        var pens = rooms(points, """
                pens:
                  - {id: pig-1, animal: pig, world: island2, spawn: [1, 64, 1], entry: [2, 64, 2], exit: [9, 64, 9]}
                """);
        assertEquals(1, pens.size());
        assertEquals(1, pens.getFirst().spawn().x());
        assertTrue(warnings.stream().anyMatch(line -> line.contains("pens에서 pig 줄을 지우세요")), "무시한 이유를 알린다: " + warnings);
    }

    @Test
    void 방_구간이_없는_예전_설정은_배포_기본값으로_연다() throws Exception {
        var points = firstPigRoom();
        points.put("pen_pig_2_spawn", at("island2", 26.5, 64, 20.5, 0));
        var old = resource("skinning.yml");
        old.set("pen-rooms", null);
        old.setDefaults(resource("skinning.yml"));
        var registry = LocationRegistry.parse(Map.of(), points, Map.of(), world -> true);
        assertEquals(5, SlaughterRulesLoader.load(old, new LocationRefs(registry, warnings::add)).pens().size());
    }

    @Test
    void 다른_동물의_방과_겹치면_알린다() throws Exception {
        var points = firstPigRoom();
        points.put("pen_pig_2_spawn", at("island2", 26.5, 64, 20.5, 0));
        String cow = "pens:\n  - {id: cow-1, animal: cow, world: %s, spawn: [44, 64, 20], entry: [2, 64, 2], exit: [9, 64, 9]}\n";
        assertEquals(6, rooms(points, cow.formatted("island2")).size());
        assertEquals(1, warnings.stream().filter(line -> line.contains("pig-3") && line.contains("겹칩니다")).count(), warnings.toString());
        warnings.clear();
        rooms(points, cow.formatted("island1"));
        assertTrue(warnings.stream().noneMatch(line -> line.contains("겹칩니다")), warnings.toString());
    }

    @Test
    void 방_수가_잘못되면_거부한다() throws Exception {
        for (var bad : List.of("{pig: {count: 0}}", "{pig: {count: 101}}", "{pig: {count: 5, spread: -1}}", "{horse: {count: 5}}")) {
            var config = resource("skinning.yml");
            config.set("pen-rooms", null);
            config.createSection("pen-rooms", yaml("pen-rooms: " + bad).getConfigurationSection("pen-rooms").getValues(true));
            assertThrows(IllegalArgumentException.class, () -> SlaughterRulesLoader.load(config, refs), bad);
        }
    }
}
