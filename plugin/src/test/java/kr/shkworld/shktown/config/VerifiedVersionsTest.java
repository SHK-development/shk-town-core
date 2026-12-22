package kr.shkworld.shktown.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VerifiedVersionsTest {
    /** 키가 없는 예전 config.yml에서도 확인된 버전은 켜지고, 비슷하기만 한 버전은 막힌다. */
    @Test
    void missingKeyUsesTheVerifiedDefaultsExactly() {
        var config = new YamlConfiguration();
        assertTrue(VerifiedVersions.MEOWECO.includes(config, "26.11.0"));
        assertTrue(VerifiedVersions.MEOWECO.includes(config, "26.11.1"));
        assertTrue(VerifiedVersions.ULTIMATESHOP.includes(config, "5.4.0"));
        for (var other : new String[]{"26.10.0", "26.11.0-SNAPSHOT", " 26.11.0", "", null}) {
            assertFalse(VerifiedVersions.MEOWECO.includes(config, other), String.valueOf(other));
        }
    }

    /** 적은 목록이 기본값을 대신한다: 비우면 아무 버전도 켜지 않는다. */
    @Test
    void configuredListReplacesTheDefaults() {
        var config = new YamlConfiguration();
        config.set("verified-versions.ultimateshop", List.of("5.5.0"));
        config.set("verified-versions.meoweco", List.of());
        assertEquals(List.of("5.5.0"), VerifiedVersions.ULTIMATESHOP.list(config));
        assertFalse(VerifiedVersions.ULTIMATESHOP.includes(config, "5.4.0"));
        assertFalse(VerifiedVersions.MEOWECO.includes(config, "26.11.0"));
    }
}
