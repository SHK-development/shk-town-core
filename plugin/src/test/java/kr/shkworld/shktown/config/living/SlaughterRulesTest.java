package kr.shkworld.shktown.config.living;

import kr.shkworld.shktown.core.living.slaughter.PenPool;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules;
import kr.shkworld.shktown.core.living.slaughter.SlaughterSession;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 도축 규칙 (slaughter.md 3장): 기본 설정이 기획표와 같고, 보상·가상 체력·우리 배정이 경계에서 맞으며, 잘못된 설정은 거부한다. */
class SlaughterRulesTest {
    private static final String PENS = """
            pens:
              - {id: c1, animal: chicken, world: w, spawn: [0, 64, 0], entry: [2, 64, 0, 90], exit: [10, 64, 0]}
              - {id: c2, animal: chicken, world: w, spawn: [20, 64, 0], entry: [22, 64, 0], exit: [10, 64, 0]}
            """;

    private static YamlConfiguration defaults() throws Exception {
        var yaml = new YamlConfiguration();
        try (var reader = new InputStreamReader(Objects.requireNonNull(
                SlaughterRulesTest.class.getResourceAsStream("/skinning.yml")), StandardCharsets.UTF_8)) {
            yaml.load(reader);
        }
        return yaml;
    }

    private static SlaughterRules rules(String override) throws Exception {
        var yaml = defaults();
        var extra = new YamlConfiguration();
        extra.loadFromString(override);
        for (String key : extra.getKeys(true)) {
            if (!extra.isConfigurationSection(key)) {
                yaml.set(key, extra.get(key));
            }
        }
        return SlaughterRulesLoader.load(yaml);
    }

    /** nextInt가 항상 같은 값을 돌려주는 난수. */
    private static RandomGenerator always(int value) {
        return new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new UnsupportedOperationException();
            }

