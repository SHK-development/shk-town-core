package kr.shkworld.shktown.config.living;

import kr.shkworld.shktown.command.living.LivingJobCommands;
import kr.shkworld.shktown.core.license.LicenseType;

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
class LivingJobOffersTest {
    static YamlConfiguration resource(String name) throws IOException, InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        try (var reader = new InputStreamReader(Objects.requireNonNull(
                LivingJobOffersTest.class.getResourceAsStream("/" + name)), StandardCharsets.UTF_8)) {
            yaml.load(reader);
        }
        return yaml;
    }

    static LivingJobOffers offers(String yaml) throws InvalidConfigurationException {
        var config = new YamlConfiguration();
        config.loadFromString(yaml);
        return LivingJobOffers.load(config);
    }

    @Test
    void woodcuttingDefaultsMatchTheSpecification() throws Exception {
        var wood = LivingJobOffers.load(resource("woodcutting.yml"));
        assertEquals(new LivingJobOffers.Tool("shktown:logging_axe_basic", 50), wood.tool().orElseThrow());
        assertEquals(new LivingJobOffers.Promotion(2500, 50_000, Map.of("shktown:log_e", 20)), wood.promotions().get(9));
        assertEquals(new LivingJobOffers.Promotion(25_000, 500_000,
                Map.of("shktown:log_e", 100, "shktown:log_d", 32, "shktown:log_c", 5)), wood.promotions().get(6));
        assertEquals(List.of("묘목"), List.copyOf(wood.exchanges().keySet()), "상자 교환 제거 (D-001)");
        assertEquals(new LivingJobOffers.Trade("shktown:logging_sapling", 10, 10_000, null), wood.exchanges().get("묘목"));
        var delivery = wood.delivery().orElseThrow();
        assertEquals(ZoneId.of("Asia/Seoul"), delivery.zone());
        assertEquals(List.of("e", "d", "c"), List.copyOf(delivery.quests().keySet()), "Skript 이전 기록과 같은 키");
        assertEquals(new LivingJobOffers.Trade("shktown:log_c", 5, 30_000, "shktown:logging_rare_box"), delivery.quests().get("c"));
    }

    @Test
    void miningDefaultsMatchTheSpecification() throws Exception {
        var mining = LivingJobOffers.load(resource("mining.yml"));
        assertEquals(new LivingJobOffers.Tool("shktown:mining_pickaxe_basic", 50), mining.tool().orElseThrow(), "MINING-REQ-004");
        assertEquals(Map.of("shktown:mining_coal", 20), mining.promotions().get(9).materials(), "MINING-REQ-003");
        assertEquals(Map.of("shktown:mining_coal", 50), mining.promotions().get(8).materials());
        assertEquals(Map.of("shktown:mining_coal", 50, "shktown:mining_copper_ore", 16), mining.promotions().get(7).materials());
        assertEquals(Map.of("shktown:mining_coal", 100, "shktown:mining_copper_ore", 32, "shktown:mining_iron_ore", 5),
                mining.promotions().get(6).materials());
        assertEquals(new LivingJobOffers.Trade("shktown:mining_sulfur", 20, 8_000, null), mining.exchanges().get("유황"), "MINING-REQ-006");
        org.junit.jupiter.api.Assertions.assertFalse(mining.exchanges().containsKey("자수정"), "자수정→희귀한 채광 상자 교환 제거 (D-001)");
        assertEquals(List.of("유황"), List.copyOf(mining.exchanges().keySet()));
        var quests = mining.delivery().orElseThrow().quests();
        assertEquals(List.of("석탄", "구리", "철"), List.copyOf(quests.keySet()), "MINING-REQ-005");
        assertEquals(30, quests.get("석탄").amount());
        assertEquals(10, quests.get("구리").amount());
        assertEquals(5, quests.get("철").amount());
        quests.values().forEach(quest -> assertEquals(30_000, quest.money()));
    }

    /** RESOURCE-NODE-DEC-001: 채광과 벌목은 같은 성장 체계 (등급별 필요 XP·금액이 같다). */
    @Test
    void miningAndWoodcuttingPromotionsCostTheSameXpAndMoney() throws Exception {
        var mining = LivingJobOffers.load(resource("mining.yml")).promotions();
        var wood = LivingJobOffers.load(resource("woodcutting.yml")).promotions();
        assertEquals(wood.keySet(), mining.keySet());
        for (int grade = 6; grade <= 9; grade++) {
            assertEquals(wood.get(grade).xp(), mining.get(grade).xp(), grade + "급 XP");
            assertEquals(wood.get(grade).price(), mining.get(grade).price(), grade + "급 금액");
        }
        assertEquals(List.of(2500, 5000, 10_000, 25_000),
                List.of(mining.get(9).xp(), mining.get(8).xp(), mining.get(7).xp(), mining.get(6).xp()));
    }

    @Test
    void profilesUseTheirOwnLicense() {
        assertEquals(kr.shkworld.shktown.core.license.LicenseType.MINING, LivingJobCommands.Profile.MINING.license());
        assertEquals(kr.shkworld.shktown.core.license.LicenseType.WOODCUTTING, LivingJobCommands.Profile.WOODCUTTING.license());
        assertEquals(List.of("채광", "채광승급", "채광교환", "채광납품"), LivingJobCommands.Profile.MINING.commands());
    }

    @Test
    void previouslyDeployedBasicAxeKeyIsStillRead() throws Exception {
        var old = offers("basic-axe: {item: 'shktown:logging_axe_basic', price: 50}");
        assertEquals(new LivingJobOffers.Tool("shktown:logging_axe_basic", 50), old.tool().orElseThrow());
        var both = offers("""
                basic-tool: {item: 'a:new', price: 70}
                basic-axe: {item: 'a:old', price: 50}
                """);
        assertEquals("a:new", both.tool().orElseThrow().item(), "새 키가 우선");
    }

    /** 실제 기동처럼 JAR 기본값을 연결해도, 파일에 없는 기능은 그 기능만 꺼지고 이전 키도 읽는다. */
    @Test
    void sectionsMissingFromTheServerFileDoNotDisableTheJobWhenJarDefaultsAreAttached() throws Exception {
        var old = new YamlConfiguration();
        old.loadFromString("basic-axe: {item: 'a:old', price: 50}");
        old.setDefaults(resource("woodcutting.yml"));
        var offers = LivingJobOffers.load(old);
        assertEquals(new LivingJobOffers.Tool("a:old", 50), offers.tool().orElseThrow());
        assertTrue(offers.promotions().isEmpty());
        assertTrue(offers.exchanges().isEmpty());
        assertTrue(offers.delivery().isEmpty());

        for (var file : List.of("woodcutting.yml", "mining.yml", "fishing.yml", "farming.yml", "skinning.yml")) {
            var empty = new YamlConfiguration();
            empty.setDefaults(resource(file));
            var none = LivingJobOffers.load(empty);
            assertTrue(none.tool().isEmpty() && none.delivery().isEmpty() && none.purchase().isEmpty(), file);
        }
    }

    /** 승급·구매에서 재료만 지우면 돈만 받는다. JAR 기본값의 재료 때문에 설정이 거부되거나 재료가 되살아나지 않는다. */
    @Test
    void removedMaterialsStayRemovedWhenJarDefaultsAreAttached() throws Exception {
        var server = new YamlConfiguration();
        server.loadFromString("""
                license-purchase: {price: 1000, requires: {}}
                promotions:
                  '9': {xp: 10, price: 100}
                  '8': {xp: 20, price: 200, materials: {'a:x': 3}}
                """);
        server.setDefaults(resource("farming.yml"));
        var offers = LivingJobOffers.load(server);
        assertEquals(Map.of(), offers.purchase().orElseThrow().materials());
        assertEquals(new LivingJobOffers.Promotion(10, 100, Map.of()), offers.promotions().get(9));
        assertEquals(Map.of("a:x", 3), offers.promotions().get(8).materials());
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
        assertEquals(new LivingJobOffers.Trade("a:fish", 3, 15_000, null), quest, "낚시 농어처럼 금전만 주는 퀘스트");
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
                "license-purchase: {price: 1, requires: {mining: 10}}",
                "license-purchase: {price: 1, requires: {gathering_x: 8}}",
                "license-purchase: {price: 0, requires: {mining: 8}}",
                "license-purchase: {price: 1}",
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
        for (var profile : List.of(LivingJobCommands.Profile.WOODCUTTING, LivingJobCommands.Profile.MINING,
                LivingJobCommands.Profile.FISHING, LivingJobCommands.Profile.FARMING, LivingJobCommands.Profile.SLAUGHTER)) {
            for (var command : profile.commands()) {
                assertTrue(Objects.requireNonNull(commands).contains(command), command);
            }
        }
    }

    /** FISHING-REQ-003·010: 승급 재료·납품, 교환 없음, 승급 XP·금액은 벌목과 같다 (D1). */
    @Test
    void fishingDefaultsMatchTheSpecification() throws Exception {
        var fishing = LivingJobOffers.load(resource("fishing.yml"));
        assertEquals(new LivingJobOffers.Tool("shktown:fishing_rod_basic", 50), fishing.tool().orElseThrow(), "D3");
        assertEquals(Map.of("shktown:fishing_perch", 20), fishing.promotions().get(9).materials());
        assertEquals(Map.of("shktown:fishing_perch", 100, "shktown:fishing_carp", 32, "shktown:fishing_salmon", 5),
                fishing.promotions().get(6).materials());
        var wood = LivingJobOffers.load(resource("woodcutting.yml")).promotions();
        for (int grade = 6; grade <= 9; grade++) {
            assertEquals(wood.get(grade).xp(), fishing.promotions().get(grade).xp(), grade + "급 XP");
            assertEquals(wood.get(grade).price(), fishing.promotions().get(grade).price(), grade + "급 금액");
        }
        assertTrue(fishing.exchanges().isEmpty());
        var quests = fishing.delivery().orElseThrow().quests();
        assertEquals(new LivingJobOffers.Trade("shktown:fishing_perch", 30, 15_000, null), quests.get("농어"));
        assertEquals(new LivingJobOffers.Trade("shktown:fishing_carp", 10, 15_000, "shktown:fishing_box"), quests.get("잉어"));
        assertEquals(new LivingJobOffers.Trade("shktown:fishing_salmon", 5, 15_000, "shktown:fishing_rare_box"), quests.get("연어"));
    }

    /** 농사 (farming.md, 기획 §3.라): 낫 50원, 승급 재료·금액은 기획표, 교환·납품 없음. */
    @Test
    void farmingDefaultsMatchTheSpecification() throws Exception {
        var farming = LivingJobOffers.load(resource("farming.yml"));
        assertEquals(new LivingJobOffers.Tool("shktown:farming_sickle_basic", 50), farming.tool().orElseThrow(), "DEC-006");
        assertEquals(new LivingJobOffers.Promotion(2500, 100_000, Map.of("shktown:soybean", 30)), farming.promotions().get(9));
        assertEquals(new LivingJobOffers.Promotion(5000, 200_000,
                Map.of("shktown:farming_tomato", 30, "shktown:farming_carrot", 30)), farming.promotions().get(8));
        assertEquals(new LivingJobOffers.Promotion(10_000, 300_000,
                Map.of("shktown:farming_wheat", 30, "shktown:farming_rice", 30)), farming.promotions().get(7));
        assertEquals(new LivingJobOffers.Promotion(25_000, 500_000,
                Map.of("shktown:farming_corn", 30, "shktown:farming_pumpkin", 30)), farming.promotions().get(6));
        assertEquals(new LivingJobOffers.Purchase(100_000, Map.of(),
                Map.of("shktown:log_e", 30, "shktown:mining_coal", 30)), farming.purchase().orElseThrow(), "POLICIES-POL-052");
        assertTrue(farming.exchanges().isEmpty());
        assertTrue(farming.delivery().isEmpty());
    }

    /** 도축 (slaughter.md, 기획 §3.가·나): 칼 200,000원, 라이센스 구매 조건, 재료 없이 돈만 받는 승급, 교환·납품 없음. */
    @Test
    void slaughterDefaultsMatchTheSpecification() throws Exception {
        var slaughter = LivingJobOffers.load(resource("skinning.yml"));
        assertEquals(new LivingJobOffers.Tool("shktown:slaughter_knife", 200_000), slaughter.tool().orElseThrow());
        assertEquals(new LivingJobOffers.Purchase(1_200_000,
                Map.of(LicenseType.WOODCUTTING, 8, LicenseType.MINING, 8, LicenseType.FISHING, 8),
                Map.of("shktown:log_e", 60, "shktown:mining_coal", 60)), slaughter.purchase().orElseThrow());
        assertEquals(new LivingJobOffers.Promotion(1000, 600_000, Map.of()), slaughter.promotions().get(9));
        assertEquals(new LivingJobOffers.Promotion(10_000, 1_500_000, Map.of()), slaughter.promotions().get(6));
        assertEquals(4, slaughter.promotions().size(), "6급 승급 = 5급 도달, 그 위는 없음");
        assertTrue(slaughter.exchanges().isEmpty());
        assertTrue(slaughter.delivery().isEmpty());
        assertTrue(LivingJobOffers.load(resource("woodcutting.yml")).purchase().isEmpty(), "구매 섹션이 없으면 꺼짐 (튜토리얼 지급)");
    }

    /** 기획 개정으로 쉬는 교환(상자 교환 등)은 정의를 지우지 않고 enabled: false로 끈다 (POLICIES-OPEN-023). */
    @Test
    void disabledExchangeIsLeftOutButKeepsOthers() throws Exception {
        var offers = offers("""
                exchanges:
                  '나무열매': {item: 'shktown:logging_apple', amount: 5, box: 'shktown:logging_box', enabled: false}
                  '묘목': {item: 'shktown:logging_sapling', amount: 10, money: 10000}
                """);
        assertEquals(List.of("묘목"), List.copyOf(offers.exchanges().keySet()));
        assertThrows(IllegalArgumentException.class, () -> offers("""
                exchanges:
                  '묘목': {item: 'shktown:logging_sapling', amount: 10, money: 10000, enabled: 'no'}
                """));
    }

    @Test
    void 기본_설정은_납품_장소가_비어_있어_납품을_받지_않는다() throws Exception {
        for (var file : List.of("woodcutting.yml", "mining.yml", "fishing.yml")) {
            var delivery = LivingJobOffers.load(resource(file)).delivery().orElseThrow();
            assertTrue(delivery.places().isEmpty(), file + ": 맵 좌표는 서버 설정으로 넣는다 (POL-093 ③)");
            assertTrue(!delivery.atPlace("world", 0, 64, 0), file);
        }
    }

    @Test
    void 납품_장소는_양_끝을_포함한_직육면체이고_좌표_순서는_상관없다() throws Exception {
        var delivery = offers("""
                delivery:
                  timezone: Asia/Seoul
                  ends:
                    a: {item: 'shktown:x', amount: 1, money: 1}
                  places:
                    - {name: '채광장', world: world, min: [10, 60, 10], max: [0, 70, 0]}
                    - {name: '채광장', world: other, min: [0, 0, 0], max: [1, 1, 1]}
                """).delivery().orElseThrow();
        assertEquals(2, delivery.places().size());
        assertTrue(delivery.atPlace("world", 0, 60, 0));
        assertTrue(delivery.atPlace("world", 10, 70, 10));
        assertTrue(!delivery.atPlace("world", 11, 65, 5), "x 밖");
        assertTrue(!delivery.atPlace("world", 5, 71, 5), "y 밖");
        assertTrue(!delivery.atPlace("world_nether", 5, 65, 5), "다른 월드");
        assertTrue(delivery.atPlace("other", 1, 1, 1));
        assertEquals("채광장", delivery.placeNames(), "같은 이름은 한 번만 안내");
    }

    @Test
    void 납품_장소_형식이_잘못되면_시작할_때_거절한다() {
        for (var bad : List.of(
                "- {world: world, min: [0, 0, 0], max: [1, 1, 1]}",
                "- {name: '채광장', min: [0, 0, 0], max: [1, 1, 1]}",
                "- {name: '채광장', world: world, min: [0, 0], max: [1, 1, 1]}",
                "- {name: '채광장', world: world, min: [0, 0, 0.5], max: [1, 1, 1]}")) {
            assertThrows(IllegalArgumentException.class, () -> offers("""
                    delivery:
                      timezone: Asia/Seoul
                      ends:
                        a: {item: 'shktown:x', amount: 1, money: 1}
                      places:
                        %s
                    """.formatted(bad)), bad);
        }
    }
}
