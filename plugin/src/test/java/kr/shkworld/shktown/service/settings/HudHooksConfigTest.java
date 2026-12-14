package kr.shkworld.shktown.service.settings;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class HudHooksConfigTest {
    @Test
    void 기본_설정의_HUD_훅은_읽히고_YAML_불리언_키를_쓰지_않는다() throws Exception {
        try (var in = HudHooksConfigTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            var yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            var hooks = yaml.getConfigurationSection("ui.hud-hooks");
            assertEquals(java.util.List.of("hud hud remove {player} hud"), hooks.getStringList("hide"));
            assertEquals(java.util.List.of("hud hud add {player} hud"), hooks.getStringList("show"));
            // on/off로 쓰면 SnakeYAML이 true/false 키로 바꿔 아무것도 읽히지 않는다
            assertFalse(hooks.getKeys(false).contains("true") || hooks.getKeys(false).contains("false"));
        }
    }
}
