package kr.shkworld.shktown.config.living;

import kr.shkworld.shktown.core.living.farming.FarmingRules;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 농사 규칙 (farming.md): 기본 설정이 기획표와 같고, 잘못된 설정은 시작 시 거부한다. */
class FarmingRulesTest {
    private static final String ZONE = """
            zone: {world: farm, min: [0, 60, 0], max: [100, 70, 100]}
            plots:
              - {id: A1, x: 10, y: 64, z: 10}
              - {id: A2, x: 15, y: 64, z: 10}
            """;

    private static YamlConfiguration defaults() throws Exception {
        var yaml = new YamlConfiguration();
        try (var reader = new InputStreamReader(Objects.requireNonNull(
                FarmingRulesTest.class.getResourceAsStream("/farming.yml")), StandardCharsets.UTF_8)) {
            yaml.load(reader);
        }
        return yaml;
    }

    /** 기본 설정에 구역·밭(또는 다른 덮어쓰기)을 얹는다. */
    private static FarmingRules rules(String override) throws Exception {
        var yaml = defaults();
        var extra = new YamlConfiguration();
        extra.loadFromString(override);
        for (String key : extra.getKeys(true)) {
            if (!extra.isConfigurationSection(key)) {
                yaml.set(key, extra.get(key));
            }
        }
        return FarmingRulesLoader.load(yaml);
    }

    /** 구역을 옮기면 밖에 남은 밭 때문에 농사는 설정을 거절하지만, /shkmap plots는 그 밭만 따로 받아 정리한다. */
    @Test
    void plotsOutsideTheZoneCanBeCollectedInsteadOfRejected() throws Exception {
        var yaml = defaults();
        var extra = new YamlConfiguration();
        extra.loadFromString(ZONE + "  - {id: OLD, x: 10, y: -61, z: 10}\n");
        yaml.set("zone.world", "farm");
        yaml.set("zone.min", extra.get("zone.min"));
        yaml.set("zone.max", extra.get("zone.max"));
        yaml.set("plots", extra.get("plots"));
        assertThrows(IllegalArgumentException.class, () -> FarmingRulesLoader.load(yaml));
        var outside = new java.util.ArrayList<FarmingRules.Plot>();
        var rules = FarmingRulesLoader.load(yaml, kr.shkworld.shktown.config.location.LocationRefs.none(), outside::add);
        assertEquals(java.util.List.of("A1", "A2"), rules.plots().stream().map(FarmingRules.Plot::id).toList());
        assertEquals(java.util.List.of("OLD"), outside.stream().map(FarmingRules.Plot::id).toList());
    }

    /** 고정 순서로 값을 돌려주는 난수 (낫 판정, 2배 판정 순). */
    private static RandomGenerator fixed(int... values) {
        var iterator = java.util.Arrays.stream(values).iterator();
        return new RandomGenerator() {
            @Override
            public long nextLong() {
                throw new UnsupportedOperationException();
            }

            @Override
            public int nextInt(int bound) {
                return iterator.next();
            }
        };
    }

    @Test
    void defaultsMatchThePlan() throws Exception {
        var rules = FarmingRulesLoader.load(defaults());
        assertEquals(9, rules.crops().size());
        var soybean = rules.crop("soybean").orElseThrow();
        assertEquals(new FarmingRules.Crop("soybean", "shktown:soybean_seeds", "shktown:soybean", 9, 1800, 5), soybean,
                "기존 콩 ID 유지 (DEC-011)");
        assertEquals(5400, rules.crop("shk_potato").orElseThrow().seconds());
        assertEquals(30, rules.crop("shk_sweet_potato").orElseThrow().xp());
        assertEquals(0, rules.chances().get(9));
        assertEquals(600, rules.chances().get(5), "5급 6%");
        assertEquals(100, rules.sickles().get("shktown:farming_sickle_e"));
        assertEquals(200, rules.sickles().get("shktown:farming_sickle_d"));
        assertEquals(new FarmingRules.Deed(1, "shktown:farming_plot_deed_1", 10_000, 9), rules.deeds().get(1));
        assertEquals(new FarmingRules.Deed(2, "shktown:farming_plot_deed_2", 500_000, 5), rules.deeds().get(2));
        assertEquals(null, rules.zone(), "맵 전에는 구역 없음");
        assertTrue(rules.plots().isEmpty());
    }

