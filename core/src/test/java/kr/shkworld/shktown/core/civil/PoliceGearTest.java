package kr.shkworld.shktown.core.civil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import kr.shkworld.shktown.core.civil.PoliceGear.Refusal;
import kr.shkworld.shktown.core.civil.PoliceGear.Viewer;
import org.junit.jupiter.api.Test;

class PoliceGearTest {
    private static Map<String, Object> node(Map<String, Object> items) {
        var node = new LinkedHashMap<String, Object>();
        node.put("items", items);
        return node;
    }

    private static PoliceGear.Config sample(List<String> warnings) {
        var items = new LinkedHashMap<String, Object>();
        items.put("taser", Map.of("name", "테이저건", "price", 5000, "item", "shktown:police_taser"));
        items.put("pistol_ammo", Map.of("name", "피스톨 탄약 30발", "price", 500, "item", "", "amount", 30));
        items.put("shield", Map.of("name", "경찰 진압 방패", "item", "shktown:police_shield"));
        items.put("vest", Map.of("name", "방탄복", "price", 200000, "item", "shktown:police_body_armor"));
        return PoliceGear.parse(node(items), warnings);
    }

    @Test
    void parsesPricesAmountsAndUnsellableItems() {
        var warnings = new ArrayList<String>();
        var config = sample(warnings);
        assertTrue(warnings.isEmpty(), warnings.toString());
        assertEquals(List.of("taser", "pistol_ammo", "shield", "vest"), List.copyOf(config.items().keySet()));
        assertEquals(30, config.items().get("pistol_ammo").amount());
        assertEquals(1, config.items().get("taser").amount());
        assertFalse(config.items().get("shield").forSale());
        assertEquals(PoliceGear.Config.DEFAULT_REFRESH_SECONDS, config.fundRefreshSeconds());
    }

    @Test
    void badItemsAreSkippedWithWarnings() {
        var items = new LinkedHashMap<String, Object>();
        items.put("Bad-Id", Map.of("name", "x", "price", 1));
        items.put("ammo_raw", Map.of("name", "x", "price", 1));
        items.put("noname", Map.of("price", 1));
        items.put("free", Map.of("name", "x", "price", 0));
        items.put("half", Map.of("name", "x", "price", 1.5));
        items.put("zero", Map.of("name", "x", "price", 1, "amount", 0));
        items.put("ok", Map.of("name", "정상", "price", 1));
        var warnings = new ArrayList<String>();
        var config = PoliceGear.parse(node(items), warnings);
        // "Bad-Id"는 소문자로 바꿔도 '-'가 남아 틀린 ID다
        assertEquals(List.of("ok"), List.copyOf(config.items().keySet()));
        assertEquals(6, warnings.size(), warnings.toString());
    }

    @Test
    void oneSetGivesSeveralItems() {
        var config = PoliceGear.parse(node(Map.of("uniform", Map.of("name", "제복 세트", "price", 20000, "items",
                List.of("shktown:police_uniform_head", "shktown:police_uniform_top")))), new ArrayList<>());
        var uniform = config.items().get("uniform");
        assertEquals(List.of("shktown:police_uniform_head", "shktown:police_uniform_top"), uniform.items());
        assertEquals(2, uniform.total());
        assertTrue(uniform.ready());
        assertFalse(sample(new ArrayList<>()).items().get("pistol_ammo").ready(), "지급할 아이템이 없으면 살 수 없다");
    }

    @Test
    void refreshSecondsMustBePositive() {
        var warnings = new ArrayList<String>();
        var node = new LinkedHashMap<String, Object>();
        node.put("fund-refresh-seconds", 0);
        assertEquals(PoliceGear.Config.DEFAULT_REFRESH_SECONDS, PoliceGear.parse(node, warnings).fundRefreshSeconds());
        assertEquals(1, warnings.size());
        node.put("fund-refresh-seconds", 10);
        assertEquals(10, PoliceGear.parse(node, new ArrayList<>()).fundRefreshSeconds());
    }

