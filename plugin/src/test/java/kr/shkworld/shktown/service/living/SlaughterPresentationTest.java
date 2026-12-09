package kr.shkworld.shktown.service.living;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

class SlaughterPresentationTest {
    private static YamlConfiguration defaults() throws Exception {
        try (var resource = Objects.requireNonNull(SlaughterPresentationTest.class.getResourceAsStream("/skinning.yml"));
             var reader = new InputStreamReader(resource, StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        }
    }

    /** 표시 이름은 종류만("도축장 " 접두사 없음), 이름이 힌트 이미지보다 위에 온다. */
    @Test
    void defaultsLabelEachAnimalWithoutPrefixAndPlaceNameAboveHint() throws Exception {
        var presentation = SlaughterPresentation.load(defaults());
        var expected = java.util.Map.of("chicken", "닭", "pig", "돼지", "cow", "소");
        expected.forEach((key, label) -> {
            var look = presentation.look(key);
            assertEquals(label, look.label(), key);
            assertTrue(look.nameOffset() > look.hintOffset() + SlaughterPresentation.HINT_HALF_HEIGHT,
                    key + ": 이름이 이미지 윗면보다 위에 있어야 겹치지 않는다");
        });
        assertEquals(3, presentation.completeDelaySeconds());
    }

    @Test
    void completeDelayIsClampedAndUnknownAnimalFallsBack() {
        var yaml = new YamlConfiguration();
        yaml.set("session.complete-delay-seconds", 0);
        assertEquals(1, SlaughterPresentation.load(yaml).completeDelaySeconds());
        yaml.set("session.complete-delay-seconds", 9999);
        assertEquals(30, SlaughterPresentation.load(yaml).completeDelaySeconds());

        var look = SlaughterPresentation.load(new YamlConfiguration()).look("sheep");
        assertEquals("sheep", look.label());
        assertTrue(look.nameOffset() > look.hintOffset());
    }
}
