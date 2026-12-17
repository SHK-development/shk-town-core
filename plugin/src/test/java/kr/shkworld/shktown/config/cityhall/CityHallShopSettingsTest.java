package kr.shkworld.shktown.config.cityhall;

import kr.shkworld.shktown.config.civil.CivilConfig;
import kr.shkworld.shktown.core.cityhall.CityHallCatalog;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** config.yml cityhall.shop (CITYHALL-REQ-013·014·018·019): 확정 가격, 기본값, 공무직 설정과의 정합, 잘못된 설정 거절. */
class CityHallShopSettingsTest {
    private static YamlConfiguration load(String name) throws Exception {
        try (var in = Objects.requireNonNull(CityHallShopSettingsTest.class.getClassLoader().getResourceAsStream(name))) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    private static CityHallShopSettings shipped() throws Exception {
        return CityHallShopSettings.parse(load("config.yml").getConfigurationSection("cityhall.shop"));
    }

    private static long total(CityHallShopSettings settings, String product, int quantity) {
        return ((CityHallCatalog.Result.Quoted) settings.catalog().quote(product, quantity)).quote().total();
    }

    @Test
    void shippedPricesMatchTheConfirmedSpecAndTheShopIsOffByDefault() throws Exception {
        var settings = shipped();
        assertFalse(settings.enabled(), "택시권·시청복 CraftEngine 아이템이 등록되기 전에는 꺼 둔다");
        assertEquals("cityhall", settings.agency());
        assertEquals(Set.of("mayor"), settings.orderers(), "[임시] 주문자는 시청장만");
        assertEquals(10_000, total(settings, "이동권", 1));
        assertEquals(5_000, total(settings, "택시권", 1));
        assertEquals(10_000, total(settings, "시청복모자", 1));
        assertEquals(10_000, total(settings, "시청복상의", 1));
        assertEquals(10_000, total(settings, "시청복하의", 1));
        assertEquals(10_000, total(settings, "시청복신발", 1));
        assertEquals(40_000, total(settings, "시청복", 1), "한 벌은 네 부위 합");
    }

    @Test
    void shippedItemIdsAreTheExistingTravelTicketAndTheProvisionalNewOnes() throws Exception {
        assertEquals(List.of("shktown:cityhall_travel_ticket", "shktown:cityhall_taxi_ticket",
                "shktown:cityhall_uniform_head", "shktown:cityhall_uniform_chest", "shktown:cityhall_uniform_legs",
                "shktown:cityhall_uniform_feet"), List.copyOf(shipped().catalog().itemIds()));
    }

    @Test
    void shippedShopIsConsistentWithTheShippedCivilServiceFile() throws Exception {
        // 목적: 상점 아이템이 퇴근 회수·본인 인벤토리 전용에서 빠지면 업무 물품이 퇴근 뒤에 남거나 거래될 수 있다.
        var rules = CivilConfig.parse(load("civil-service.yml"));
        assertEquals(List.of(), shipped().problems(rules));
        var duty = rules.agency("cityhall").orElseThrow().duty().orElseThrow();
        assertTrue(duty.ownInventoryOnly());
        assertTrue(rules.ownInventoryOnlyItems().containsAll(shipped().catalog().itemIds()),
                "상점 물품은 모두 거래 불가·본인 인벤토리 전용");
        assertEquals("cityhall", duty.fundAccount());
    }

    @Test
    void problemsAreReportedWhenCivilServiceDoesNotCoverTheShop() throws Exception {
        var civil = load("civil-service.yml");
        civil.set("agencies.cityhall.duty.off-duty-items", List.of("shktown:cityhall_travel_ticket"));
        civil.set("agencies.cityhall.duty.own-inventory-only", false);
        var problems = shipped().problems(CivilConfig.parse(civil));
        assertTrue(problems.stream().anyMatch(p -> p.contains("own-inventory-only")), problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.contains("shktown:cityhall_taxi_ticket")), problems.toString());
        assertEquals(1 + 5, problems.size(), "회수 목록에 없는 아이템 5개와 본인 인벤토리 전용 꺼짐");
    }

    @Test
    void unknownAgencyOrOrdererRankIsAProblem() throws Exception {
        var rules = CivilConfig.parse(load("civil-service.yml"));
        var yaml = load("config.yml");
        yaml.set("cityhall.shop.orderers", List.of("mayor", "ghost"));
        assertEquals(1, CityHallShopSettings.parse(yaml.getConfigurationSection("cityhall.shop")).problems(rules).size());
        yaml.set("cityhall.shop.orderers", List.of("mayor"));
        yaml.set("cityhall.shop.agency", "nowhere");
        assertEquals(1, CityHallShopSettings.parse(yaml.getConfigurationSection("cityhall.shop")).problems(rules).size());
    }

    @Test
    void pricesAndLimitsCanBeChangedInTheConfig() throws Exception {
        var yaml = load("config.yml");
        yaml.set("cityhall.shop.enabled", true);
        yaml.set("cityhall.shop.products.택시권.price", 7_500);
        yaml.set("cityhall.shop.max-quantity", 5);
        yaml.set("cityhall.shop.orderers", List.of("mayor", "manager"));
        var settings = CityHallShopSettings.parse(yaml.getConfigurationSection("cityhall.shop"));
        assertTrue(settings.enabled());
        assertEquals(7_500 * 2, total(settings, "택시권", 2));
        assertEquals(new CityHallCatalog.Result.BadQuantity(5), settings.catalog().quote("택시권", 6));
        assertEquals(Set.of("mayor", "manager"), settings.orderers());
    }

    @Test
    void invalidSettingsAreRejected() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> CityHallShopSettings.parse(null));
        for (var change : List.<java.util.function.Consumer<YamlConfiguration>>of(
                y -> y.set("cityhall.shop.products.택시권.price", 0),
                y -> y.set("cityhall.shop.products.택시권.price", -5),
                y -> y.set("cityhall.shop.products.택시권.item", "not an id"),
                y -> y.set("cityhall.shop.products.택시권.item", null),
                y -> y.set("cityhall.shop.max-quantity", 0),
                y -> y.set("cityhall.shop.take-amount", 65),
                y -> y.set("cityhall.shop.confirm-seconds", 0),
                y -> y.set("cityhall.shop.products", null),
                y -> y.set("cityhall.shop.bundles.시청복.items", List.of("없는상품")))) {
            var yaml = load("config.yml");
            change.accept(yaml);
            assertThrows(IllegalArgumentException.class,
                    () -> CityHallShopSettings.parse(yaml.getConfigurationSection("cityhall.shop")));
        }
    }
}
