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

    /** 표시 이름은 종류만("도축장 " 접두사 없음), 이름은 예전 힌트 이미지 중심 높이(hint-offset)에 놓인다. */
    @Test
    void defaultsLabelEachAnimalWithoutPrefixAndPlaceNameAtHintHeight() throws Exception {
        var presentation = SlaughterPresentation.load(defaults());
        var expected = java.util.Map.of("chicken", "닭", "pig", "돼지", "cow", "소");
        expected.forEach((key, label) -> {
            var look = presentation.look(key);
            assertEquals(label, look.label(), key);
            assertEquals(look.hintOffset(), look.nameOffset(), key + ": 이름이 예전 힌트 이미지 위치에 놓여야 한다");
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
        assertEquals(look.hintOffset(), look.nameOffset());
    }

    /** 완료 사운드: 기본 파일에 있고, 키가 없는 예전 서버 파일은 코드 기본값, 빈 값은 끈다. */
    @Test
    void completeSoundFollowsConfigWithSafeFallbacks() throws Exception {
        assertEquals("minecraft:entity.player.levelup", SlaughterPresentation.load(defaults()).completeSound());
        assertEquals(SlaughterPresentation.DEFAULT_COMPLETE_SOUND, SlaughterPresentation.load(new YamlConfiguration()).completeSound());
        var yaml = new YamlConfiguration();
        yaml.set("complete-sound", "");
        assertEquals("", SlaughterPresentation.load(yaml).completeSound());
    }
}
