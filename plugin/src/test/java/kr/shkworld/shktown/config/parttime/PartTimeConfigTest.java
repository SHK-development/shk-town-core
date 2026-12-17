package kr.shkworld.shktown.config.parttime;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;

/** config.yml parttime: 기본 파일은 기획서 값, 시급 변경은 월요일 00:01(서울), 잘못된 값은 거부. */
class PartTimeConfigTest {
    private static java.time.Instant seoul(String time) {
        return LocalDateTime.parse(time).atZone(ZoneId.of("Asia/Seoul")).toInstant();
    }

    private static YamlConfiguration yaml(String text) throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return yaml;
    }

    @Test
    void shippedConfigUsesPlanValues() throws IOException {
        var config = YamlConfiguration.loadConfiguration(
                Files.newBufferedReader(Path.of("src/main/resources/config.yml"), StandardCharsets.UTF_8));
        var wages = PartTimeConfig.wages(config.getConfigurationSection("parttime"));
        assertEquals(1_500, wages.perPeriodAt(seoul("2026-12-18T12:00")));
        assertEquals(180, wages.pay().maxMinutes(false));
        assertEquals(360, wages.pay().maxMinutes(true));
        assertTrue(wages.changes().isEmpty(), "기본 파일에는 시급 변경이 없다");
        var seats = config.getConfigurationSection("parttime.seats").getKeys(false);
        assertTrue(seats.size() >= 10 && seats.size() <= 15, "오픈 초기 자리 약 10~15개: " + seats.size());
    }

    @Test
    void quotedAndUnquotedMondaysApplyAtOneMinutePastMidnightSeoul() throws Exception {
        var wages = PartTimeConfig.wages(yaml("""
                parttime:
                  wage-changes:
                    - {from: '2026-12-28', hourly-wage: 9600}
                    - {from: 2027-01-04, hourly-wage: 10200}
                """).getConfigurationSection("parttime"));
        assertEquals(9_000, wages.hourlyAt(seoul("2026-12-28T00:00:30")));
        assertEquals(9_600, wages.hourlyAt(seoul("2026-12-28T00:01")));
        assertEquals(9_600, wages.hourlyAt(seoul("2027-01-04T00:00")));
        assertEquals(10_200, wages.hourlyAt(seoul("2027-01-04T00:01")));
    }

    @Test
    void rejectsBadEntries() {
        assertThrows(IllegalArgumentException.class, () -> PartTimeConfig.wages(yaml(
                "parttime:\n  wage-changes:\n    - {from: '2026-12-29', hourly-wage: 9600}\n").getConfigurationSection("parttime")), "화요일");
        assertThrows(IllegalArgumentException.class, () -> PartTimeConfig.wages(yaml(
                "parttime:\n  wage-changes:\n    - {from: '2026-12-28'}\n").getConfigurationSection("parttime")));
        assertThrows(IllegalArgumentException.class, () -> PartTimeConfig.wages(yaml(
                "parttime:\n  wage-changes:\n    - {from: 'next monday', hourly-wage: 9600}\n").getConfigurationSection("parttime")));
        assertThrows(IllegalArgumentException.class, () -> PartTimeConfig.wages(yaml(
                "parttime:\n  timezone: Mars/Base\n").getConfigurationSection("parttime")));
        assertThrows(IllegalArgumentException.class, () -> PartTimeConfig.wages(yaml(
                "parttime:\n  premium-max-minutes: 60\n").getConfigurationSection("parttime")), "프리미엄이 일반보다 짧다");
    }
}
