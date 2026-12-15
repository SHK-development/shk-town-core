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
