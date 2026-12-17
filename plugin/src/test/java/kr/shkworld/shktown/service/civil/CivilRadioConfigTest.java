package kr.shkworld.shktown.service.civil;

import kr.shkworld.shktown.config.civil.CivilConfig;
import kr.shkworld.shktown.core.civil.CivilRules;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 기관 무전 설정 (civil-service.yml radio): 기본 파일의 채널과 잘못된 설정 거절. */
class CivilRadioConfigTest {
    private static YamlConfiguration defaults() throws Exception {
        try (var in = Objects.requireNonNull(CivilRadioConfigTest.class.getClassLoader()
                .getResourceAsStream("civil-service.yml"))) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    private static CivilRules rules() throws Exception {
        return CivilConfig.parse(defaults());
    }

    @Test
    void 기본_설정은_경찰과_시청_무전이고_시청만_첫_접속을_알린다() throws Exception {
        var yaml = defaults();
        var channels = CivilRadio.parse(yaml.getConfigurationSection("radio"), CivilConfig.parse(yaml));
        assertEquals(2, channels.size());
        assertEquals("police", channels.get("경찰무전").agency());
        assertFalse(channels.get("경찰무전").newcomerAlert());
        assertEquals("cityhall", channels.get("시청무전").agency());
        assertTrue(channels.get("시청무전").newcomerAlert());
        assertEquals("shktown:police_radio", channels.get("경찰무전").item(), "경찰만 무전기를 준다(경찰 3장 나)");
        assertEquals("", channels.get("시청무전").item());
        var police = CivilConfig.parse(yaml).agency("police").flatMap(a -> a.duty()).orElseThrow();
        assertTrue(police.offDutyItems().contains("shktown:police_radio"), "퇴근 때 무전기를 회수한다");
    }

    @Test
    void 구역이_없으면_무전이_없다() throws Exception {
        assertTrue(CivilRadio.parse(null, rules()).isEmpty());
    }

    @Test
    void 근무하지_않는_기관이나_빈_명령이나_겹치는_명령은_거절한다() throws Exception {
        var rules = rules();
        var yaml = new YamlConfiguration();
        yaml.set("radio.culture.command", "문화무전"); // 문화청은 이름·권한만 있고 근무가 없다
        assertThrows(IllegalArgumentException.class, () -> CivilRadio.parse(yaml.getConfigurationSection("radio"), rules));

        var empty = new YamlConfiguration();
        empty.set("radio.police.command", " ");
        assertThrows(IllegalArgumentException.class, () -> CivilRadio.parse(empty.getConfigurationSection("radio"), rules));

        var same = new YamlConfiguration();
        same.set("radio.police.command", "무전");
        same.set("radio.medical.command", "무전");
        assertThrows(IllegalArgumentException.class, () -> CivilRadio.parse(same.getConfigurationSection("radio"), rules));
    }
}
