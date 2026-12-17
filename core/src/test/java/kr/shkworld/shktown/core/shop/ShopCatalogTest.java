package kr.shkworld.shktown.core.shop;

import kr.shkworld.shktown.core.shop.ShopCatalog.BundleDef;
import kr.shkworld.shktown.core.shop.ShopCatalog.Part;
import kr.shkworld.shktown.core.shop.ShopCatalog.Product;
import kr.shkworld.shktown.core.shop.ShopCatalog.Result;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 시청 물품 상점 상품·금액 계산 (CITYHALL-REQ-013·014): 확정 가격 합계, 묶음 가격 파생, 잘못된 설정·주문 거절. */
class ShopCatalogTest {
    private static Product single(String key, long price) {
        return new Product(key, key, price, List.of(new Part("shktown:" + key, 1)));
    }

    private static ShopCatalog shipped() {
        var singles = List.of(single("travel_ticket", 10_000), single("taxi_ticket", 5_000),
                single("uniform_head", 10_000), single("uniform_chest", 10_000),
                single("uniform_legs", 10_000), single("uniform_feet", 10_000));
        var bundles = List.of(new BundleDef("uniform", "시청복 한 벌",
                List.of("uniform_head", "uniform_chest", "uniform_legs", "uniform_feet")));
        return ShopCatalog.of(singles, bundles, 100);
    }

    private static ShopCatalog.Quote quoted(Result result) {
        return assertInstanceOf(Result.Quoted.class, result).quote();
    }

    @Test
    void confirmedPricesAddUpPerOrder() {
        var catalog = shipped();
        assertEquals(10_000, quoted(catalog.quote("travel_ticket", 1)).total());
        assertEquals(5_000 * 7, quoted(catalog.quote("taxi_ticket", 7)).total());
        assertEquals(10_000 * 3, quoted(catalog.quote("uniform_chest", 3)).total(), "시청복은 부위당 10,000원");
    }

    @Test
    void aUniformSetCostsTheSumOfItsPiecesAndStocksEveryPiece() {
        var quote = quoted(shipped().quote("uniform", 2));
        assertEquals(80_000, quote.total(), "4부위 x 10,000 x 2벌");
        assertEquals(List.of(new Part("shktown:uniform_head", 2), new Part("shktown:uniform_chest", 2),
                new Part("shktown:uniform_legs", 2), new Part("shktown:uniform_feet", 2)), quote.lines());
    }

    @Test
    void changingAPieceRepricesTheSetBecauseItIsNeverStoredSeparately() {
        var singles = List.of(single("a", 100), single("b", 250));
        var catalog = ShopCatalog.of(singles, List.of(new BundleDef("ab", "ab", List.of("a", "b"))), 10);
        assertEquals(350, quoted(catalog.quote("ab", 1)).total());
    }

    @Test
    void sameItemInABundleIsMergedIntoOneLine() {
        var catalog = ShopCatalog.of(List.of(single("a", 100)),
                List.of(new BundleDef("aa", "aa", List.of("a", "a"))), 10);
        var quote = quoted(catalog.quote("aa", 3));
        assertEquals(List.of(new Part("shktown:a", 6)), quote.lines());
        assertEquals(600, quote.total());
    }

    @Test
    void badQuantityAndUnknownProductAreRefusedWithoutAnAmount() {
        var catalog = shipped();
        assertEquals(new Result.BadQuantity(100), catalog.quote("taxi_ticket", 0));
        assertEquals(new Result.BadQuantity(100), catalog.quote("taxi_ticket", -1));
        assertEquals(new Result.BadQuantity(100), catalog.quote("taxi_ticket", 101), "오타로 큰 금액이 나가지 않는다");
        assertEquals(new Result.UnknownProduct("nope"), catalog.quote("nope", 1));
    }

    @Test
    void hugeOrdersFailLoudlyInsteadOfOverflowing() {
        var catalog = ShopCatalog.of(List.of(single("a", Long.MAX_VALUE / 2)), List.of(), Integer.MAX_VALUE);
        assertThrows(ArithmeticException.class, () -> catalog.quote("a", 3));
    }

