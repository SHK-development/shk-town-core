package kr.shkworld.shktown.service.credit;

import kr.shkworld.shktown.core.credit.CreditProduct;
import kr.shkworld.shktown.core.credit.CreditTypes;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.gift.GiftStorage;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 크레딧 상점: CD 차감과 지급(선물함·도전권)이 함께 되거나 함께 안 된다. 같은 확인은 한 번만 결제된다. */
class CreditShopTest {
    private final CreditStorage credits = new CreditStorage();
    private final GiftStorage gifts = new GiftStorage();
    private final UUID player = UUID.randomUUID();
    private DataSource db;
    private CreditShop shop;

    /** 기본은 H2. {@link CreditShopMySqlTest}가 실제 MySQL로 같은 시나리오를 돌린다 (QA 권고 2026-12-17). */
    DataSource newDatabase() throws Exception {
        var h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        return h2;
    }

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        credits.initialize(db);
        gifts.initialize(db);
        // 판매 중 상품으로 시험한다 (기본값은 의료보험이 L3 확인 전이라 꺼져 있다).
        shop = new CreditShop(db, credits, gifts, CreditProduct.defaults().stream()
                .map(p -> p.key().equals("life_insurance") ? new CreditProduct(p.key(), p.name(), p.price(),
                        p.itemId(), p.amount(), true) : p)
                .toList());
    }

    private void grant(long amount) throws Exception {
        // CreditStorage.apply는 트랜잭션 안에서만 쓴다 (QA T-QA-033: autocommit 연결이면 가드에 걸려 단언까지 가지 못했다)
        kr.shkworld.shktown.persistence.JdbcTransaction.run(db, c -> credits.grant(c, player, amount,
                CreditTypes.Kind.GRANT, "test:" + UUID.randomUUID(), "test", "", 0));
    }

    private CreditProduct product(String key) {
        return shop.product(key).orElseThrow();
    }

    @Test
    void itemProductSpendsCreditsAndSendsOneTargetedGift() throws Exception {
        grant(2_000);

        var outcome = shop.buy(player, product("life_insurance"), "a1", 10);

        assertEquals(new CreditShop.Outcome(CreditShop.Result.PURCHASED, 1_700), outcome);
        try (var c = db.getConnection()) {
            var list = gifts.claimable(c, player, 20, 0);
            assertEquals(1, list.size());
            assertEquals("shktown:service_life_insurance", list.getFirst().itemId());
            assertEquals(10, list.getFirst().amount());
            assertEquals(player.toString(), list.getFirst().targetUuid());
            assertEquals(1, credits.recent(c, player, 10).stream()
                    .filter(e -> e.kind() == CreditTypes.Kind.SPEND && e.delta() == -300).count(), "장부에 한 줄");
        }
    }

    @Test
    void slaughterExtraTicketIsAnItemGiftInTheSameTransaction() throws Exception {
        // SLTITEM-AC-006: 도전권 상품도 CD 차감과 선물함 아이템 한 건이 함께 처리된다
        grant(1_000);

        var outcome = shop.buy(player, product("slaughter_pass_5"), "b1", 10);

        assertEquals(new CreditShop.Outcome(CreditShop.Result.PURCHASED, 500), outcome);
        try (var c = db.getConnection()) {
            var list = gifts.claimable(c, player, 20, 0);
            assertEquals(1, list.size());
            assertEquals("shktown:slaughter_ticket_extra", list.getFirst().itemId());
            assertEquals(5, list.getFirst().amount());
            assertEquals(player.toString(), list.getFirst().targetUuid());
        }
    }

    @Test
    void giftFailureRollsTheChargeBack() throws Exception {
        // SLTITEM-AC-006: 선물함 기록이 실패하면 CD도 빠지지 않는다 (같은 트랜잭션)
        grant(1_000);
        try (var c = db.getConnection(); var statement = c.createStatement()) {
            statement.execute("DROP TABLE gift_claims");
            statement.execute("DROP TABLE gift_boxes");
        }

        assertThrows(java.sql.SQLException.class, () -> shop.buy(player, product("slaughter_pass_10"), "f1", 10));

        assertEquals(1_000, shop.balance(player), "차감이 롤백된다");
    }

    @Test
    void insufficientCreditsGiveNothing() throws Exception {
        grant(499);

        var outcome = shop.buy(player, product("slaughter_pass_5"), "c1", 10);

        assertEquals(CreditShop.Result.INSUFFICIENT, outcome.result());
        assertEquals(499, outcome.balance());
        try (var c = db.getConnection()) {
            assertTrue(gifts.claimable(c, player, 20, 0).isEmpty());
        }
    }

    @Test
    void sameConfirmationIsChargedAndDeliveredOnce() throws Exception {
        grant(1_000);

        var first = shop.buy(player, product("life_insurance"), "d1", 10);
        var again = shop.buy(player, product("life_insurance"), "d1", 11);

        assertEquals(CreditShop.Result.PURCHASED, first.result());
        assertEquals(CreditShop.Result.DUPLICATE, again.result());
        assertEquals(700, shop.balance(player));
        try (var c = db.getConnection()) {
            assertEquals(1, gifts.claimable(c, player, 20, 0).size());
        }
    }

    /** PM 2026-12-17: 추가 인벤토리 전에는 확장권을 팔지 않는다. CD도 빠지지 않는다. */
    @Test
    void productNotOnSaleIsRefusedWithoutCharge() throws Exception {
        grant(5_000);

        // 기본값에서 의료보험은 판매 전이다 (확장권은 2026-12-18 판매로 바뀌었다).
        var defaultsShop = new CreditShop(db, credits, gifts, CreditProduct.defaults());
        var notOnSale = defaultsShop.product("life_insurance").orElseThrow();
        assertFalse(notOnSale.onSale());
        var outcome = defaultsShop.buy(player, notOnSale, "e1", 10);

        assertEquals(CreditShop.Result.NOT_ON_SALE, outcome.result());
        assertEquals(5_000, shop.balance(player));
        try (var c = db.getConnection()) {
            assertTrue(gifts.claimable(c, player, 20, 0).isEmpty());
        }
    }

    @Test
    void productsAreFoundByKeyOrDisplayName() {
        assertEquals("inventory_expand_2", shop.product("인벤토리2줄확장권").orElseThrow().key());
        assertEquals("life_insurance", shop.product("LIFE_INSURANCE").orElseThrow().key());
        assertTrue(shop.product("없는상품").isEmpty());
    }

    @Test
    void productValidation() {
        assertThrows(IllegalArgumentException.class,
                () -> new CreditProduct("bad key", "x", 1, "shktown:a", 1, true));
        assertThrows(IllegalArgumentException.class,
                () -> new CreditProduct("x", "x", 1, "shktown:a", 65, true), "선물함 한 건 최대 64");
        assertThrows(IllegalArgumentException.class, () -> new CreditShop(db, credits, gifts,
                java.util.List.of(CreditProduct.defaults().getFirst(), CreditProduct.defaults().getFirst())));
    }
}
