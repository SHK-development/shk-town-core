package kr.shkworld.shktown.gathering;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 직업별 경제 활동 설정 (RESOURCE-NODE-DEC-004). 기본 설정 수치가 명세와 같고, 없는 섹션은 기능을 끈다. */
class JobOffersTest {
    static YamlConfiguration resource(String name) throws IOException, InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        try (var reader = new InputStreamReader(Objects.requireNonNull(
                JobOffersTest.class.getResourceAsStream("/" + name)), StandardCharsets.UTF_8)) {
            yaml.load(reader);
        }
        return yaml;
    }

    static JobOffers offers(String yaml) throws InvalidConfigurationException {
        var config = new YamlConfiguration();
        config.loadFromString(yaml);
        return JobOffers.load(config);
    }

    @Test
    void woodcuttingDefaultsMatchTheSpecification() throws Exception {
        var wood = JobOffers.load(resource("woodcutting.yml"));
        assertEquals(new JobOffers.Tool("shktown:logging_axe_basic", 50), wood.tool().orElseThrow());
        assertEquals(new JobOffers.Promotion(2500, 50_000, Map.of("shktown:log_e", 20)), wood.promotions().get(9));
        assertEquals(new JobOffers.Promotion(25_000, 500_000,
                Map.of("shktown:log_e", 100, "shktown:log_d", 32, "shktown:log_c", 5)), wood.promotions().get(6));
        assertEquals(List.of("사과", "묘목", "버섯"), List.copyOf(wood.exchanges().keySet()));
        assertEquals(new JobOffers.Trade("shktown:logging_sapling", 10, 10_000, null), wood.exchanges().get("묘목"));
        var delivery = wood.delivery().orElseThrow();
        assertEquals(ZoneId.of("Asia/Seoul"), delivery.zone());
        assertEquals(List.of("e", "d", "c"), List.copyOf(delivery.quests().keySet()), "Skript 이전 기록과 같은 키");
        assertEquals(new JobOffers.Trade("shktown:log_c", 5, 30_000, "shktown:logging_rare_box"), delivery.quests().get("c"));
    }

    @Test
    void previouslyDeployedBasicAxeKeyIsStillRead() throws Exception {
        var old = offers("basic-axe: {item: 'shktown:logging_axe_basic', price: 50}");
        assertEquals(new JobOffers.Tool("shktown:logging_axe_basic", 50), old.tool().orElseThrow());
        var both = offers("""
                basic-tool: {item: 'a:new', price: 70}
                basic-axe: {item: 'a:old', price: 50}
                """);
        assertEquals("a:new", both.tool().orElseThrow().item(), "새 키가 우선");
    }

    @Test
    void missingSectionsTurnTheFeatureOff() throws Exception {
        var none = offers("node: {mob: x}");
        assertTrue(none.tool().isEmpty());
        assertTrue(none.promotions().isEmpty());
        assertTrue(none.exchanges().isEmpty());
        assertTrue(none.delivery().isEmpty());
    }

    @Test
    void deliveryKeysAreCaseInsensitiveAndMoneyOnlyQuestsAreAllowed() throws Exception {
        var offers = offers("""
                delivery:
                  timezone: Asia/Seoul
                  ends:
                    E: {item: 'a:fish', amount: 3, money: 15000}
                """);
        var quest = offers.delivery().orElseThrow().quests().get("e");
        assertEquals(new JobOffers.Trade("a:fish", 3, 15_000, null), quest, "낚시 농어처럼 금전만 주는 퀘스트");
        assertNull(offers.delivery().orElseThrow().quests().get("E"));
    }

    @Test
    void malformedSettingsFailAtStartup() {
        for (var yaml : List.of(
                "basic-tool: {item: 'a:b', price: 0}",
                "basic-tool: {price: 50}",
                "promotions: {'5': {xp: 1, price: 1, materials: {'a:b': 1}}}",
                "promotions: {'x': {xp: 1, price: 1, materials: {'a:b': 1}}}",
                "promotions: {'9': {xp: 1, price: 1, materials: {}}}",
                "promotions: {'9': {xp: 0, price: 1, materials: {'a:b': 1}}}",
                "exchanges: {x: {item: 'a:b', amount: 1}}",
                "exchanges: {x: {item: 'a:b', amount: 1, money: -1, box: 'a:c'}}",
                "exchanges: {x: {item: 'a:b', amount: 0, money: 1}}",
                "delivery: {ends: {e: {item: 'a:b', amount: 1, money: 1}}}",
                "delivery: {timezone: Asia/Seoul, ends: {}}",
                "delivery: {timezone: Asia/Seoul, ends: {e: {item: 'a:b', amount: 1, money: 1}, E: {item: 'a:b', amount: 1, money: 1}}}")) {
            assertThrows(IllegalArgumentException.class, () -> offers(yaml), yaml);
        }
    }

    @Test
    void everyProfileCommandIsDeclaredInPluginYml() throws Exception {
        var commands = resource("plugin.yml").getConfigurationSection("commands");
        for (var profile : List.of(JobCommands.Profile.WOODCUTTING)) {
            for (var command : profile.commands()) {
                assertTrue(Objects.requireNonNull(commands).contains(command), command);
            }
        }
    }
}
