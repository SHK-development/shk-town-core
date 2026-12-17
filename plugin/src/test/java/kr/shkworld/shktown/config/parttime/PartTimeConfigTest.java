package kr.shkworld.shktown.config.parttime;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** config.yml parttime: 기본 파일은 기획서 값, 시급 변경은 월요일 00:01(서울), 잘못된 값은 거부. */
class PartTimeConfigTest {
    private static java.time.Instant seoul(String time) {
        return LocalDateTime.parse(time).atZone(ZoneId.of("Asia/Seoul")).toInstant();
    }

    private static final Consumer<String> NO_WARN = warning -> {
        throw new AssertionError("예상하지 못한 경고: " + warning);
    };

    private static YamlConfiguration yaml(String text) throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return yaml;
    }

    @Test
    void shippedConfigUsesPlanValues() throws IOException {
        var config = YamlConfiguration.loadConfiguration(
                Files.newBufferedReader(Path.of("src/main/resources/config.yml"), StandardCharsets.UTF_8));
        var wages = PartTimeConfig.wages(config.getConfigurationSection("parttime"), NO_WARN);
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
                """).getConfigurationSection("parttime"), NO_WARN);
        assertEquals(9_000, wages.hourlyAt(seoul("2026-12-28T00:00:30")));
        assertEquals(9_600, wages.hourlyAt(seoul("2026-12-28T00:01")));
        assertEquals(9_600, wages.hourlyAt(seoul("2027-01-04T00:00")));
        assertEquals(10_200, wages.hourlyAt(seoul("2027-01-04T00:01")));
    }

    @Test
    void rejectsBadEntries() {
        assertThrows(IllegalArgumentException.class, () -> PartTimeConfig.wages(yaml(
                "parttime:\n  wage-changes:\n    - {from: '2026-12-29', hourly-wage: 9600}\n").getConfigurationSection("parttime"), NO_WARN), "화요일");
        assertThrows(IllegalArgumentException.class, () -> PartTimeConfig.wages(yaml(
                "parttime:\n  wage-changes:\n    - {from: 'next monday', hourly-wage: 9600}\n").getConfigurationSection("parttime"), NO_WARN));
        assertThrows(IllegalArgumentException.class, () -> PartTimeConfig.wages(yaml(
                "parttime:\n  timezone: Mars/Base\n").getConfigurationSection("parttime"), NO_WARN));
        assertThrows(IllegalArgumentException.class, () -> PartTimeConfig.wages(yaml(
                "parttime:\n  premium-max-minutes: 60\n").getConfigurationSection("parttime"), NO_WARN), "프리미엄이 일반보다 짧다");
        // 시급 값 자체가 틀리면 거부 (PM 2026-12-18): 소수·음수·600원 단위 아님
        for (var wage : List.of("9600.5", "-600", "9700")) {
            assertThrows(IllegalArgumentException.class, () -> PartTimeConfig.wages(yaml(
                    "parttime:\n  wage-changes:\n    - {from: '2026-12-28', hourly-wage: " + wage + "}\n")
                    .getConfigurationSection("parttime"), NO_WARN), wage);
        }
    }

    /** 형식이 틀린 항목은 말없이 빠지지 않고 경고를 남긴 뒤 건너뛴다 (QA L2 a·b, PM 2026-12-18). */
    @Test
    void malformedWageChangesAreWarnedAndSkipped() throws Exception {
        for (var text : List.of(
                "parttime:\n  wage-changes: {from: '2026-12-28', hourly-wage: 9600}\n",
                "parttime:\n  wage-changes:\n    - '2026-12-28 9600'\n",
                "parttime:\n  wage-changes:\n    - {from: '2026-12-28'}\n",
                "parttime:\n  wage-changes:\n    - {hourly-wage: 9600}\n")) {
            var warnings = new ArrayList<String>();
            var wages = PartTimeConfig.wages(yaml(text).getConfigurationSection("parttime"), warnings::add);
            assertTrue(wages.changes().isEmpty(), text);
            assertEquals(1, warnings.size(), text);
        }
        var warnings = new ArrayList<String>();
        var wages = PartTimeConfig.wages(yaml("""
                parttime:
                  wage-changes:
                    - 'oops'
                    - {from: '2026-12-28', hourly-wage: 9600}
                """).getConfigurationSection("parttime"), warnings::add);
        assertEquals(1, warnings.size());
        assertEquals(9_600, wages.hourlyAt(seoul("2026-12-28T00:01")), "올바른 항목은 그대로 적용");
    }
}