            @Override
            public int nextInt(int bound) {
                return value;
            }
        };
    }

    @Test
    void defaultsMatchTheDesign() throws Exception {
        var rules = rules("");
        var cow = rules.animal("cow").orElseThrow();
        assertEquals(3, cow.tickets());
        assertEquals(6, cow.attack());
        assertEquals(5, cow.xp());
        assertEquals(1, rules.animal("chicken").orElseThrow().tickets());
        assertEquals(1500, rules.extraMeat().get(5), "5급 추가 고기 15%");
        assertEquals(300, rules.extraMeat().get(9), "9급 추가 고기 3%");
        assertEquals(new SlaughterRules.Tickets(100_000, 3, 200_000), rules.tickets());
        assertEquals(3, rules.dailyEntries());
        assertEquals(10, rules.animalsPerPen());
        assertEquals(300, rules.seconds());
        assertEquals(15_000, rules.experienceCap());
        assertTrue(rules.pens().isEmpty(), "우리는 맵이 정해지면 채운다");
        assertEquals(Optional.of(rules.animal("pig").orElseThrow()), rules.animalByTag(java.util.Set.of("x", "shk_slaughter_pig")));
    }

    @Test
    void rewardsAtProbabilityBoundaries() throws Exception {
        var rules = rules("");
        var chicken = rules.animal("chicken").orElseThrow();
        // 299 < 300(9급 3%): 추가 고기, 깃털 10%(1000)·달걀 50%(5000)도 모두 당첨
        assertEquals(Map.of("shktown:slaughter_raw_chicken", 2, "shktown:slaughter_feather", 1, "shktown:slaughter_egg", 1),
                rules.rewards(chicken, 9, always(299)));
        // 300은 9급 추가 고기 확률(3%) 밖, 부산물은 둘 다 안
        assertEquals(Map.of("shktown:slaughter_raw_chicken", 1, "shktown:slaughter_feather", 1, "shktown:slaughter_egg", 1),
                rules.rewards(chicken, 9, always(300)));
        assertEquals(2, rules.rewards(chicken, 5, always(1499)).get("shktown:slaughter_raw_chicken"), "5급 15%");
        assertEquals(1, rules.rewards(chicken, 5, always(1500)).get("shktown:slaughter_raw_chicken"));
        assertEquals(Map.of("shktown:slaughter_raw_chicken", 1), rules.rewards(chicken, 9, always(9999)), "모두 빗나감");
    }

    @Test
    void virtualHealthKillsAtTheFatalLine() throws Exception {
        var rules = rules("");
        var session = new SlaughterSession(UUID.randomUUID(), rules.animal("cow").orElseThrow(), null, 27, 0);
        assertFalse(session.hit(rules, 6), "27 → 21: 아직 살아 있음");
        assertFalse(session.hit(rules, 20), "21 → 1: 0이 되기 전에는 살아 있음 (POL-105, 예전 20 이하 즉사 폐지)");
        assertTrue(session.hit(rules, 1), "1 → 0: 0에 닿으면 즉사");
        assertEquals(0, rules.afterHit(3, 6), "음수로 내려가지 않음");
        assertTrue(session.end(SlaughterSession.End.DIED));
        assertFalse(session.end(SlaughterSession.End.TIMEOUT), "종료는 한 번만");
        assertFalse(session.hit(rules, 50), "끝난 세션은 피해를 받지 않음");
    }

    @Test
    void animalBelongsOnlyWhenSessionIdOwnerAndEntityAllMatch() throws Exception {
        var cow = rules("").animal("cow").orElseThrow();
        var owner = UUID.randomUUID();
        var mine = new SlaughterSession(owner, cow, null, 27, 0);
        var other = new SlaughterSession(owner, cow, null, 27, 0);
        var animal = UUID.randomUUID();
        mine.spawned(animal);

        assertFalse(mine.id().equals(other.id()), "같은 플레이어라도 세션마다 ID가 다르다");
        assertTrue(mine.owns(mine.id(), owner, animal));
        assertFalse(mine.owns(other.id(), owner, animal), "이전·다른 세션 ID가 기록된 동물");
        assertFalse(mine.owns(mine.id(), UUID.randomUUID(), animal), "소유자 기록이 다름");
        assertFalse(mine.owns(mine.id(), owner, UUID.randomUUID()), "이 세션이 생성하지 않은 엔티티");
        assertTrue(mine.kill(animal));
        assertFalse(mine.owns(mine.id(), owner, animal), "처치 후에는 더 이상 세션 동물이 아니다");
    }

    @Test
    void penPoolGivesEachPlayerOneFreePen() throws Exception {
        var rules = rules(PENS);
        var pool = new PenPool(rules.pens());
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var first = pool.reserve("chicken", a).orElseThrow();
        assertTrue(pool.reserve("chicken", a).isEmpty(), "한 사람은 우리 하나");
        var second = pool.reserve("chicken", b).orElseThrow();
        assertFalse(first.id().equals(second.id()));
        assertTrue(pool.reserve("chicken", UUID.randomUUID()).isEmpty(), "빈 우리 없음");
        pool.release(first, b);
        assertEquals(0, pool.free("chicken"), "남의 우리는 반납하지 못한다");
        pool.release(first, a);
        assertEquals(1, pool.free("chicken"));
        assertEquals(90f, rules.pens().getFirst().entry().yaw());
    }

    @Test
    void invalidConfigurationIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> rules("health: {max: 100, fatal: 100}"));
        assertThrows(IllegalArgumentException.class, () -> rules("animals.pig.tag: shk_slaughter_chicken"));
        assertThrows(IllegalArgumentException.class, () -> rules("animals.cow.tickets: 0"));
        assertThrows(IllegalArgumentException.class, () -> rules("animals.cow.by-products: {'shktown:x': 100.001}"));
        assertThrows(IllegalArgumentException.class, () -> rules("""
                pens:
                  - {id: x, animal: horse, world: w, spawn: [0, 0, 0], entry: [0, 0, 0], exit: [0, 0, 0]}
                """));
        assertThrows(IllegalArgumentException.class, () -> rules("""
                pens:
                  - {id: x, animal: cow, world: w, spawn: [0, 0], entry: [0, 0, 0], exit: [0, 0, 0]}
                """));
        assertThrows(IllegalArgumentException.class, () -> rules("""
                pens:
                  - {id: x, animal: cow, world: w, spawn: [0, 0, 0], entry: [0, 0, 0], exit: [0, 0, 0]}
                  - {id: x, animal: cow, world: w, spawn: [0, 0, 0], entry: [0, 0, 0], exit: [0, 0, 0]}
                """));
    }

    /** 동물 10마리가 한 점에 겹치지 않도록 생성 중심에서 반경 안에 퍼뜨린다. spread 0은 한 점. */
    @Test
    void penScattersSpawnPointsWithinSpread() {
        var spawn = new SlaughterRules.Point(100, 64, 200, 0);
        var spread = new SlaughterRules.Pen("p", "cow", "w", spawn, 3, spawn, spawn);
        var fixed = new SlaughterRules.Pen("p", "cow", "w", spawn, 0, spawn, spawn);
        var random = new java.util.Random(1);
        var distinct = new java.util.HashSet<SlaughterRules.Point>();

        for (int i = 0; i < 50; i++) {
            var point = spread.scatter(random);
            assertTrue(Math.abs(point.x() - 100) <= 3 && Math.abs(point.z() - 200) <= 3);
            assertEquals(64, point.y());
            distinct.add(point);
            assertEquals(spawn, fixed.scatter(random));
        }
        assertTrue(distinct.size() > 40);
    }

    /** QA S-3: 세션 없이 우리 안(생성 반경·입장 위치 + 1블록, 높이 ±3)에 있으면 출구로 옮길 대상이다. 출구·우리 밖은 아니다. */
    @Test
    void penEnclosesSpawnAreaAndEntryButNotExitOrOutside() {
        var p = (java.util.function.Function<double[], SlaughterRules.Point>) v -> new SlaughterRules.Point(v[0], v[1], v[2], 0);
        var pen = new SlaughterRules.Pen("chicken-1", "chicken", "world", p.apply(new double[]{100, 64, 200}), 4,
                p.apply(new double[]{98, 64, 200}), p.apply(new double[]{80, 64, 200}));
        assertTrue(pen.encloses(p.apply(new double[]{100, 64, 200})), "생성 중심");
        assertTrue(pen.encloses(p.apply(new double[]{98, 64, 200})), "입장 위치");
        assertTrue(pen.encloses(p.apply(new double[]{104.9, 65, 195.5})), "반경 4 + 여유 1 안");
        assertFalse(pen.encloses(p.apply(new double[]{80, 64, 200})), "출구");
        assertFalse(pen.encloses(p.apply(new double[]{106, 64, 200})), "반경 밖");
        assertFalse(pen.encloses(p.apply(new double[]{100, 70, 200})), "위층");
        // 입장 위치가 생성 반경보다 멀면 그만큼 넓힌다
        var wide = new SlaughterRules.Pen("pig-1", "pig", "world", p.apply(new double[]{0, 64, 0}), 2,
                p.apply(new double[]{0, 64, 7}), p.apply(new double[]{0, 64, 30}));
        assertTrue(wide.encloses(p.apply(new double[]{0, 64, 7.5})));
        // 출구가 판정 범위 안이면(설정 실수) 옮겨도 소용없으므로 판정하지 않는다
        var bad = new SlaughterRules.Pen("cow-1", "cow", "world", p.apply(new double[]{0, 64, 0}), 4,
                p.apply(new double[]{1, 64, 0}), p.apply(new double[]{2, 64, 0}));
        assertFalse(bad.encloses(p.apply(new double[]{0, 64, 0})));
    }
}
