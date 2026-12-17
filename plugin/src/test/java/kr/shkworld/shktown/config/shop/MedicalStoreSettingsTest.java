package kr.shkworld.shktown.config.shop;

import kr.shkworld.shktown.config.civil.CivilConfig;
import kr.shkworld.shktown.core.shop.ShopCatalog;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** medical.yml store (MEDICAL-REQ-013·014·016): 확정 가격, 기본 꺼짐, 공무직 설정과의 정합, 로프 비판매. */
class MedicalStoreSettingsTest {
    private static YamlConfiguration load(String name) throws Exception {
        try (var in = Objects.requireNonNull(MedicalStoreSettingsTest.class.getClassLoader().getResourceAsStream(name))) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    private static ShopSettings shipped() throws Exception {
        return ShopSettings.parse(load("medical.yml").getConfigurationSection("store"), "medical");
    }

    private static long total(ShopSettings settings, String product) {
        return ((ShopCatalog.Result.Quoted) settings.catalog().quote(product, 1)).quote().total();
    }

    @Test
    void shippedPricesMatchTheConfirmedSpecAndTheStoreIsOffByDefault() throws Exception {
        var settings = shipped();
        assertFalse(settings.enabled());
        assertEquals("medical", settings.agency());
        assertEquals(Set.of("chief"), settings.orderers(), "의료청장만 주문");
        assertTrue(settings.allowReturn(), "119 창고는 반환을 받는다");
        assertEquals(5_000, total(settings, "AED"));
        assertEquals(1_000, total(settings, "주사기"));
        for (var gender : List.of("남자", "여자")) {
            for (var part : List.of("모자", "상의", "하의", "신발")) {
                assertEquals(20_000, total(settings, gender + "근무복" + part));
            }
            assertEquals(80_000, total(settings, gender + "근무복"), "한 벌은 네 부위 합");
        }
    }

    @Test
    void theCatalogHasTheTenConfirmedItemsAndNotTheRope() throws Exception {
        var items = List.copyOf(shipped().catalog().itemIds());
        assertEquals(10, items.size());
        assertTrue(items.contains("shktown:civil_aed"));
        assertTrue(items.contains("shktown:medical_syringe_119"));
        for (var gender : List.of("male", "female")) {
            for (var part : List.of("head", "chest", "legs", "feet")) {
                assertTrue(items.contains("shktown:medical_uniform_" + gender + "_" + part));
            }
        }
        assertFalse(shipped().catalog().sells("shktown:ems_rope"), "로프는 판매하지 않는다");
    }

    @Test
    void shippedStoreIsConsistentWithTheShippedCivilServiceFile() throws Exception {
        // 목적: 창고 물품이 퇴근 회수·본인 인벤토리 전용에서 빠지면 업무 물품이 퇴근 뒤에 남거나 거래될 수 있다.
        var rules = CivilConfig.parse(load("civil-service.yml"));
        assertEquals(List.of(), shipped().problems(rules));
        var duty = rules.agency("medical").orElseThrow().duty().orElseThrow();
        assertTrue(duty.ownInventoryOnly());
        assertTrue(rules.ownInventoryOnlyItems().containsAll(shipped().catalog().itemIds()));
        assertEquals("medical", duty.fundAccount());
    }

    @Test
    void aMissingOffDutyItemBlocksTheStore() throws Exception {
        var civil = load("civil-service.yml");
        civil.set("agencies.medical.duty.off-duty-items", List.of("shktown:civil_aed"));
        var problems = shipped().problems(CivilConfig.parse(civil));
        assertTrue(problems.stream().anyMatch(p -> p.contains("shktown:medical_syringe_119")), problems.toString());
    }

    @Test
    void returnsCanBeTurnedOffAndTheCityHallDefaultsToNoReturns() throws Exception {
        var yaml = load("medical.yml");
        yaml.set("store.allow-return", false);
        assertFalse(ShopSettings.parse(yaml.getConfigurationSection("store"), "medical").allowReturn());
        var cityHall = ShopSettings.parse(load("config.yml").getConfigurationSection("cityhall.shop"));
        assertFalse(cityHall.allowReturn(), "시청 창고는 반환을 받지 않는다 (기존 동작)");
    }
}