    @Test
    void invalidCatalogsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> single("a", 0), "가격 0");
        assertThrows(IllegalArgumentException.class, () -> new Part("x", 0));
        assertThrows(IllegalArgumentException.class,
                () -> ShopCatalog.of(List.of(single("a", 1), single("a", 2)), List.of(), 1), "키 중복");
        assertThrows(IllegalArgumentException.class,
                () -> ShopCatalog.of(List.of(single("a", 1)), List.of(new BundleDef("b", "b", List.of("zzz"))), 1),
                "없는 단품");
        assertThrows(IllegalArgumentException.class,
                () -> ShopCatalog.of(List.of(single("a", 1)), List.of(new BundleDef("a", "a", List.of("a"))), 1),
                "묶음이 단품 이름을 덮어쓴다");
        assertThrows(IllegalArgumentException.class,
                () -> ShopCatalog.of(List.of(single("a", 1)), List.of(new BundleDef("b", "b", List.of())), 1));
        assertThrows(IllegalArgumentException.class, () -> ShopCatalog.of(List.of(single("a", 1)), List.of(), 0));
        assertThrows(IllegalArgumentException.class,
                () -> ShopCatalog.of(List.of(single("a", 1)),
                        List.of(new BundleDef("b", "b", List.of("a")), new BundleDef("c", "c", List.of("b"))), 1),
                "묶음 안의 묶음은 지원하지 않는다");
    }

    @Test
    void itemIdsAndCoverageCheckFindGoodsMissingFromTheOffDutyRemovalList() {
        var catalog = shipped();
        assertEquals(6, catalog.itemIds().size());
        assertEquals(List.of("shktown:taxi_ticket"),
                catalog.missingFrom(Set.of("shktown:travel_ticket", "shktown:uniform_head", "shktown:uniform_chest",
                        "shktown:uniform_legs", "shktown:uniform_feet")));
    }

    @Test
    void onlyAWorkingCityHallOrdererMayOrder() {
        var orderers = Set.of("mayor");
        assertTrue(ShopCatalog.mayOrder("cityhall", true, "mayor", "cityhall", orderers));
        assertFalse(ShopCatalog.mayOrder("cityhall", false, "mayor", "cityhall", orderers), "퇴근한 시청장");
        assertFalse(ShopCatalog.mayOrder("cityhall", true, "clerk", "cityhall", orderers), "주문 권한이 없는 직급");
        assertFalse(ShopCatalog.mayOrder("police", true, "mayor", "cityhall", orderers), "다른 기관의 같은 직급 코드");
        assertFalse(ShopCatalog.mayOrder("cityhall", true, "mayor", "cityhall", Set.of()), "주문자를 비워 두면 아무도 못 한다");
    }

    @Test
    void onlyAnOnDutyActiveStaffMemberOrTheHeadMayUseTheMedicalWarehouse() {
        // 119 창고 (MEDICAL-REQ-013): 출근한 구급대원(AFK 아님)과 청장. AFK 청장은 허용(기관장은 AFK 제한 없음).
        assertTrue(ShopCatalog.mayUse("medical", true, false, false, "medical", true));
        assertFalse(ShopCatalog.mayUse("medical", true, false, true, "medical", true), "AFK 구급대원");
        assertTrue(ShopCatalog.mayUse("medical", true, true, true, "medical", true), "AFK여도 청장");
        assertFalse(ShopCatalog.mayUse("medical", false, true, false, "medical", true), "퇴근한 청장");
        assertFalse(ShopCatalog.mayUse("police", true, true, false, "medical", true), "다른 기관");
    }

    @Test
    void theCityHallWarehouseDoesNotRequireActivity() {
        // 시청 창고는 기존대로 근무 중이면 AFK여도 된다 (동작 보존).
        assertTrue(ShopCatalog.mayUse("cityhall", true, false, true, "cityhall", false));
        assertFalse(ShopCatalog.mayUse("cityhall", false, false, false, "cityhall", false));
    }

    @Test
    void theWarehouseAcceptsOnlyItsRegisteredGoods() {
        var catalog = shipped();
        assertTrue(catalog.sells("shktown:taxi_ticket"));
        assertFalse(catalog.sells("shktown:ems_rope"), "등록되지 않은 물품은 반환을 받지 않는다");
        assertFalse(catalog.sells(""));
        assertFalse(catalog.sells(null));
    }
}
