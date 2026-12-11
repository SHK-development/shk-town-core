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
    void screenLayoutsHaveNineMaterialSlotsAndDefaultToCurrentScreen() {
        var config = WorkbenchConfig.load(bundled("workbench.yml"));
        for (var profession : java.util.List.of("woodworking", "smelting")) {
            var layout = config.layout(profession);
            assertEquals(java.util.List.of(9, 10, 11, 12, 13, 18, 19, 20, 21), layout.inputs(), profession);
            assertEquals(16, layout.output(), profession);
        }
        assertEquals(WorkbenchConfig.Layout.DEFAULT, config.layout("crafting"));
        assertEquals(WorkbenchConfig.Layout.DEFAULT, WorkbenchConfig.load(new YamlConfiguration()).layout("woodworking"));
    }

    @Test
    void overlappingScreenSlotsAreRejected() {
        var yaml = new YamlConfiguration();
        yaml.set("gui.layouts.woodworking.output", 39);
        var error = assertThrows(IllegalArgumentException.class, () -> WorkbenchConfig.load(yaml));
        assertTrue(error.getMessage().contains("gui.layouts.woodworking"), error.getMessage());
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
