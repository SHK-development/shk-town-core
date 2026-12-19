package kr.shkworld.shktown.config.cooking;

import kr.shkworld.shktown.config.vitals.VitalsConfig;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/**
 * POL-103 (개발자 결정 2026-12-20): 편의점 통조림은 황도·꽁치 두 품목이고 각각 허기 15·갈증 0을 채운다.
 * 먹으면 항상 공통 빈 통조림 캔(recycling_empty_tin)이 나온다. 옛 단일 통조림은 대체됐다.
 */
class ConvenienceCannedFoodTest {
    private static final List<String> CANS = List.of("shktown:facility_peach_can", "shktown:facility_saury_can");
    private static final String OLD_CAN = "shktown:facility_canned_food";
    private static final String EMPTY_TIN = "shktown:recycling_empty_tin";

    private static YamlConfiguration bundled(String name) {
        try (var reader = new InputStreamReader(Objects.requireNonNull(
                ConvenienceCannedFoodTest.class.getResourceAsStream("/" + name), name), StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void bothCansRestoreFifteenHungerAndNoThirst() {
        var vitals = VitalsConfig.load(bundled("vitals.yml"));
        var hunger = vitals.vitals().get(0);
        var thirst = vitals.vitals().get(1);
        assertEquals("hunger", hunger.id());
        for (var can : CANS) {
            assertEquals(15, hunger.restore(can), can + " 허기");
            assertEquals(0, thirst.restore(can), can + " 갈증");
        }
        assertEquals(0, hunger.restore(OLD_CAN), "옛 통조림 값은 남기지 않는다");
        assertEquals(5, hunger.restore("shktown:facility_hardtack"), "건빵 허기 5 (POL-109 확정)");
    }

    @Test
    void cookedCannedBeansKeepEighteenHunger() {
        var cooking = CookingConfig.load(bundled("cooking.yml"));
        assertEquals(18, cooking.meals().get("shktown:cooking_canned_beans").hunger());
        assertEquals(0, cooking.meals().get("shktown:cooking_canned_beans").thirst());
    }

    @Test
    void eatingEitherCanAlwaysReturnsTheSharedEmptyTin() {
        var cooking = CookingConfig.load(bundled("cooking.yml"));
        var returns = cooking.eating().returns();
        for (var can : CANS) {
            var back = returns.get(can);
            assertNotNull(back, can);
            assertEquals(EMPTY_TIN, back.item());
            assertEquals(1, back.amount());
            assertEquals(100, back.percent(), "항상 나온다");
        }
        assertEquals(EMPTY_TIN, returns.get("shktown:cooking_canned_beans").item(), "콩통조림과 같은 반환 아이템");
        assertFalse(returns.containsKey(OLD_CAN));
    }

    @Test
    void cansAreHandledByVitalsNotByCookingMeals() {
        // 허기는 vitals.yml restore, 반환은 CookingEatListener가 returns 표로 처리한다: 요리 음식 표에는 없어야 두 번 적용되지 않는다
        var cooking = CookingConfig.load(bundled("cooking.yml"));
        CANS.forEach(can -> assertFalse(cooking.meals().containsKey(can), can));
    }

    @Test
    void oldCanIsOnlyMigratedByLegacyItems() {
        var legacy = bundled("config.yml").getConfigurationSection("legacy-items");
        assertNotNull(legacy);
        assertEquals("shktown:facility_peach_can", legacy.getString(OLD_CAN), "보유분은 황도 통조림으로");
        for (var file : List.of("vitals.yml", "cooking.yml", "pawnshop.yml")) {
            try (var reader = new InputStreamReader(Objects.requireNonNull(
                    ConvenienceCannedFoodTest.class.getResourceAsStream("/" + file)), StandardCharsets.UTF_8)) {
                var text = new java.io.BufferedReader(reader).lines().filter(line -> !line.strip().startsWith("#")).toList();
                assertTrue(text.stream().noneMatch(line -> line.contains("facility_canned_food")), file + "에 옛 통조림 ID가 남아 있다");
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