    /** 상위 등급(숫자가 작음)은 하위 작물을 계속 재배한다. 해금 등급 경계. */
    @Test
    void plantingFollowsUnlockGrade() throws Exception {
        var rules = FarmingRulesLoader.load(defaults());
        var tomato = rules.crop("shk_tomato").orElseThrow();
        assertFalse(FarmingRules.canPlant(9, tomato));
        assertTrue(FarmingRules.canPlant(8, tomato));
        assertTrue(FarmingRules.canPlant(5, tomato));
        assertTrue(FarmingRules.canPlant(9, rules.crop("soybean").orElseThrow()));
        assertFalse(FarmingRules.canPlant(6, rules.crop("shk_potato").orElseThrow()));
    }

    /** 현실 시간 기준 성장: 29:59는 미완, 30:00부터 수확. 오프라인으로 몇 시간 지나도 다 자란 상태. */
    @Test
    void growthUsesRealTime() throws Exception {
        var soybean = FarmingRulesLoader.load(defaults()).crop("soybean").orElseThrow();
        long planted = 1_000_000;
        assertFalse(FarmingRules.ripe(planted, planted + 1_799_999, soybean));
        assertEquals(1, FarmingRules.remainingSeconds(planted, planted + 1_799_999, soybean));
        assertTrue(FarmingRules.ripe(planted, planted + 1_800_000, soybean));
        assertTrue(FarmingRules.ripe(planted, planted + 10 * 3_600_000L, soybean));
        assertEquals(0, FarmingRules.remainingSeconds(planted, planted + 1_800_000, soybean));
        assertEquals(1800, FarmingRules.remainingSeconds(planted, planted, soybean));
    }

    /** 외형 단계: 마지막 단계는 다 자란 뒤에만, 시계가 거꾸로 가도 음수가 아니다. */
    @Test
    void visualPointNeverShowsRipeEarly() throws Exception {
        var soybean = FarmingRulesLoader.load(defaults()).crop("soybean").orElseThrow();
        long planted = 0;
        assertEquals(0, FarmingRules.visualPoint(planted, -5_000, soybean, 3));
        assertEquals(0, FarmingRules.visualPoint(planted, 599_999, soybean, 3));
        assertEquals(1, FarmingRules.visualPoint(planted, 600_000, soybean, 3));
        assertEquals(2, FarmingRules.visualPoint(planted, 1_799_999, soybean, 3));
        assertEquals(3, FarmingRules.visualPoint(planted, 1_800_000, soybean, 3));
    }

    /** DEC-007 (개발자 2026-12-09): 낫 +1 먼저, 등급 2배 나중. 둘 다면 4개. */
    @Test
    void harvestAmountAppliesSickleThenDouble() {
        assertEquals(1, FarmingRules.amount(false, false));
        assertEquals(2, FarmingRules.amount(true, false));
        assertEquals(2, FarmingRules.amount(false, true));
        assertEquals(4, FarmingRules.amount(true, true));
    }

    /** 판정은 만분율 경계: 낫 D(2%) roll 199는 발동, 200은 아님. 5급 2배(6%) roll 599 발동. 기본 낫·9급은 절대 없음. */
    @Test
    void harvestRollsUseConfiguredChances() throws Exception {
        var rules = FarmingRulesLoader.load(defaults());
        assertEquals(4, rules.amount(5, "shktown:farming_sickle_d", fixed(199, 599)));
        assertEquals(1, rules.amount(5, "shktown:farming_sickle_d", fixed(200, 600)));
        assertEquals(2, rules.amount(5, "shktown:farming_sickle_basic", fixed(0, 599)), "기본 낫 0%: 2배만");
        assertEquals(1, rules.amount(9, "shktown:farming_sickle_basic", fixed(0, 0)), "9급 0%");
        assertEquals(2, rules.amount(1, "shktown:farming_sickle_e", fixed(99, 9_999)), "4급 이상은 5급 규칙");
    }

