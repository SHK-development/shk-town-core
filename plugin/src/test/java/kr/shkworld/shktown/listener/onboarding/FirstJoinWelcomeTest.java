package kr.shkworld.shktown.listener.onboarding;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/** config.yml ui.welcome-menu·welcome-delay-ticks: 기본 꺼짐, 켰을 때 명령, 잘못된 값 처리. */
class FirstJoinWelcomeTest {
    private static YamlConfiguration ui(String yaml) throws Exception {
        var config = new YamlConfiguration();
        config.loadFromString(yaml);
        return config;
    }

    @Test
    void shippedConfigKeepsWelcomeOff() throws Exception {
        try (var in = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream("config.yml"))) {
            var config = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            var warnings = new ArrayList<String>();
            assertTrue(FirstJoinWelcome.Settings.parse(config.getConfigurationSection("ui"), warnings::add).isEmpty());
            assertTrue(warnings.isEmpty());
            assertTrue(config.contains("ui.welcome-menu"), "운영자가 찾을 수 있게 키는 기본 설정에 있어야 한다");
        }
    }

    @Test
    void enabledMenuOpensThroughShkuiAfterDelay() throws Exception {
        var settings = FirstJoinWelcome.Settings.parse(ui("welcome-menu: shk-welcome\nwelcome-delay-ticks: 60"), w -> fail(w))
                .orElseThrow();
        assertEquals(60, settings.delayTicks());
        assertEquals("shkui open shk-welcome Steve", settings.command("Steve"));
    }

    @Test
    void missingDelayUsesDefault() throws Exception {
        var settings = FirstJoinWelcome.Settings.parse(ui("welcome-menu: shk-welcome"), w -> fail(w)).orElseThrow();
        assertEquals(FirstJoinWelcome.DEFAULT_DELAY_TICKS, settings.delayTicks());
    }

    @Test
    void outOfRangeDelayFallsBackWithWarning() throws Exception {
        for (var bad : new String[]{"-1", "201"}) {
            var warnings = new ArrayList<String>();
            var settings = FirstJoinWelcome.Settings.parse(ui("welcome-menu: shk-welcome\nwelcome-delay-ticks: " + bad),
                    warnings::add).orElseThrow();
            assertEquals(FirstJoinWelcome.DEFAULT_DELAY_TICKS, settings.delayTicks());
            assertEquals(1, warnings.size());
        }
    }

    @Test
    void menuNameThatCouldInjectCommandIsRejected() throws Exception {
        var warnings = new ArrayList<String>();
        assertTrue(FirstJoinWelcome.Settings.parse(ui("welcome-menu: 'shk-welcome Steve; op x'"), warnings::add).isEmpty());
        assertEquals(1, warnings.size());
    }

    @Test
    void blankOrMissingSectionIsOff() throws Exception {
        assertTrue(FirstJoinWelcome.Settings.parse(ui("welcome-menu: '  '"), w -> fail(w)).isEmpty());
        assertTrue(FirstJoinWelcome.Settings.parse(null, w -> fail(w)).isEmpty());
    }
}
