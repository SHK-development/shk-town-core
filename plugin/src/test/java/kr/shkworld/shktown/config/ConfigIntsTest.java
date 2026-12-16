package kr.shkworld.shktown.config;

import kr.shkworld.shktown.config.living.FarmingRulesLoader;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/** QA N7: 정수가 아닌 숫자 설정(문자·int 범위 초과·소수)은 조용히 다른 값이 되지 않고 설정 오류로 거부된다. */
class ConfigIntsTest {
    private YamlConfiguration farming() throws Exception {
        try (var reader = new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/farming.yml")), StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        }
    }

    @Test
    void malformedDeedPriceIsRejectedInsteadOfBecomingFree() throws Exception {
        assertDoesNotThrow(() -> FarmingRulesLoader.load(farming()), "기본 설정은 그대로 읽힌다");
        for (Object bad : new Object[]{"5만", 5_000_000_000L, 2.9}) {
            var config = farming();
            config.set("deeds.1.price", bad);
            var error = assertThrows(IllegalArgumentException.class, () -> FarmingRulesLoader.load(config), String.valueOf(bad));
            assertTrue(error.getMessage().contains("deeds.1.price"), error.getMessage());
        }
    }

    @Test
    void operationalTimingsFallBackWithAWarningInsteadOfStoppingTheFeature() {
        var yaml = new YamlConfiguration();
        yaml.set("t.ok", 30);
        yaml.set("t.text", "1분");
        yaml.set("t.low", 0);
        yaml.set("t.high", 99_999);
        var section = yaml.getConfigurationSection("t");
        var warnings = new java.util.ArrayList<String>();
        assertEquals(30, ConfigInts.within(section, "ok", 60, 10, 3600, warnings::add));
        assertEquals(60, ConfigInts.within(section, "missing", 60, 10, 3600, warnings::add));
        assertTrue(warnings.isEmpty(), "정상·누락은 경고 없음");
        for (var key : new String[]{"text", "low", "high"}) {
            assertEquals(60, ConfigInts.within(section, key, 60, 10, 3600, warnings::add), key);
        }
        assertEquals(3, warnings.size());
        assertTrue(warnings.getFirst().contains("t.text"), warnings.getFirst());
        assertEquals(7, ConfigInts.within(null, "x", 7, 1, 10, warnings::add), "섹션 자체가 없으면 기본값");
    }

    @Test
    void bundledConfigDefaultsMatchThePreviousHardcodedValues() throws Exception {
        YamlConfiguration config;
        try (var reader = new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/config.yml")),
                StandardCharsets.UTF_8)) {
            config = YamlConfiguration.loadConfiguration(reader);
        }
        assertEquals(10, config.getInt("economy.sweep-period-minutes"));
        assertEquals(60, config.getInt("market.sync-period-seconds"));
        assertEquals(60, config.getInt("treasury.shop-settle-delay-seconds"));
        assertEquals(60, config.getInt("treasury.shop-settle-period-minutes"));
        assertEquals(1, config.getInt("store.price-per-item"));
        assertEquals(10, config.getInt("parttime.pay-period-minutes"));
        assertEquals(600, config.getInt("parttime.wage-unit"));
        assertEquals(4_000, config.getInt("ui.job-xp-hud.gain-millis"));
        assertEquals(6_000, config.getInt("ui.job-xp-hud.promotion-millis"));
        assertFalse(config.getBoolean("cityhall.enabled"), "근무 판정(D15) 전에는 꺼짐");
    }

    @Test
    void integersPassAndOthersFail() {
        var yaml = new YamlConfiguration();
        yaml.set("a.ok", 30_000);
        yaml.set("a.text", "3만");
        yaml.set("a.big", 5_000_000_000L);
        yaml.set("a.fraction", 2.9);
        var section = yaml.getConfigurationSection("a");
        assertEquals(30_000, ConfigInts.require(section, "ok"));
        for (var key : new String[]{"text", "big", "fraction", "missing"}) {
            assertThrows(IllegalArgumentException.class, () -> ConfigInts.require(section, key), key);
        }
        // 없으면 기본값, 있으면 엄격 검사. 금액(long)은 int 범위를 넘어도 정수면 받는다
        assertEquals(7, ConfigInts.optional(section, "missing", 7));
        assertThrows(IllegalArgumentException.class, () -> ConfigInts.optional(section, "text", 7));
        assertEquals(5_000_000_000L, ConfigInts.optionalLong(section, "big", 0));
        assertEquals(-1, ConfigInts.optionalLong(section, "missing", -1));
        assertThrows(IllegalArgumentException.class, () -> ConfigInts.optionalLong(section, "fraction", 0));
        assertThrows(IllegalArgumentException.class, () -> ConfigInts.optionalLong(section, "text", 0));
    }
}
