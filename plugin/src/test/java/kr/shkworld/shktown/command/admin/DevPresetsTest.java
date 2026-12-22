package kr.shkworld.shktown.command.admin;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 테스트 계정 프리셋 설정 읽기: 포함(@), 자리표시, 잘못된 프리셋만 빼기. */
class DevPresetsTest {
    private final List<String> warnings = new java.util.ArrayList<>();
    private final Logger logger = capture();

    private Logger capture() {
        var logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                warnings.add(record.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        return logger;
    }

    private DevPresets parse(Object... nameAndLines) {
        var raw = new LinkedHashMap<String, List<String>>();
        for (int i = 0; i < nameAndLines.length; i += 2) {
            @SuppressWarnings("unchecked")
            var lines = (List<String>) nameAndLines[i + 1];
            raw.put((String) nameAndLines[i], lines);
        }
        return DevPresets.parse(raw, logger::warning);
    }

    @Test
    void keepsLinesInOrderAndExpandsIncludesInPlace() {
        var presets = parse(
                "p1", List.of("a {target}", "b {reason}"),
                "p2", List.of("@p1", "c {target-uuid}"));
        assertEquals(List.of("p1", "p2"), presets.names());
        assertEquals(List.of("a {target}", "b {reason}"), presets.lines("p1").orElseThrow());
        assertEquals(List.of("a {target}", "b {reason}", "c {target-uuid}"), presets.lines("p2").orElseThrow(),
                "포함한 줄이 그 자리에, 순서 그대로");
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void aBadPresetIsDroppedWithAWarningAndTheOthersStay() {
        var presets = parse(
                "ok", List.of("a {target}"),
                "UPPER", List.of("a"),
                "list", List.of("a"),
                "empty", List.of(),
                "slash", List.of("/give {target} x"),
                "typo", List.of("a {tragets}"),
                "missing", List.of("@nope"),
                "loop-a", List.of("@loop-b"),
                "loop-b", List.of("@loop-a"),
                "includes-bad", List.of("@typo"));
        assertEquals(List.of("ok"), presets.names());
        assertEquals(9, warnings.size(), warnings.toString());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("typo") && w.contains("{tragets}")), "틀린 자리표시를 알려 준다");
    }

    @Test
    void unknownPresetHasNoLines() {
        assertTrue(parse("p1", List.of("a")).lines("p9").isEmpty());
    }

    @Test
    void rendersAllPlaceholdersAndKeepsPlaceholderLikeTextInTheReason() {
        var id = UUID.fromString("11111111-2222-3333-4444-555555555555");
        assertEquals("x Steve 11111111-2222-3333-4444-555555555555 시험",
                DevPresets.render("x {target} {target-uuid} {reason}", "Steve", id, "시험"));
        assertEquals("x Steve {target} {target-uuid}", DevPresets.render("x {target} {reason}", "Steve", id,
                "{target} {target-uuid}"), "사유 글에 든 자리표시는 다시 바뀌지 않는다");
    }

    @Test
    void aLineIsSelfAuditedOnlyWhenItsTemplateEndsWithTheReason() {
        assertTrue(DevPresets.selfAudited("shklicense give {target} mining {reason}"));
        assertFalse(DevPresets.selfAudited("ce item give {target} shktown:log_e"));
        assertFalse(DevPresets.selfAudited("shkbank reward {target} 1 admin"));
    }

    @Test
    void loadsFromConfigAndFallsBackToJarDefaultsWhenTheFileHasNoSection() {
        var file = YamlConfiguration.loadConfiguration(new java.io.StringReader(
                "dev-commands:\n  enabled: true\n"));
        var jar = YamlConfiguration.loadConfiguration(new java.io.StringReader(
                "dev-commands:\n  presets:\n    p1:\n      - 'a {target}'\n"));
        file.setDefaults(jar);
        assertEquals(List.of("p1"), DevPresets.load(file, logger::warning).names(), "서버 config.yml에 구간이 없으면 JAR 기본");

        var own = YamlConfiguration.loadConfiguration(new java.io.StringReader(
                "dev-commands:\n  presets:\n    mine:\n      - 'b {target}'\n"));
        own.setDefaults(jar);
        assertEquals(List.of("mine"), DevPresets.load(own, logger::warning).names(), "서버 설정이 있으면 그것만");
    }

    @Test
    void optionsAreClampedAndDefaulted() {
        var empty = DevPresets.Options.load(new YamlConfiguration());
        assertEquals(new DevPresets.Options(2, 200, true), empty);
        var set = YamlConfiguration.loadConfiguration(new java.io.StringReader(
                "dev-commands:\n  preset-options:\n    settle-ticks: 999\n    timeout-ticks: 1\n    capture-output: false\n"));
        assertEquals(new DevPresets.Options(40, 20, false), DevPresets.Options.load(set));
    }

    @Test
    void theDefaultConfigPresetsAreAllValid() throws Exception {
        // 목적: JAR 기본 config.yml의 프리셋이 틀려서 빠지는 일이 없게 한다 (P1~P4, P2D·P3P).
        try (var in = DevPresetsTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            var config = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            var presets = DevPresets.load(config, logger::warning);
            assertEquals(List.of("p1", "p2", "p2d", "p3", "p3p", "p4"), presets.names());
            assertTrue(warnings.isEmpty(), warnings.toString());
            assertEquals(16, presets.lines("p1").orElseThrow().size());
            assertTrue(presets.lines("p2").orElseThrow().containsAll(presets.lines("p1").orElseThrow()), "P2는 P1을 포함");
            assertTrue(presets.lines("p3").orElseThrow().contains("shkcivil 임명 {target} cityhall mayor {reason}"));
            assertTrue(presets.lines("p4").orElseThrow().contains("shkpro equip {target} theft {reason}"));
            assertTrue(presets.lines("p2d").orElseThrow().containsAll(presets.lines("p2").orElseThrow()), "P2D는 P2를 포함");
            assertTrue(presets.lines("p2d").orElseThrow().contains("shkpro grade {target} crafting pre_grade_2 {reason}"));
            assertTrue(presets.lines("p3p").orElseThrow().contains("shkcivil 임명 {target} police commissioner {reason}"));
            assertFalse(presets.lines("p1").orElseThrow().stream().anyMatch(line -> line.startsWith("/")));
        }
    }
}
