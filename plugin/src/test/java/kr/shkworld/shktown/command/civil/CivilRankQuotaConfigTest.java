package kr.shkworld.shktown.command.civil;

import kr.shkworld.shktown.config.civil.CivilConfig;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 계급별 정원 설정 (civil-service.yml rank-quotas): 기본은 의료청 2급(교수)부터, 잘못된 설정 거절. */
class CivilRankQuotaConfigTest {
    private static YamlConfiguration defaults() throws Exception {
        try (var in = Objects.requireNonNull(CivilRankQuotaConfigTest.class.getClassLoader()
                .getResourceAsStream("civil-service.yml"))) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void 기본_설정은_의료청_교수부터다() throws Exception {
        var yaml = defaults();
        assertEquals(Map.of("medical", 2),
                CivilCommands.parseRankQuotas(yaml.getConfigurationSection("rank-quotas"), CivilConfig.parse(yaml)));
        assertTrue(CivilCommands.parseRankQuotas(null, CivilConfig.parse(yaml)).isEmpty());
    }

    @Test
    void 근무하지_않는_기관이나_범위_밖_급은_거절한다() throws Exception {
        var rules = CivilConfig.parse(defaults());
        var culture = new YamlConfiguration();
        culture.set("rank-quotas.culture.min-grade", 2);
        assertThrows(IllegalArgumentException.class,
                () -> CivilCommands.parseRankQuotas(culture.getConfigurationSection("rank-quotas"), rules));
        for (int bad : new int[] {0, 8}) {
            var yaml = new YamlConfiguration();
            yaml.set("rank-quotas.medical.min-grade", bad);
            assertThrows(IllegalArgumentException.class,
                    () -> CivilCommands.parseRankQuotas(yaml.getConfigurationSection("rank-quotas"), rules));
        }
    }
}
