package kr.shkworld.shktown.config;

import kr.shkworld.shktown.config.living.ResourceNodeRulesLoader;
import kr.shkworld.shktown.core.license.LicenseType;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/** QA N3: 서버 woodcutting.yml에 새 희귀 드롭 줄이 없을 때 JAR 기본값으로 채우고, 빠진 키를 알린다. */
class ServerYamlTest {
    private static final List<String> RARE = List.of("shktown:logging_amber", "shktown:logging_jet", "shktown:logging_petrified_wood");

    private YamlConfiguration jar(String name) throws Exception {
        try (var reader = new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/" + name)), StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        }
    }

    /** 25565 상태 재현: JAR 파일에서 희귀 3줄만 지운 서버 사본. */
    private YamlConfiguration serverWithoutRares() throws Exception {
        var server = jar("woodcutting.yml");
        for (var id : RARE) {
            server.set("drops.extras." + id, null);
        }
        return server;
    }

    @Test
    void missingRareExtrasAreFilledFromJarAndReachTheRules() throws Exception {
        var defaults = jar("woodcutting.yml");
        var server = serverWithoutRares();
        assertTrue(ResourceNodeRulesLoader.load(LicenseType.WOODCUTTING, server).extras().keySet().stream().noneMatch(RARE::contains),
                "전제: 채우지 않으면 희귀 드롭이 조용히 빠진다");

        var merged = ServerYaml.merge(server, defaults, "drops.extras");

        assertEquals(RARE.stream().map(id -> "drops.extras." + id).sorted().toList(), merged);
        var extras = ResourceNodeRulesLoader.load(LicenseType.WOODCUTTING, server).extras();
        for (var id : RARE) {
            assertEquals(ResourceNodeRulesLoader.load(LicenseType.WOODCUTTING, defaults).extras().get(id), extras.get(id), id);
        }
    }

    /** 예전 config.yml에 새 JAR을 올려도 크레딧 카드·상점·확장권이 조용히 꺼지지 않는다. 빈 맵으로 적으면 끈 것이다. */
    @Test
    void missingSectionFallsBackToJarButEmptySectionStaysEmpty() throws Exception {
        for (var path : List.of("credit.cards", "credit-shop.products", "extra-inventory.tickets")) {
            var defaults = jar("config.yml");
            var expected = Objects.requireNonNull(defaults.getConfigurationSection(path), path).getKeys(false);
            assertFalse(expected.isEmpty(), path);

            var plain = new YamlConfiguration();   // 이 호출은 빈 섹션을 실제로 만들어 넣으므로 아래와 다른 객체로 확인한다
            plain.setDefaults(defaults);
            assertTrue(Objects.requireNonNull(plain.getConfigurationSection(path)).getKeys(false).isEmpty(),
                    "전제: Bukkit은 없는 섹션을 빈 섹션으로 돌려준다");
            var old = new YamlConfiguration();
            old.setDefaults(defaults);
            assertEquals(expected, Objects.requireNonNull(ServerYaml.sectionOrDefault(old, path)).getKeys(false), path);

            var off = new YamlConfiguration();
            off.loadFromString(path.replace(".", ":\n  ") + ": {}\n");
            off.setDefaults(defaults);
            assertTrue(Objects.requireNonNull(ServerYaml.sectionOrDefault(off, path)).getKeys(false).isEmpty(), path);
        }
    }

    @Test
    void serverValuesWinIncludingZeroToDisable() throws Exception {
        var defaults = jar("woodcutting.yml");
        var server = jar("woodcutting.yml");
        server.set("drops.extras.shktown:logging_amber", 0);
        server.set("drops.extras.shktown:logging_apple", 5);

        assertTrue(ServerYaml.merge(server, defaults, "drops.extras").isEmpty());
        var extras = ResourceNodeRulesLoader.load(LicenseType.WOODCUTTING, server).extras();
        assertEquals(0, extras.get("shktown:logging_amber"), "서버에서 0으로 끈 항목은 되살리지 않는다");
        assertEquals(500, extras.get("shktown:logging_apple"), "서버 값(5%)이 JAR 값보다 우선");
    }

    @Test
    void missingKeysAreReportedAndSingleValuesFallBackToJar() throws Exception {
        var defaults = jar("woodcutting.yml");
        var server = serverWithoutRares();
        int capacity = defaults.getInt("node.capacity-min");
        server.set("node.capacity-min", null);

        var missing = ServerYaml.missingKeys(server, defaults);
        assertTrue(missing.contains("node.capacity-min"), missing.toString());
        assertTrue(missing.containsAll(RARE.stream().map(id -> "drops.extras." + id).toList()), missing.toString());

        server.setDefaults(defaults);
        assertEquals(capacity, server.getInt("node.capacity-min"), "값 하나짜리 키는 JAR 기본값으로 동작");
        assertTrue(ServerYaml.missingKeys(jar("woodcutting.yml"), defaults).isEmpty(), "같은 파일이면 경고 없음");
    }

    @Test
    void coordinatesReplacedByALocationRefAreNotMissing() throws Exception {
        var defaults = jar("farming.yml");
        assertTrue(defaults.contains("zone.world"), "JAR 기본값은 농사 구역을 좌표로 적는다");
        var server = jar("farming.yml");
        server.set("zone", null);
        server.set("zone.ref", "zone_farm");

        var missing = ServerYaml.missingKeys(server, defaults);
        assertFalse(missing.stream().anyMatch(key -> key.startsWith("zone.")), missing.toString());

        server.set("zone", null);
        assertTrue(ServerYaml.missingKeys(server, defaults).contains("zone.world"), "ref도 좌표도 없으면 빠진 것");
    }

    @Test
    void wholeMissingSectionsAreReportedApartFromSingleValues() throws Exception {
        var defaults = new YamlConfiguration();
        defaults.loadFromString("""
                license-purchase: {price: 1000, materials: {stone: 5}}
                recipes:
                  axe: {seconds: 5, hammer: {item: h, failure-consume: 10}}
                node: {min: 1, max: 2}
                """);
        var server = new YamlConfiguration();
        server.loadFromString("""
                recipes:
                  axe: {seconds: 5}
                node: {min: 1}
                """);

        var missing = ServerYaml.missingKeys(server, defaults);
        assertEquals(List.of("license-purchase", "recipes.axe.hammer"), ServerYaml.missingSections(server, missing),
                "꺼지는 구간을 값 하나가 빠진 것처럼 적으면 JAR 가격으로 켜져 있다고 읽힌다");
        assertTrue(missing.contains("node.max"), missing.toString());
        assertTrue(ServerYaml.missingSections(server, List.of("node.max")).isEmpty(), "구간은 있고 값만 없다");
    }

    @Test
    void longWarningIsShortened() {
        var keys = java.util.stream.IntStream.range(0, ServerYaml.SHOWN + 3).mapToObj(i -> "k" + i).toList();
        assertTrue(ServerYaml.summary(keys).endsWith(" 외 3개"));
        assertEquals("a, b", ServerYaml.summary(List.of("a", "b")));
    }
}
