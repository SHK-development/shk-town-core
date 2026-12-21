package kr.shkworld.shktown.config.theft;

import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/** 기본 theft.yml이 절도 기획서 3급 자판기 수치와 같은지. */
class TheftSettingsTest {
    private YamlConfiguration bundled() throws Exception {
        try (var reader = new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/theft.yml")),
                StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        }
    }

    @Test
    void bundledLicenseAndVendingValuesMatchThePlan() throws Exception {
        var yaml = bundled();
        var license = ProfessionConfig.load(LicenseType.THEFT, yaml);
        assertEquals(5_000_000, license.purchase().orElseThrow().price());
        assertEquals(80, license.purchase().orElseThrow().materials().get("shktown:crafting_lockpick_old"));
        assertEquals(1000, license.promotions().get(ProfessionalGrade.GRADE_3).xp());
        assertEquals(7_500_000, license.promotions().get(ProfessionalGrade.GRADE_3).price());
        assertEquals(3500, license.promotions().get(ProfessionalGrade.PRE_GRADE_2).xp());
        assertFalse(license.promotions().containsKey(ProfessionalGrade.GRADE_2), "2급 이후 승급 비용 미정");
        assertEquals(50, license.promotions().get(ProfessionalGrade.GRADE_3).materials().get("shktown:crafting_lockpick"),
                "기획 수치는 그대로");
        assertFalse(license.promotions().get(ProfessionalGrade.GRADE_3).available(),
                "일반 락픽 입수 경로가 없어 알파의 절도는 3급까지 (THEFT-OPEN-001, 개발자 결정 2026-12-21)");
        assertFalse(license.promotions().get(ProfessionalGrade.PRE_GRADE_2).available());
        assertTrue(license.recipes().isEmpty());

        var settings = TheftSettings.load(yaml);
        assertEquals(73, settings.odds().percent(ProfessionalGrade.PRE_GRADE_2));
        assertEquals(3000, settings.lockpickMillis());
        var vending = settings.vending();
        assertEquals(5 * 60_000, vending.timing().openMillis());
        assertEquals(30 * 60_000, vending.timing().regenMillis());
        assertEquals(3, vending.timing().chances());
        assertEquals(15 * 60_000, vending.omenMillis());
        assertEquals(60_000, vending.reportMillis());
        assertEquals(5000, vending.reduceOnFail());
        assertEquals(15_000, vending.reduceMin());
        assertEquals(20_000, vending.reduceMax());
        assertEquals(2, vending.xpSuccess());
        assertEquals(2, vending.xpFailure());
        assertEquals("shktown:theft_vinyl_bag", vending.rewardItem());
        assertEquals(7 * 60_000, vending.rewardDelayMillis());
    }

    @Test
    void malformedValuesAreRejected() throws Exception {
        var yaml = bundled();
        yaml.set("theft.vending.chances", 0);
        assertThrows(IllegalArgumentException.class, () -> TheftSettings.load(yaml));
        var reduce = bundled();
        reduce.set("theft.vending.report-reduce-success.max", 10);
        assertThrows(IllegalArgumentException.class, () -> TheftSettings.load(reduce));
        var text = bundled();
        text.set("theft.vending.open-minutes", "5분");
        var error = assertThrows(IllegalArgumentException.class, () -> TheftSettings.load(text));
        assertTrue(error.getMessage().contains("theft.vending.open-minutes"), error.getMessage());
    }
}
