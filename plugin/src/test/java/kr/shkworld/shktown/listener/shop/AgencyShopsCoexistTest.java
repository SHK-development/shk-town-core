package kr.shkworld.shktown.listener.shop;

import kr.shkworld.shktown.config.cityhall.CityHallTaxiSettings;
import kr.shkworld.shktown.config.civil.CivilConfig;
import kr.shkworld.shktown.config.shop.ShopSettings;
import kr.shkworld.shktown.persistence.shop.AgencyStockStorage;
import kr.shkworld.shktown.service.shop.ShopPurchases;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 운영자가 시청 물품 상점과 119 창고, 시청 택시권을 함께 켰을 때 배포 기본 yml만으로 모두 켜지고 서로 겹치지 않는가.
 * QA 12회차 L2 프로브(2026-12-18)를 옮긴 것이다. 상점 하나씩의 설정 검사는 ShopSettingsTest·MedicalStoreSettingsTest가 맡는다.
 */
class AgencyShopsCoexistTest {
    private static final List<String> COMMON_KEYS = List.of("shop-disabled", "shop-orderer-only", "shop-header",
            "shop-line", "shop-usage", "shop-unknown", "shop-bad-quantity", "shop-quote", "shop-nothing-pending",
            "shop-cancelled", "shop-ordered", "storage-staff-only", "storage-title", "storage-stock", "storage-hint",
            "storage-notice", "storage-empty", "storage-no-space", "storage-taken", "storage-failed",
            "storage-item-missing");
    private static final List<String> RETURN_KEYS = List.of("storage-return-hint", "return-not-accepted", "return-done",
            "return-failed");

    private static YamlConfiguration load(String name) throws Exception {
        try (var in = Objects.requireNonNull(AgencyShopsCoexistTest.class.getClassLoader().getResourceAsStream(name), name)) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    private record Store(AgencyShop.Profile profile, ShopSettings settings) {
    }

    private static List<Store> bothStoresTurnedOn() throws Exception {
        var config = load("config.yml");
        config.set("cityhall.shop.enabled", true);
        var medical = load("medical.yml");
        medical.set("store.enabled", true);
        return List.of(new Store(AgencyShop.Profile.CITY_HALL, ShopSettings.parse(config.getConfigurationSection("cityhall.shop"))),
                new Store(AgencyShop.Profile.MEDICAL, ShopSettings.parse(medical.getConfigurationSection("store"), "medical")));
    }

    @Test
    void bothStoresStayOnWhenTurnedOnTogether() throws Exception {
        // 목적: 둘을 함께 켜도 어느 한쪽이 공무직 설정과 어긋나 조용히 꺼지지 않는다.
        var rules = CivilConfig.parse(load("civil-service.yml"));
        var stores = bothStoresTurnedOn();
        assertEquals(List.of("cityhall", "medical"), stores.stream().map(s -> s.settings().agency()).toList());
        for (var store : stores) {
            assertTrue(store.settings().enabled(), store.profile().logTag());
            assertEquals(List.of(), store.settings().problems(rules), store.profile().logTag() + "이 공무직 설정과 어긋남");
        }
    }

    @Test
    void theTwoStoresShareNoCommandTableLedgerReferenceOrMessages() throws Exception {
        // 목적: 같은 명령·재고 표·장부 참조 접두어·문구 묶음을 쓰면 한쪽 주문이 다른 쪽 재고나 장부에 섞인다.
        var city = AgencyShop.Profile.CITY_HALL;
        var medical = AgencyShop.Profile.MEDICAL;
        var commands = new TreeSet<>(List.of(city.orderCommand(), city.storageCommand(),
                medical.orderCommand(), medical.storageCommand()));
        assertEquals(4, commands.size(), commands.toString());
        var declared = load("plugin.yml").getConfigurationSection("commands").getKeys(false);
        assertTrue(declared.containsAll(commands), "plugin.yml에 없는 상점 명령: " + commands);

        assertNotEquals(AgencyStockStorage.cityHall().table(), AgencyStockStorage.medical().table());
        assertFalse(ShopPurchases.CITYHALL_REF_PREFIX.startsWith(ShopPurchases.MEDICAL_REF_PREFIX)
                || ShopPurchases.MEDICAL_REF_PREFIX.startsWith(ShopPurchases.CITYHALL_REF_PREFIX));
        assertNotEquals(city.messageKey(), medical.messageKey());
    }

    @Test
    void everyMessageAnEnabledStoreUsesExists() throws Exception {
        // 목적: 문구 키가 빠지면 플레이어에게 키 이름이 그대로 보인다. 반환을 받는 상점은 반환 문구도 필요하다.
        var messages = load("messages.yml");
        var missing = new ArrayList<String>();
        for (var store : bothStoresTurnedOn()) {
            var keys = new ArrayList<>(COMMON_KEYS);
            if (store.settings().allowReturn()) {
                keys.addAll(RETURN_KEYS);
            }
            for (var key : keys) {
                if (!messages.isString(store.profile().key(key))) {
                    missing.add(store.profile().key(key));
                }
            }
        }
        assertEquals(List.of(), missing, "켜진 상점이 쓰는데 messages.yml에 없는 키");
    }

    @Test
    void theCityHallStoreSellsTheTicketTheTaxiTakes() throws Exception {
        // 목적: 택시가 받는 택시권 ID와 시청 상점이 파는 ID가 다르면 산 택시권을 쓸 수 없다.
        var config = load("config.yml");
        config.set("cityhall.taxi.enabled", true);
        var taxi = CityHallTaxiSettings.parse(config.getConfigurationSection("cityhall.taxi"));
        var hall = bothStoresTurnedOn().get(0).settings();
        assertTrue(taxi.enabled());
        assertTrue(hall.catalog().sells(taxi.ticketItem()), "시청 상점이 택시권을 팔지 않음: " + taxi.ticketItem());
    }
}