    @Test
    void onlyChiefBuysAndReasonsComeBeforeMoney() {
        var config = sample(new ArrayList<>());
        assertEquals(Refusal.NOT_CHIEF, PoliceGear.check(config, "taser", Viewer.MEMBER).refusal());
        assertEquals(Refusal.NOT_CHIEF, PoliceGear.check(config, "taser", Viewer.NONE).refusal());
        assertEquals(Refusal.UNKNOWN, PoliceGear.check(config, "rocket", Viewer.CHIEF).refusal());
        assertEquals(Refusal.NOT_FOR_SALE, PoliceGear.check(config, "shield", Viewer.CHIEF).refusal());
        assertEquals(Refusal.NOT_READY, PoliceGear.check(config, "pistol_ammo", Viewer.CHIEF).refusal());
        var ok = PoliceGear.check(config, "TASER", Viewer.CHIEF);
        assertTrue(ok.ok());
        assertEquals("taser", ok.item().id());
        assertEquals("not-for-sale", Refusal.NOT_FOR_SALE.key());
    }

    @Test
    void menuValues() {
        var config = sample(new ArrayList<>());
        assertEquals("chief", PoliceGear.placeholder("gear_state", config, Viewer.CHIEF, OptionalLong.empty()));
        assertEquals("member", PoliceGear.placeholder("gear_state", config, Viewer.MEMBER, OptionalLong.empty()));
        assertEquals("", PoliceGear.placeholder("gear_state", config, Viewer.NONE, OptionalLong.empty()));
        assertEquals("200,000", PoliceGear.placeholder("gear_price_vest", config, Viewer.NONE, OptionalLong.empty()));
        assertEquals("200000", PoliceGear.placeholder("gear_price_vest_raw", config, Viewer.NONE, OptionalLong.empty()));
        assertEquals("500", PoliceGear.placeholder("gear_price_pistol_ammo", config, Viewer.NONE, OptionalLong.empty()));
        assertEquals("500", PoliceGear.placeholder("gear_price_pistol_ammo_raw", config, Viewer.NONE, OptionalLong.empty()));
        // 구매 불가는 빈 값, 모르는 장비는 null (PlaceholderAPI에 모르는 키로 넘긴다)
        assertEquals("", PoliceGear.placeholder("gear_price_shield", config, Viewer.NONE, OptionalLong.empty()));
        assertEquals("", PoliceGear.placeholder("gear_price_shield_raw", config, Viewer.NONE, OptionalLong.empty()));
        assertNull(PoliceGear.placeholder("gear_price_rocket", config, Viewer.NONE, OptionalLong.empty()));
        assertNull(PoliceGear.placeholder("gear_other", config, Viewer.NONE, OptionalLong.empty()));
        assertEquals("yes", PoliceGear.placeholder("gear_ready_taser", config, Viewer.NONE, OptionalLong.empty()));
        assertEquals("", PoliceGear.placeholder("gear_ready_pistol_ammo", config, Viewer.NONE, OptionalLong.empty()));
        assertEquals("", PoliceGear.placeholder("gear_ready_shield", config, Viewer.NONE, OptionalLong.empty()));
        assertNull(PoliceGear.placeholder("gear_ready_rocket", config, Viewer.NONE, OptionalLong.empty()));
    }

    @Test
    void fundIsGroupedAndNegativeInDeficit() {
        var config = sample(new ArrayList<>());
        assertEquals("", PoliceGear.placeholder("fund", config, Viewer.CHIEF, OptionalLong.empty()));
        assertEquals("", PoliceGear.placeholder("fund_raw", config, Viewer.CHIEF, OptionalLong.empty()));
        assertEquals("1,234,567", PoliceGear.placeholder("fund", config, Viewer.CHIEF, OptionalLong.of(1_234_567)));
        assertEquals("-10,000,000", PoliceGear.placeholder("fund", config, Viewer.CHIEF, OptionalLong.of(-10_000_000)));
        assertEquals("-10000000", PoliceGear.placeholder("fund_raw", config, Viewer.CHIEF, OptionalLong.of(-10_000_000)));
        assertEquals("0", PoliceGear.placeholder("fund", config, Viewer.CHIEF, OptionalLong.of(0)));
    }
}
