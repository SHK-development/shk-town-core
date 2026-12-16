package kr.shkworld.shktown.config.profession;

import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.Recipe;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/** 배포되는 기본 설정이 읽히고 기획서 수치와 맞는지 (설정 오타로 직업이 꺼지는 것을 막는다). */
class ProfessionConfigTest {
    private static YamlConfiguration bundled(String name) {
        var stream = Objects.requireNonNull(ProfessionConfigTest.class.getResourceAsStream("/" + name), name);
        return YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    @Test
    void woodworkingMatchesPlan() {
        var config = ProfessionConfig.load(LicenseType.WOODWORKING, bundled("woodworking.yml"));
        assertEquals("목공", config.name());
        var purchase = config.purchase().orElseThrow();
        assertEquals(400_000, purchase.price());
        assertEquals(Map.of("shktown:log_e", 50, "shktown:log_d", 30), purchase.materials());
        assertEquals(10_000, config.promotions().get(ProfessionalGrade.GRADE_3).xp());
        assertEquals(800_000, config.promotions().get(ProfessionalGrade.GRADE_3).price());
        assertEquals(40_000, config.promotions().get(ProfessionalGrade.GRADE_2).xp());
        assertEquals(2.0, config.bonus(ProfessionalGrade.PRE_GRADE_2));
        var e = config.recipe("lumber_e").orElseThrow();
        assertEquals(Map.of("shktown:log_e", 8), e.inputs());
        assertEquals(80, e.successRate());
        assertEquals(2, e.successXp());
        assertEquals(0, e.fee());
        assertEquals(ProfessionalGrade.GRADE_3.number(), e.unlockRank());
        assertEquals(Map.of("shktown:log_c", 4), config.recipe("lumber_c").orElseThrow().inputs());
        assertEquals(ProfessionalGrade.GRADE_2.number(), config.recipe("lumber_c").orElseThrow().unlockRank());
    }

    @Test
    void smeltingMatchesPlanAndKeepsTemporaryRecipesEnabled() {
        var config = ProfessionConfig.load(LicenseType.SMELTING, bundled("smelting.yml"));
        var copper = config.recipe("copper_ingot").orElseThrow();
        assertEquals(70, copper.successRate());
        assertEquals(2, copper.failures().size());
        assertEquals(70, copper.failures().get(0).chance());
        assertEquals(Map.of("shktown:mining_coal", 1), copper.failures().get(0).destroy());
        var clay = config.recipe("refined_clay").orElseThrow();
        assertEquals(Recipe.ANY_RANK, clay.unlockRank(), "정제점토는 등급 제한 없음");
        assertEquals(Map.of("shktown:smelting_refined_clay", 2), clay.outputs());
        assertTrue(clay.enabled());
        assertTrue(config.recipe("steel_ingot").orElseThrow().enabled(), "미정 수치는 임시값으로 켠다");
        assertEquals(1.0, config.bonus(ProfessionalGrade.PRE_GRADE_2));
    }

    @Test
    void recyclingMatchesPlan() {
        var config = ProfessionConfig.load(LicenseType.RECYCLING, bundled("recycling.yml"));
        assertEquals("재활용", config.name());
        var purchase = config.purchase().orElseThrow();
        assertEquals(3_000_000, purchase.price());
        assertEquals(Map.of("shktown:crafting_hammer_d", 16, "shktown:recycling_empty_can", 5,
                "shktown:recycling_empty_tin", 5), purchase.materials());
        assertEquals(1_500, config.promotions().get(ProfessionalGrade.GRADE_3).xp());
        assertEquals(4_000, config.promotions().get(ProfessionalGrade.PRE_GRADE_2).xp());
        assertEquals(3_000_000, config.promotions().get(ProfessionalGrade.PRE_GRADE_2).price());
        assertFalse(config.promotions().containsKey(ProfessionalGrade.GRADE_2), "초기 서버는 2급까지");
        assertEquals(1.0, config.bonus(ProfessionalGrade.PRE_GRADE_2));
        assertEquals(2.0, config.bonus(ProfessionalGrade.GRADE_2));
        assertTrue(config.cancelOnDamage());
        assertTrue(config.repeat(), "기본은 POL-054 화로식 반복 (해석 대기 스위치)");
        assertFalse(config.lockMovement());
        // 25종·보상 59행 (기획서 사·아·아-1 = 아이템 정리표 03)
        assertEquals(25, config.recipes().size());
        assertEquals(59, config.recipes().stream().mapToInt(r -> r.rewards().size()).sum());
        assertTrue(config.recipes().stream().allMatch(r -> r.rewardTable() && r.fee() == 100 && r.enabled()));
        var sapling = config.recipe("sapling").orElseThrow();
        assertEquals(Map.of("shktown:logging_sapling", 1, "shktown:crafting_hammer_d", 1), sapling.inputs());
        assertEquals(java.util.List.of(new Recipe.Reward("shktown:recycling_plant_fiber", 80, 8)), sapling.rewards());
        assertEquals(10, sapling.seconds());
        assertEquals(2, sapling.successXp());
        assertEquals(2, sapling.failureXp());
        var tire = config.recipe("tire").orElseThrow();
        assertEquals(ProfessionalGrade.PRE_GRADE_2.number(), tire.unlockRank());
        assertTrue(tire.inputs().containsKey("shktown:crafting_hammer_c"), "망치는 대상 등급 기준");
        assertEquals(Map.of("shktown:smelting_steel_ingot", 1, "shktown:recycling_rubber", 2,
                "shktown:recycling_scrap_metal", 8), tire.maxOutputs());
        var camera = config.recipe("camera").orElseThrow();
        assertEquals(ProfessionalGrade.GRADE_2.number(), camera.unlockRank());
        assertEquals(20, camera.seconds());
        assertEquals(5, camera.successXp());
        assertTrue(camera.inputs().containsKey("shktown:crafting_hammer_b"));
    }

    @Test
    void malformedRewardsAndSwitchesAreRejected() {
        for (var bad : java.util.List.<java.util.function.Consumer<YamlConfiguration>>of(
                y -> y.set("recipes.r.rewards", java.util.List.of(Map.of("item", "a", "chance", "50%"))),
                y -> y.set("recipes.r.rewards", java.util.List.of(Map.of("item", "a", "chance", 50, "rolls", 2.5))),
                y -> y.set("recipes.r.rewards", java.util.List.of(Map.of("item", "a", "chance", 150))),
                y -> y.set("recipes.r.rewards", java.util.List.of(Map.of("chance", 50))),
                y -> y.set("repeat", "yes"))) {
            var yaml = new YamlConfiguration();
            yaml.set("certificate-item", "shktown:x");
            yaml.set("recipes.r.inputs.x", 1);
            yaml.set("recipes.r.rewards", java.util.List.of(Map.of("item", "a", "chance", 50)));
            bad.accept(yaml);
            assertThrows(IllegalArgumentException.class, () -> ProfessionConfig.load(LicenseType.RECYCLING, yaml));
        }
        // 스위치가 없으면 기존 직업과 같은 동작(반복, 피격·이동 무관)
        var plain = ProfessionConfig.load(LicenseType.SMELTING, bundled("smelting.yml"));
        assertTrue(plain.repeat());
        assertFalse(plain.cancelOnDamage());
        assertFalse(plain.lockMovement());
    }

    @Test
    void workbenchStationsLoad() {
        var config = WorkbenchConfig.load(bundled("workbench.yml"));
        var improved = config.station("woodworking_improved").orElseThrow().station();
        assertEquals(ProfessionalGrade.GRADE_2.number(), improved.minRank());
        assertEquals(0, config.station("smelting_furnace").orElseThrow().station().maxUsers(), "동시 이용 제한 없음");
        assertEquals("treasury", config.feeAccount());
    }

    @Test
    void invalidRecipeNamesTheKey() {
        var yaml = new YamlConfiguration();
        yaml.set("certificate-item", "shktown:x");
        yaml.set("recipes.bad.inputs.a", 1);
        yaml.set("recipes.bad.outputs.b", 1);
        yaml.set("recipes.bad.success-rate", 120);
        var error = assertThrows(IllegalArgumentException.class, () -> ProfessionConfig.load(LicenseType.SMELTING, yaml));
        assertTrue(error.getMessage().contains("recipes.bad"), error.getMessage());
    }

    @Test
    void blockKeysAreNormalized() {
        var yaml = new YamlConfiguration();
        yaml.set("stations.s.profession", "smelting");
        yaml.set("stations.s.blocks", java.util.List.of("world, 1, 64, -3"));
        var config = WorkbenchConfig.load(yaml);
        assertTrue(config.at("world,1,64,-3").isPresent());
    }

    @Test
    void recipeKeepsMaterialOrderFromConfig() {
        var yaml = new YamlConfiguration();
        yaml.set("certificate-item", "shktown:x");
        var ids = java.util.List.of("i", "h", "g", "f", "e", "d", "c", "b", "a");
        ids.forEach(id -> yaml.set("recipes.r.inputs." + id, 1));
        yaml.set("recipes.r.outputs.z", 1);
        var recipe = ProfessionConfig.load(LicenseType.SMELTING, yaml).recipe("r").orElseThrow();
        assertEquals(ids, java.util.List.copyOf(recipe.inputs().keySet()));
    }
}
