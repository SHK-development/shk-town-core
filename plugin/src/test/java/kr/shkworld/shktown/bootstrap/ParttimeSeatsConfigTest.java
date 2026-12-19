package kr.shkworld.shktown.bootstrap;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 알바 자리 구간 선택. 서버 config.yml이 {@code parttime.seats: {}}이면 알바 전체가 꺼진다 (알파 제외 용도).
 * 키가 아예 없는 예전 서버 설정일 때만 JAR 기본 자리를 쓴다.
 */
class ParttimeSeatsConfigTest {
    private static final String DEFAULTS = """
            parttime:
              seats:
                convenience: 2
                cafe: 3
            """;

    private static YamlConfiguration server(String text) throws Exception {
        var config = new YamlConfiguration();
        config.loadFromString(text);
        var defaults = new YamlConfiguration();
        defaults.load(new StringReader(DEFAULTS));
        config.setDefaults(defaults);
        return config;
    }

    @Test
    void emptySeatsMapKeepsEveryPartTimeJobOff() throws Exception {
        var section = FacilityBootstrap.seatSection(server("parttime:\n  seats: {}\n"));

        assertNotNull(section, "빈 섹션이어야 한다 (null이면 호출부가 기본값으로 착각할 수 있다)");
        assertTrue(section.getKeys(false).isEmpty(), "기본 자리로 되돌아가지 않는다");
    }

    @Test
    void missingKeyFallsBackToTheJarDefaults() throws Exception {
        var section = FacilityBootstrap.seatSection(server("other: 1\n"));

        assertEquals(2, section.getKeys(false).size());
        assertEquals(3, section.getInt("cafe"));
    }

    @Test
    void configuredSeatsAreUsedAsTheyAre() throws Exception {
        var section = FacilityBootstrap.seatSection(server("parttime:\n  seats:\n    cafe: 1\n"));

        assertEquals(java.util.Set.of("cafe"), section.getKeys(false));
        assertEquals(1, section.getInt("cafe"));
    }
}
