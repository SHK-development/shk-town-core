package kr.shkworld.shktown.service.civil;

import kr.shkworld.shktown.config.civil.CivilConfig;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 위험 단계 설정 (civil-service.yml alert-levels): 기본 파일의 경찰 3단계와 잘못된 설정 거절. */
class CivilAlertConfigTest {
    private static YamlConfiguration defaults() throws Exception {
        try (var in = Objects.requireNonNull(CivilAlertConfigTest.class.getClassLoader()
                .getResourceAsStream("civil-service.yml"))) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void 기본_설정은_경찰_평시_경계_비상이고_치안정감이_바꾼다() throws Exception {
        var yaml = defaults();
        var all = CivilAlert.parse(yaml.getConfigurationSection("alert-levels"), CivilConfig.parse(yaml));
        assertEquals(Set.of("police"), all.keySet());
        var police = all.get("police");
        assertEquals(List.of("평시", "경계", "비상"), police.levels().stream().map(CivilAlert.Level::name).toList());
        assertEquals("normal", police.first().code());
        assertEquals("emergency", police.level("비상").orElseThrow().code());
        assertEquals("caution", police.level("CAUTION").orElseThrow().code());
        assertTrue(police.level("계엄").isEmpty());
        assertEquals(Set.of("deputy"), police.changers());
    }

    @Test
    void 근무하지_않는_기관이나_빈_단계나_겹치는_단계나_없는_직급은_거절한다() throws Exception {
        var rules = CivilConfig.parse(defaults());
        var culture = new YamlConfiguration();
        culture.set("alert-levels.culture.levels", List.of(Map.of("code", "normal", "name", "평시")));
        assertThrows(IllegalArgumentException.class,
                () -> CivilAlert.parse(culture.getConfigurationSection("alert-levels"), rules));

        var empty = new YamlConfiguration();
        empty.set("alert-levels.police.changers", List.of("deputy"));
        assertThrows(IllegalArgumentException.class,
                () -> CivilAlert.parse(empty.getConfigurationSection("alert-levels"), rules));

        var duplicate = new YamlConfiguration();
        duplicate.set("alert-levels.police.levels", List.of(Map.of("code", "a", "name", "평시"),
                Map.of("code", "b", "name", "평시")));
        assertThrows(IllegalArgumentException.class,
                () -> CivilAlert.parse(duplicate.getConfigurationSection("alert-levels"), rules));

        var badRank = new YamlConfiguration();
        badRank.set("alert-levels.police.levels", List.of(Map.of("code", "normal", "name", "평시")));
        badRank.set("alert-levels.police.changers", List.of("president"));
        assertThrows(IllegalArgumentException.class,
                () -> CivilAlert.parse(badRank.getConfigurationSection("alert-levels"), rules));
    }
}
