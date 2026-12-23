package kr.shkworld.shktown.service.living;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import kr.shkworld.shktown.service.living.LivingStatus.Offer;
import kr.shkworld.shktown.service.living.LivingStatus.Rule;
import org.junit.jupiter.api.Test;

/** 메뉴가 재료를 그림과 수로 보여 주는 원시 값. */
class OfferValuesTest {
    private static final Map<String, Integer> MATERIALS = Map.of("shktown:log_d", 16, "shktown:log_e", 50);

    @Test
    void licensePriceAndMaterials() {
        var offer = new Offer(1_000_000, MATERIALS);
        assertEquals("1000000", OfferValues.license("license_price", offer));
        assertEquals("1,000,000", OfferValues.license("license_price_commas", offer));
        assertEquals("2", OfferValues.license("license_count", offer));
        assertEquals("log_e", OfferValues.license("license_1_id", offer), "많이 필요한 재료가 먼저");
        assertEquals("16", OfferValues.license("license_2_need", offer));
        assertEquals("", OfferValues.license("license_3_id", offer));
        assertEquals("0", OfferValues.license("license_count", null));
        assertEquals("", OfferValues.license("license_price", null));
        assertEquals("shktown:log_e", OfferValues.itemId("log_e"));
        assertEquals("minecraft:stone", OfferValues.itemId("minecraft:stone"));
    }

    @Test
    void nextPromotion() {
        var evaluation = PromotionChecklist.evaluate(700, new Rule(2500, 50_000, MATERIALS), 50_000.0,
                id -> id.equals("shktown:log_e") ? 38 : 0, id -> id);
        assertEquals("short", OfferValues.next("next_state", evaluation, "8급"));
        assertEquals("8급", OfferValues.next("next_grade", evaluation, "8급"));
        assertEquals("50,000", OfferValues.next("next_price_commas", evaluation, "8급"));
        assertEquals("2500", OfferValues.next("next_xp_need", evaluation, "8급"));
        assertEquals("700", OfferValues.next("next_xp_have", evaluation, "8급"));
        assertEquals("2", OfferValues.next("next_count", evaluation, "8급"));
        assertEquals(List.of("log_e", "50", "38"), List.of(OfferValues.next("next_1_id", evaluation, "8급"),
                OfferValues.next("next_1_need", evaluation, "8급"), OfferValues.next("next_1_have", evaluation, "8급")));
        assertEquals("", OfferValues.next("next_3_id", evaluation, "8급"));
    }

    @Test
    void nothingToListWithoutAnOpenPromotion() {
        var top = PromotionChecklist.evaluate(0, null, 0.0, id -> 0, id -> id);
        var locked = PromotionChecklist.evaluate(0, new Rule(10, 10, MATERIALS, false), 0.0, id -> 0, id -> id);
        assertEquals("none", OfferValues.next("next_state", null, ""));
        assertEquals("max", OfferValues.next("next_state", top, ""));
        assertEquals("locked", OfferValues.next("next_state", locked, "준2급"));
        assertEquals("준2급", OfferValues.next("next_grade", locked, "준2급"));
        for (var evaluation : java.util.Arrays.asList(null, top, locked)) {
            assertEquals("0", OfferValues.next("next_count", evaluation, ""));
            assertEquals("", OfferValues.next("next_1_id", evaluation, ""));
            assertEquals("", OfferValues.next("next_price", evaluation, ""));
        }
    }

    /** 예전부터 쓰는 이름은 그대로 캐시가 답한다. */
    @Test
    void olderNamesAreLeftAlone() {
        for (var name : List.of("woodworking_license_state", "woodworking_license_action", "woodworking_license_history")) {
            assertFalse(OfferValues.LICENSE.matcher(name).matches(), name);
        }
        assertFalse(OfferValues.NEXT.matcher("woodworking_xp_next_raw").matches());
        assertTrue(OfferValues.NEXT.matcher("woodworking_next_12_have").matches());
    }
}
