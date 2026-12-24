package kr.shkworld.shktown.service.navigation;

import kr.shkworld.shktown.core.navigation.NavGuide.Waypoint;
import org.bukkit.Particle;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DestinationEffectTest {
    private static final DestinationEffect SHIPPED =
            new DestinationEffect(32, 10, Optional.of(Particle.FIREWORK), Optional.of(Particle.HAPPY_VILLAGER));
    private final List<String> warnings = new ArrayList<>();

    /** 업데이트가 고치지 않는 현장 파일에 새 줄이 없어도 JAR 기본값으로 보인다. */
    @Test
    void siteFileWithoutTheSectionUsesShippedDefaults() throws Exception {
        assertEquals(SHIPPED, parse("arrival-radius: 5\ndestinations: []\n"));
        assertEquals(List.of(), warnings);
    }

    @Test
    void siteFileOverridesOnlyTheLinesItHas() throws Exception {
        assertEquals(new DestinationEffect(20, 10, Optional.of(Particle.FIREWORK), Optional.empty()),
                parse("destination-effect:\n  distance: 20\n  base: ''\n"));
        assertEquals(List.of(), warnings);
    }

    /** 모르는 이름과 색을 따로 정해야 하는 파티클은 알리고 그것만 뺀다. */
    @Test
    void unusableParticlesAreSkippedWithAWarning() throws Exception {
        var effect = parse("destination-effect:\n  pillar: nothing_like_this\n  base: dust\n");

        assertFalse(effect.enabled());
        assertEquals(2, warnings.size());
        assertTrue(warnings.get(0).contains("nothing_like_this"));
    }

    @Test
    void zeroDistanceTurnsItOffAndLargeValuesAreLimited() throws Exception {
        assertFalse(parse("destination-effect:\n  distance: 0\n").enabled());
        var limited = parse("destination-effect:\n  distance: 9999\n  height: 9999\n");
        assertEquals(128, limited.distance());
        assertEquals(20, limited.height());
    }

    @Test
    void showsOnlyWithinTheDistance() {
        var point = new Waypoint("시청", 100, 64, 100);
        assertTrue(SHIPPED.reaches(point, 100, 64, 132));
        assertFalse(SHIPPED.reaches(point, 100, 64, 132.5));
        assertFalse(DestinationEffect.OFF.reaches(point, 100, 64, 100));
    }

    private DestinationEffect parse(String site) throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(site);
        try (var reader = new InputStreamReader(Objects.requireNonNull(
                getClass().getClassLoader().getResourceAsStream("navigation.yml")), StandardCharsets.UTF_8)) {
            yaml.setDefaults(YamlConfiguration.loadConfiguration(reader));
        }
        return DestinationEffect.parse(yaml, warnings::add);
    }
}
