package kr.shkworld.shktown.config.profession;

import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.Blueprints;
import kr.shkworld.shktown.core.workbench.Recipe;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 배포되는 crafting.yml이 제작 기획서(docs/specs/production/crafting.md)와 맞고, 제작 전용 설정(망치·도면·소수 보너스·경험치 상한)을
 * 읽는지 확인한다. 서버 없이 돈다. 엔진의 도면·망치 처리는 core 단위 테스트(BlueprintsTest 등)와 런타임이 맡는다.
 */
class CraftingConfigTest {
    private static YamlConfiguration bundled(String name) {
        var stream = Objects.requireNonNull(CraftingConfigTest.class.getResourceAsStream("/" + name), name);
        return YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    private static ProfessionConfig crafting() {
        return ProfessionConfig.load(LicenseType.CRAFTING, bundled("crafting.yml"));
    }

    /** 서버 파일에서 지운 구매·망치 섹션은 꺼진다. JAR 기본값 때문에 파일 전체가 거부되거나 재료 없는 구매가 켜지지 않는다. */
    @Test
    void sectionsRemovedFromTheServerFileStayOffWhenJarDefaultsAreAttached() {
        var server = bundled("crafting.yml");
        server.set("license-purchase", null);
        server.set("recipes.axe_e.hammer", null);
        server.setDefaults(bundled("crafting.yml"));
        var config = ProfessionConfig.load(LicenseType.CRAFTING, server);
        assertTrue(config.purchase().isEmpty());
        assertEquals(crafting().recipes().size(), config.recipes().size());
        for (var recipe : config.recipes()) {
            assertEquals(!recipe.id().equals("axe_e"), recipe.hammer().isPresent(), recipe.id());
        }
    }

    /** 개발자 2026-12-24: 같은 망치를 만드는 두 제작법이 목록에서 똑같이 보였다. */
    @Test
    void recipesOfTheSameItemAreToldApartByTheirMaterial() {
        var config = crafting();
        var titles = config.recipes().stream().collect(Collectors.toMap(Recipe::id, recipe -> config.title(recipe, recipe.iconItem())));
        assertEquals("D급 망치 (E급 목재)", titles.get("hammer_d_a"));
        assertEquals("D급 망치 (D급 목재)", titles.get("hammer_d_b"));
        assertEquals("C급 망치 (D급 목재)", titles.get("hammer_c_a"));
        assertEquals("C급 망치 (C급 목재)", titles.get("hammer_c_b"));
        assertEquals(config.recipe("axe_e").orElseThrow().iconItem(), titles.get("axe_e"), "나머지는 아이템 이름 그대로");
        assertEquals(titles.size(), Set.copyOf(titles.values()).size(), "이름이 겹치는 제작법이 없다");
    }

    @Test
    void licensePurchaseAndPromotionsMatchPlan() {
        // 목적: 구매·승급의 돈·경험치·재료가 기획서 가·나와 같다 (CRAFT-REQ-001·003).
        var config = crafting();
        assertEquals("제작", config.name());
        assertEquals("shktown:crafting_license", config.certificateItem());
        var purchase = config.purchase().orElseThrow();
        assertEquals(500_000, purchase.price());
        assertEquals(Map.of("shktown:woodworking_lumber_e", 50, "shktown:woodworking_lumber_d", 15,
                "shktown:smelting_copper_ingot", 15), purchase.materials());
        var grade3 = config.promotions().get(ProfessionalGrade.GRADE_3);
        assertEquals(1_500, grade3.xp());
        assertEquals(1_000_000, grade3.price());
        assertEquals(Map.of("shktown:woodworking_lumber_d", 30, "shktown:smelting_copper_ingot", 30), grade3.materials());
        var pre2 = config.promotions().get(ProfessionalGrade.PRE_GRADE_2);
        assertEquals(3_500, pre2.xp());
        assertEquals(2_000_000, pre2.price());
        assertEquals(Map.of("shktown:woodworking_lumber_c", 20, "shktown:smelting_iron_ingot", 30), pre2.materials());
        // 준2급까지만 승급 경로가 있고, 2급은 승급 없이 XP 10,000까지 쌓인다 (CRAFT-REQ-004).
        assertEquals(Set.of(ProfessionalGrade.GRADE_3, ProfessionalGrade.PRE_GRADE_2), config.promotions().keySet());
        assertEquals(Map.of(ProfessionalGrade.GRADE_2, 10_000), config.experienceLimit());
    }

    @Test
    void gradeBonusAcceptsDecimals() {
        // 목적: 소수 .5 보너스가 정수로 잘리지 않는다 (CRAFT-REQ-005).
        var config = crafting();
        assertEquals(0.0, config.bonus(ProfessionalGrade.GRADE_3));
        assertEquals(2.5, config.bonus(ProfessionalGrade.PRE_GRADE_2));
        assertEquals(5.0, config.bonus(ProfessionalGrade.GRADE_2));
        assertEquals(6.5, config.bonus(ProfessionalGrade.PRE_GRADE_1));
        assertEquals(8.0, config.bonus(ProfessionalGrade.GRADE_1));
    }

    @Test
    void switchesAndBlueprintRulesMatchPlan() {
        var config = crafting();
        assertTrue(config.cancelOnDamage(), "제작 중 피격하면 취소 (CRAFT-REQ-011)");
        assertTrue(config.repeat());
        assertFalse(config.lockMovement());
        var rules = config.blueprint().orElseThrow();
        assertEquals(3, rules.chances());
        assertEquals(Blueprints.Pick.FEWEST_FIRST, rules.pick());
        assertEquals("shktown:crafting_blueprint_protect", rules.protectionItem());
    }

    @Test
    void thereAre36RecipesAndTheUndecidedOnesAreDisabled() {
        // 목적: 16 + 18 = 34 레시피 + 감정용 돋보기(3급, 전당포 기획서 12-18) + 벽돌(3급, POL-117 개발자 결정 12-21) = 36이 모두 있고, 확정 전 값(CRAFT-AC-007)만
        // 꺼져 있다. CE 아이템이 정의된 도구·판은 켜져 있다.
        var config = crafting();
        assertEquals(36, config.recipes().size());
        assertEquals(18, config.recipes().stream().filter(r -> r.unlockRank() == ProfessionalGrade.GRADE_3.number()).count());
        assertEquals(18, config.recipes().stream().filter(r -> r.unlockRank() == ProfessionalGrade.PRE_GRADE_2.number()).count());
        var disabled = config.recipes().stream().filter(r -> !r.enabled()).map(Recipe::id).collect(Collectors.toSet());
        // 미확정 재료: 화약, .357 (CRAFT-OPEN-005, 총기 제작 기획 이후). 낚시 찌·알코올은 빨간 열매를 벌목에서 얻어 켰다 (POL-114 ③).
        assertEquals(Set.of("gunpowder", "ammo_357"), disabled);
    }

    @Test
    void everyRecipeFollowsCommonCraftingRules() {
        // 목적: 모든 제작은 이용료 100원·정상 완료 XP 2(성공·실패 같음)·개당 30% 소모·망치 실패 30%이고, 시간·망치는 해금 등급 기준이다.
        for (var recipe : crafting().recipes()) {
            boolean grade3 = recipe.unlockRank() == ProfessionalGrade.GRADE_3.number();
            assertEquals(100, recipe.fee(), recipe.id());
            assertEquals(2, recipe.successXp(), recipe.id());
            assertEquals(2, recipe.failureXp(), recipe.id());
            assertEquals(30, recipe.unitDestroy(), recipe.id());
            assertTrue(recipe.failures().isEmpty(), recipe.id());
            // 감정용 돋보기만 3급이면서 7초다 (전당포 기획서 12-18 3.마).
            assertEquals(recipe.id().equals("magnifier") ? 7.0 : grade3 ? 5.0 : 7.5, recipe.seconds(), recipe.id());
            var hammer = recipe.hammer().orElseThrow();
            assertEquals(grade3 ? "shktown:crafting_hammer_e" : "shktown:crafting_hammer_d", hammer.item(), recipe.id());
            assertEquals(30, hammer.failureConsume(), recipe.id());
            assertTrue(recipe.tool().isEmpty(), recipe.id());
        }
    }

    @Test
    void blueprintsAreRequiredExactlyWhereThePlanSays() {
        // 목적: 도면 O 품목(도구 8종·낡은 락픽·절단기·활·단검)만 도면을 요구하고, 도면은 품목별 아이템 ID다 (CRAFT-OPEN-002).
        var config = crafting();
        var withBlueprint = config.recipes().stream().filter(r -> r.blueprint().isPresent()).collect(Collectors.toMap(Recipe::id,
                r -> r.blueprint().orElseThrow()));
        assertEquals(Map.ofEntries(
                Map.entry("axe_e", "shktown:blueprint_axe_e"), Map.entry("pickaxe_e", "shktown:blueprint_pickaxe_e"),
                Map.entry("rod_e", "shktown:blueprint_rod_e"), Map.entry("sickle_e", "shktown:blueprint_sickle_e"),
                Map.entry("axe_d", "shktown:blueprint_axe_d"), Map.entry("pickaxe_d", "shktown:blueprint_pickaxe_d"),
                Map.entry("rod_d", "shktown:blueprint_rod_d"), Map.entry("sickle_d", "shktown:blueprint_sickle_d"),
                Map.entry("lockpick_old", "shktown:blueprint_lockpick_old"), Map.entry("cutter", "shktown:blueprint_cutter"),
                Map.entry("bow", "shktown:blueprint_bow"), Map.entry("dagger", "shktown:blueprint_dagger")), withBlueprint);
    }

    @Test
    void keyRecipesMatchThePlanTable() {
        // 목적: 대표 레시피의 재료·결과·성공률이 기획서 2-4 표와 같다.
        var config = crafting();
        var axe = config.recipe("axe_e").orElseThrow();
        assertEquals(Map.of("shktown:smelting_copper_ingot", 3, "shktown:woodworking_lumber_e", 3), axe.inputs());
        assertEquals(Map.of("shktown:logging_axe_e", 1), axe.outputs());
        assertEquals(60, axe.successRate());
        var hammerD = config.recipe("hammer_d_a").orElseThrow();
        assertEquals(Map.of("shktown:crafting_hammer_d", 2), hammerD.outputs());
        assertEquals(60, hammerD.successRate());
        var bandage = config.recipe("bandage").orElseThrow();
        assertEquals(55, bandage.successRate());
        assertEquals(Map.of("shktown:crafting_cloth_piece", 2, "shktown:crafting_rope", 1), bandage.inputs());
        var dagger = config.recipe("dagger").orElseThrow();
        assertEquals(Map.of("shktown:smelting_iron_ingot", 15, "shktown:slaughter_leather", 10), dagger.inputs());
        assertEquals(45, dagger.successRate());
        assertEquals(80, config.recipe("syringe").orElseThrow().successRate());
        assertEquals(Map.of("shktown:crafting_casing", 5), config.recipe("casing").orElseThrow().outputs());
        // 철주괴 5·D급 목재 5·55%·D급 도면
        var axeD = config.recipe("axe_d").orElseThrow();
        assertEquals(Map.of("shktown:smelting_iron_ingot", 5, "shktown:woodworking_lumber_d", 5), axeD.inputs());
        assertEquals(55, axeD.successRate());
        // 벽돌: 도자기그릇의 재료. 정제점토 1 → 1, 3급 (POL-117 개발자 결정)
        var brick = config.recipe("brick").orElseThrow();
        assertEquals(Map.of("shktown:smelting_refined_clay", 1), brick.inputs());
        assertEquals(Map.of("shktown:crafting_brick", 1), brick.outputs());
        assertEquals(ProfessionalGrade.GRADE_3.number(), brick.unlockRank());
        assertTrue(brick.enabled());
    }

    @Test
    void publicCraftingStationAllowsOneUser() {
        // 목적: 공용 제작대는 제작 직업 전용이고 동시에 1명만 쓴다 (CRAFT-REQ-007). 좌표는 건축 확정 전이라 비어 있다.
        var config = WorkbenchConfig.load(bundled("workbench.yml"));
        var station = config.station("crafting_public").orElseThrow().station();
        assertEquals("crafting", station.profession());
        assertEquals(1, station.maxUsers());
    }

    /** 제작대 블록을 누르면 새 화면이 열린다 (개발자 승인 2026-12-24). {@code screen: menu}로 되돌릴 수 있다. */
    @Test
    void publicCraftingStationOpensTheSceneByDefault() {
        assertEquals("glyphwork", bundled("workbench.yml").getString("stations.crafting_public.screen"));
        var scene = kr.shkworld.shktown.config.workbench.SceneSettings.load(bundled("workbench.yml"));
        assertEquals("shk-workbench", scene.menu("crafting"));
        assertEquals("shk-workbench-cooking", scene.listMenu());
    }

    @Test
    void experienceLimitOnAPromotableGradeIsRejected() {
        // 목적: 승급 경로가 있는 등급의 상한은 promotions의 xp다. 두 값이 어긋나는 설정은 기동 때 거부한다.
        var yaml = minimal();
        yaml.set("promotions.grade_3.xp", 100);
        yaml.set("promotions.grade_3.price", 1);
        yaml.set("experience-limit.grade_3", 200);
        assertThrows(IllegalArgumentException.class, () -> ProfessionConfig.load(LicenseType.CRAFTING, yaml));
        var zero = minimal();
        zero.set("experience-limit.grade_2", 0);
        assertThrows(IllegalArgumentException.class, () -> ProfessionConfig.load(LicenseType.CRAFTING, zero));
    }

    @Test
    void blueprintRecipeWithoutBlueprintRulesIsRejected() {
        // 목적: 도면을 요구하는 레시피가 있는데 도면 규칙(기회·보호권)이 없으면 시작할 때가 아니라 읽을 때 거부한다.
        var yaml = minimal();
        yaml.set("recipes.r.blueprint", "shktown:blueprint_axe_e");
        assertThrows(IllegalArgumentException.class, () -> ProfessionConfig.load(LicenseType.CRAFTING, yaml));
        yaml.set("blueprint.protection-item", "shktown:crafting_blueprint_protect");
        assertEquals(List.of("r"), ProfessionConfig.load(LicenseType.CRAFTING, yaml).recipes().stream().map(Recipe::id).toList());
    }

    @Test
    void malformedHammerAndBlueprintAreRejected() {
        for (var bad : List.<java.util.function.Consumer<YamlConfiguration>>of(
                y -> y.set("recipes.r.hammer.failure-consume", 30),                       // 망치 아이템 없음
                y -> y.set("recipes.r.hammer.item", "shktown:crafting_hammer_e"),         // 실패 소모 확률 없음
                y -> {
                    y.set("recipes.r.hammer.item", "shktown:crafting_hammer_e");
                    y.set("recipes.r.hammer.failure-consume", 150);                       // 0~100 밖
                },
                y -> {
                    y.set("recipes.r.hammer.item", "shktown:crafting_hammer_e");
                    y.set("recipes.r.hammer.failure-consume", 30);
                    y.set("recipes.r.tool.item", "shktown:logging_axe_e");                // 망치와 도구 내구도는 함께 못 쓴다
                },
                y -> y.set("recipes.r.blueprint", 5),
                y -> y.set("blueprint.pick", "random"))) {
            var yaml = minimal();
            yaml.set("blueprint.protection-item", "shktown:crafting_blueprint_protect");
            bad.accept(yaml);
            assertThrows(IllegalArgumentException.class, () -> ProfessionConfig.load(LicenseType.CRAFTING, yaml));
        }
    }

    @Test
    void existingProfessionsKeepWorkingWithoutNewKeys() {
        // 목적: 도면·경험치 상한이 없는 목공·제련은 그대로 읽히고 새 기능이 꺼져 있다. 재활용은 도면 없이 2급 상한만 있다.
        for (var license : List.of(LicenseType.WOODWORKING, LicenseType.SMELTING, LicenseType.RECYCLING)) {
            var config = ProfessionConfig.load(license, bundled(license.getId() + ".yml"));
            assertTrue(config.blueprint().isEmpty(), license.getId());
            assertEquals(license == LicenseType.RECYCLING ? Map.of(ProfessionalGrade.GRADE_2, 11_000) : Map.of(),
                    config.experienceLimit(), license.getId());
            assertTrue(config.recipes().stream().allMatch(r -> r.hammer().isEmpty() && r.blueprint().isEmpty()), license.getId());
        }
    }

    private static YamlConfiguration minimal() {
        var yaml = new YamlConfiguration();
        yaml.set("certificate-item", "shktown:x");
        yaml.set("recipes.r.inputs.a", 1);
        yaml.set("recipes.r.outputs.b", 1);
        return yaml;
    }
}