    /** 개발자 2026-12-22: 5×5 밭의 가운데 1칸은 물이고 심는 칸은 24칸이다. */
    @Test
    void onlyTheCenterColumnOfAPlotIsWater() throws Exception {
        var plot = rules(ZONE).plot("A1").orElseThrow();
        int water = 0;
        for (int x = 10; x < 15; x++) {
            for (int z = 10; z < 15; z++) {
                water += plot.waterColumn(x, z) ? 1 : 0;
            }
        }
        assertEquals(1, water);
        assertTrue(plot.waterColumn(12, 12));
    }

    @Test
    void plotsAreFiveByFiveWithCropLayerAbove() throws Exception {
        var rules = rules(ZONE);
        assertEquals("A1", rules.plotAt("farm", 10, 64, 10).orElseThrow().id());
        assertEquals("A1", rules.plotAt("farm", 14, 65, 14).orElseThrow().id(), "작물 층");
        assertEquals("A2", rules.plotAt("farm", 15, 65, 10).orElseThrow().id());
        assertTrue(rules.plotAt("farm", 10, 66, 10).isEmpty());
        assertTrue(rules.plotAt("farm", 10, 63, 10).isEmpty());
        assertTrue(rules.plotAt("farm", 10, 64, 15).isEmpty());
        assertTrue(rules.plotAt("other", 10, 64, 10).isEmpty());
        assertEquals("A1", rules.plotAtColumn("farm", 12, 12).orElseThrow().id());
        assertTrue(rules.inZone("farm", 0, 60, 0));
        assertFalse(rules.inZone("farm", 101, 60, 0));
    }

    @Test
    void potSoilListsTheBlocksThatMayBecomePots() throws Exception {
        assertTrue(FarmingRulesLoader.load(defaults()).potSoil().isEmpty(), "기본은 이미 놓인 화분만 허용");
        var old = defaults();
        old.set("pot-soil", null);
        assertTrue(FarmingRulesLoader.load(old).potSoil().isEmpty(), "pot-soil이 없는 예전 파일도 맵의 흙을 바꾸지 않는다");
        assertEquals(java.util.Set.of("FARMLAND", "DIRT"), rules("pot-soil: [FARMLAND, DIRT]").potSoil());
        assertEquals(java.util.Set.of("MUD", "shktown:field_soil"),
                rules("pot-soil: ['minecraft:mud', 'shktown:field_soil']").potSoil());
        assertThrows(IllegalArgumentException.class, () -> rules("pot-soil: [FARMLNAD]"));
    }

    @Test
    void rejectsBadPlots() {
        assertThrows(IllegalArgumentException.class, () -> rules("""
                zone: {world: farm, min: [0, 60, 0], max: [100, 70, 100]}
                plots: [{id: A1, x: 10, y: 64, z: 10}, {id: A2, x: 14, y: 64, z: 14}]
                """), "겹침");
        assertThrows(IllegalArgumentException.class, () -> rules("""
                zone: {world: farm, min: [0, 60, 0], max: [100, 70, 100]}
                plots: [{id: A1, x: 10, y: 64, z: 10}, {id: A1, x: 30, y: 64, z: 10}]
                """), "id 중복");
        assertThrows(IllegalArgumentException.class, () -> rules("""
                zone: {world: farm, min: [0, 60, 0], max: [100, 70, 100]}
                plots: [{id: A1, x: 97, y: 64, z: 10}]
                """), "구역 밖으로 나감");
        assertThrows(IllegalArgumentException.class, () -> rules("""
                plots: [{id: A1, x: 10, y: 64, z: 10}]
                """), "구역 없이 밭");
    }

    @Test
    void rejectsBadCropsAndChances() {
        assertThrows(IllegalArgumentException.class, () -> rules("crops.soybean.grade: 4"));
        assertThrows(IllegalArgumentException.class, () -> rules("crops.soybean.minutes: 0"));
        assertThrows(IllegalArgumentException.class, () -> rules("crops.shk_tomato.seed: 'shktown:soybean_seeds'"),
                "씨앗 중복");
        assertThrows(IllegalArgumentException.class, () -> rules("double-chance.5: 0.001"));
        assertThrows(IllegalArgumentException.class, () -> rules("deeds.2.item: 'shktown:farming_plot_deed_1'"));
        assertThrows(IllegalArgumentException.class, () -> rules("visual-sync-seconds: 0"));
    }
}
