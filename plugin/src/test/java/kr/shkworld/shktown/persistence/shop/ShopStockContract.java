package kr.shkworld.shktown.persistence.shop;

import kr.shkworld.shktown.core.shop.ShopCatalog.Part;
import kr.shkworld.shktown.core.shop.ShopCatalog.Quote;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.service.shop.ShopPurchases;
import kr.shkworld.shktown.service.shop.ShopPurchases.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 기관 물품 주문 결제와 창고 재고 (시청 CITYHALL-REQ-013·014·019, 119 MEDICAL-REQ-013). 공금 차감과 입고가 한 트랜잭션인지,
 * 같은 주문이 한 번만 반영되는지, 재고가 음수가 되거나 동시에 꺼내도 넘치지 않는지, 반환(재고 증가)이 꺼내기와 동시에 일어나도
 * 수량이 보존되는지, 재기동 뒤에도 재고가 남는지를 H2(MySQL 모드)와 실제 MySQL에서, 시청·119 두 창고 테이블에 같게 확인한다.
 */
abstract class ShopStockContract {
    abstract DataSource newDatabase() throws Exception;

    /** 이 계약이 검증하는 기관의 창고 (시청 또는 119). */
    abstract AgencyStockStorage newStock();

    abstract String account();

    abstract String refPrefix();

    abstract String taxi();

    abstract String uniform();

    private String ACCOUNT;
    private String TAXI;
    private DataSource db;
    private final TreasuryStorage treasury = new TreasuryStorage();
    private AgencyStockStorage stock;
    private ShopPurchases purchases;
    private final UUID orderer = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        ACCOUNT = account();
        TAXI = taxi();
        db = newDatabase();
        stock = newStock();
        purchases = new ShopPurchases(treasury, stock, refPrefix());
        treasury.initialize(db);
        stock.initialize(db);
        try (var c = db.getConnection()) {
            treasury.ensureAccount(c, ACCOUNT, "테스트 국고", 1);
        }
    }

    private static Quote quote(long total, Part... lines) {
        return new Quote("k", 1, List.of(lines), total);
    }

    private ShopPurchases.Purchase buy(UUID orderId, Quote quote) throws Exception {
        try (var c = db.getConnection()) {
            return purchases.purchase(c, ACCOUNT, orderer, orderId, quote, "테스트 주문", 1_000);
        }
    }

    private long balance() throws Exception {
        try (var c = db.getConnection()) {
            return treasury.find(c, ACCOUNT).orElseThrow().balance();
        }
    }

    private long stockOf(String item) throws Exception {
        try (var c = db.getConnection()) {
            return stock.quantity(c, item);
        }
    }

    @Test
    void anOrderPaysFromTheTreasuryStocksTheGoodsAndLeavesAnAuditEntry() throws Exception {
        // 목적: 돈(공금)과 물품(창고)이 함께 움직이고, 장부에 누가 무엇을 샀는지 남는다.
        var result = buy(UUID.randomUUID(), quote(15_000, new Part(TAXI, 3)));

        assertEquals(Status.PURCHASED, result.status());
        assertEquals(-15_000, balance(), "공금은 적자가 되어도 차감한다 (직원 지갑은 쓰지 않는다)");
        assertEquals(-15_000, result.balanceAfter());
        assertEquals(3, stockOf(TAXI));
        try (var c = db.getConnection()) {
            var entry = treasury.recent(c, ACCOUNT, 1).get(0);
            assertEquals(-15_000, entry.delta());
            assertEquals(orderer.toString(), entry.actor(), "주문자가 장부에 남는다");
            assertEquals("테스트 주문", entry.note());
        }
    }

    @Test
    void theSameOrderNumberIsAppliedOnlyOnce() throws Exception {
        // 목적: 재시도·중복 호출로 돈이 두 번 나가거나 물품이 두 번 들어오지 않는다.
        var orderId = UUID.randomUUID();
        assertEquals(Status.PURCHASED, buy(orderId, quote(5_000, new Part(TAXI, 1))).status());
        assertEquals(Status.DUPLICATE, buy(orderId, quote(5_000, new Part(TAXI, 1))).status());

        assertEquals(-5_000, balance());
        assertEquals(1, stockOf(TAXI));
    }

    @Test
    void anUnknownAccountChangesNothing() throws Exception {
        try (var c = db.getConnection()) {
            var result = purchases.purchase(c, "nobody", orderer, UUID.randomUUID(),
                    quote(5_000, new Part(TAXI, 1)), "x", 1);
            assertEquals(Status.NO_ACCOUNT, result.status());
        }
        assertEquals(0, stockOf(TAXI), "공금 계정이 없으면 물품도 들어오지 않는다");
        assertEquals(0, balance());
    }

    @Test
    void ifStockingFailsTheTreasuryChargeIsRolledBack() throws Exception {
        // 목적: 돈만 나가고 물품이 없는 반쪽 결과가 남지 않는다. 너무 긴 아이템 ID로 입고를 실패시킨다.
        var tooLong = "shktown:" + "x".repeat(80);
        assertThrows(Exception.class, () -> buy(UUID.randomUUID(),
                quote(10_000, new Part(TAXI, 1), new Part(tooLong, 1))));

        assertEquals(0, balance(), "차감이 롤백된다");
        assertEquals(0, stockOf(TAXI), "앞서 입고한 줄도 롤백된다");
        try (var c = db.getConnection()) {
            assertTrue(treasury.recent(c, ACCOUNT, 5).isEmpty(), "장부에도 남지 않는다");
        }
    }

    @Test
    void takingMoreThanTheStockIsRefusedAndNeverGoesNegative() throws Exception {
        try (var c = db.getConnection()) {
            stock.add(c, TAXI, 5, 1);
            assertFalse(stock.take(c, TAXI, 6, 2), "재고보다 많이 꺼낼 수 없다");
            assertEquals(5, stock.quantity(c, TAXI));
            assertTrue(stock.take(c, TAXI, 5, 3));
            assertEquals(0, stock.quantity(c, TAXI));
            assertFalse(stock.take(c, TAXI, 1, 4), "비어 있으면 거절");
            assertFalse(stock.take(c, "shktown:never", 1, 4), "한 번도 입고되지 않은 물품");
        }
    }

    @Test
    void invalidQuantitiesAreRejectedBeforeTouchingTheDatabase() throws Exception {
        try (var c = db.getConnection()) {
            assertThrows(IllegalArgumentException.class, () -> stock.add(c, TAXI, 0, 1));
            assertThrows(IllegalArgumentException.class, () -> stock.take(c, TAXI, -1, 1));
        }
    }

    @Test
    void concurrentTakesNeverTakeMoreThanTheStock() throws Exception {
        // 목적: 두 직원이 동시에 꺼내도 합이 재고를 넘지 않는다 (조건부 UPDATE).
        try (var c = db.getConnection()) {
            stock.add(c, TAXI, 10, 1);
        }
        int workers = 8;
        var taken = new AtomicInteger();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(workers);
        try {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < workers; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try (var c = db.getConnection()) {
                        if (stock.take(c, TAXI, 3, 2)) {
                            taken.addAndGet(3);
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(9, taken.get(), "10개에서 3개씩은 3번만 성공한다");
        assertEquals(1, stockOf(TAXI));
    }

    @Test
    void stockSurvivesARestart() throws Exception {
        buy(UUID.randomUUID(), quote(40_000, new Part(uniform(), 2), new Part(TAXI, 2)));

        var restarted = newStock();
        restarted.initialize(db);
        try (var c = db.getConnection()) {
            var all = restarted.all(c);
            assertEquals(2L, all.get(uniform()));
            assertEquals(2L, all.get(TAXI));
        }
    }

    @Test
    void aTakeThenRestoreLeavesTheStockUnchanged() throws Exception {
        // 목적: 꺼냈지만 지급하지 못해 되돌린 경우 재고가 원래대로다.
        try (var c = db.getConnection()) {
            stock.add(c, TAXI, 4, 1);
            boolean taken = JdbcTransaction.run(c, tx -> stock.take(tx, TAXI, 3, 2));
            assertTrue(taken);
            stock.add(c, TAXI, 3, 3);
            assertEquals(4, stock.quantity(c, TAXI));
        }
    }

    @Test
    void aReturnIncreasesTheStockAndASecondTakeSeesIt() throws Exception {
        // 목적: 인벤토리에서 창고로 반환한 물품이 재고에 더해지고 다시 꺼낼 수 있다 (MEDICAL-REQ-013 반환).
        try (var c = db.getConnection()) {
            assertEquals(0, stock.quantity(c, TAXI));
            JdbcTransaction.run(c, tx -> {
                stock.add(tx, TAXI, 2, 1);
                return null;
            });
            assertEquals(2, stock.quantity(c, TAXI));
            assertTrue(stock.take(c, TAXI, 2, 2));
            assertEquals(0, stock.quantity(c, TAXI));
        }
    }

    @Test
    void aFailedReturnTransactionLeavesNoPartialStock() throws Exception {
        // 목적: 반환 중 DB 오류가 나면 재고가 늘지 않는다 (호출자는 뺀 물품을 플레이어에게 돌려준다: 증발 없음, 복제 없음).
        var tooLong = "shktown:" + "x".repeat(80);
        try (var c = db.getConnection()) {
            stock.add(c, TAXI, 3, 1);
            assertThrows(Exception.class, () -> JdbcTransaction.run(c, tx -> {
                stock.add(tx, TAXI, 1, 2);
                stock.add(tx, tooLong, 1, 2);
                return null;
            }));
            assertEquals(3, stock.quantity(c, TAXI), "앞서 더한 1개도 롤백된다");
        }
    }

    @Test
    void concurrentReturnsAndTakesConserveTheQuantity() throws Exception {
        // 목적: 반환과 꺼내기가 동시에 일어나도 (시작 재고 + 반환 합 - 꺼낸 합) = 최종 재고이고 음수가 되지 않는다.
        try (var c = db.getConnection()) {
            stock.add(c, TAXI, 5, 1);
        }
        int workers = 8;
        var returned = new AtomicInteger();
        var taken = new AtomicInteger();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(workers);
        try {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < workers; i++) {
                boolean giver = i % 2 == 0;
                futures.add(pool.submit(() -> {
                    start.await();
                    try (var c = db.getConnection()) {
                        for (int n = 0; n < 5; n++) {
                            if (giver) {
                                stock.add(c, TAXI, 2, 2);
                                returned.addAndGet(2);
                            } else if (stock.take(c, TAXI, 3, 2)) {
                                taken.addAndGet(3);
                            }
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(5 + returned.get() - taken.get(), stockOf(TAXI));
        assertTrue(stockOf(TAXI) >= 0);
    }

    // ---- 닳은 물품 (개발자 결정 ⑨, 2026-12-18) ----

    private static byte[] wornItem(int marker) {
        return new byte[] {7, 7, (byte) marker};
    }

    @Test
    void wornItemsComeBackWithTheirOwnDataOldestFirstAndCountInTheTotal() throws Exception {
        // 목적: 돌려넣은 닳은 물품은 바이트 그대로 보관되고, 먼저 들어온 것부터 나간다. 화면 재고(total)는 새 물품 + 닳은 물품이다.
        // 잡는 버그: 닳은 물품이 수량으로만 더해져 새것으로 나가는 것, 꺼낸 뒤에도 줄이 남아 두 번 나가는 것.
        try (var c = db.getConnection()) {
            stock.add(c, TAXI, 2, 1);
            stock.addWorn(c, TAXI, wornItem(1), 2);
            stock.addWorn(c, TAXI, wornItem(2), 3);
            stock.addWorn(c, uniform(), wornItem(9), 4);
            assertEquals(2, stock.quantity(c, TAXI), "새 물품 수량은 닳은 물품을 세지 않는다");
            assertEquals(4, stock.total(c, TAXI));
            assertEquals(1, stock.totals(c).get(uniform()));

            var first = JdbcTransaction.run(c, tx -> stock.takeWorn(tx, TAXI, 1));
            assertEquals(1, first.size());
            assertArrayEquals(wornItem(1), first.get(0));
            var rest = JdbcTransaction.run(c, tx -> stock.takeWorn(tx, TAXI, 5));
            assertEquals(1, rest.size(), "있는 만큼만 나간다");
            assertArrayEquals(wornItem(2), rest.get(0));
            assertTrue(JdbcTransaction.run(c, tx -> stock.takeWorn(tx, TAXI, 1)).isEmpty());
            assertEquals(2, stock.total(c, TAXI));
            assertEquals(1, stock.total(c, uniform()), "다른 아이템의 닳은 물품은 그대로다");
        }
    }

    @Test
    void quarantinedWornItemsNeitherCountNorBlockTheOriginalItem() throws Exception {
        // 목적: 읽지 못한 닳은 물품은 격리 item_id로 보관되어 원래 품목의 재고·꺼내기에 끼지 않는다 (QA L2 권장 1, 2026-12-18).
        // 잡는 버그: 격리 행이 원래 품목으로 돌아가 꺼낼 때마다 먼저 잡혀 새 물품까지 막는 것, 화면 재고에 섞이는 것.
        try (var c = db.getConnection()) {
            stock.add(c, TAXI, 1, 1);
            stock.addWorn(c, AgencyStockStorage.quarantineId(TAXI), wornItem(5), 2);
            assertEquals(1, stock.total(c, TAXI));
            assertNull(stock.totals(c).get(AgencyStockStorage.quarantineId(TAXI)), "격리 행은 화면 재고에 나오지 않는다");
            assertTrue(JdbcTransaction.run(c, tx -> stock.takeWorn(tx, TAXI, 1)).isEmpty());
        }
        assertTrue(AgencyStockStorage.quarantineId("x".repeat(80)).length() <= 64, "item_id 열 길이를 넘지 않는다");
    }

    @Test
    void aFailedTransactionKeepsWornItemsInStock() throws Exception {
        // 목적: 꺼내기 트랜잭션이 실패하면 지운 닳은 물품 줄도 되살아난다 (지급하지 못한 물품이 사라지지 않는다).
        try (var c = db.getConnection()) {
            stock.addWorn(c, TAXI, wornItem(1), 1);
            assertThrows(Exception.class, () -> JdbcTransaction.run(c, tx -> {
                stock.takeWorn(tx, TAXI, 1);
                stock.take(tx, TAXI, 0, 2); // 수량 오류로 실패
                return null;
            }));
            assertEquals(1, stock.total(c, TAXI));
        }
    }

    @Test
    void lockQuantityReadsTheFreshStock() throws Exception {
        try (var c = db.getConnection()) {
            assertEquals(0L, (long) JdbcTransaction.run(c, tx -> stock.lockQuantity(tx, TAXI)));
            stock.add(c, TAXI, 3, 1);
            assertEquals(3L, (long) JdbcTransaction.run(c, tx -> stock.lockQuantity(tx, TAXI)));
        }
    }

    @Test
    void concurrentWornTakesNeverHandOutTheSameItemTwice() throws Exception {
        // 목적: 여러 직원이 동시에 꺼내도 닳은 물품 한 줄은 한 번만 나간다 (복제 방지). 꺼낸 합 = 넣은 수.
        int items = 12;
        try (var c = db.getConnection()) {
            for (int i = 0; i < items; i++) {
                stock.addWorn(c, TAXI, wornItem(i), i);
            }
        }
        int workers = 6;
        var seen = java.util.concurrent.ConcurrentHashMap.<Integer>newKeySet();
        var duplicates = new AtomicInteger();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(workers);
        try {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int w = 0; w < workers; w++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try (var c = db.getConnection()) {
                        for (int n = 0; n < 10; n++) {
                            try {
                                for (var item : JdbcTransaction.run(c, tx -> stock.takeWorn(tx, TAXI, 1))) {
                                    if (!seen.add((int) item[2])) {
                                        duplicates.incrementAndGet();
                                    }
                                }
                            } catch (java.sql.SQLException lockConflict) {
                                // 잠금 대기 초과·교착으로 롤백된 시도: 지운 줄도 되살아나므로 다시 시도하면 된다
                            }
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(0, duplicates.get());
        assertEquals(items, seen.size(), "6명 x 10회 시도로 12개가 모두 한 번씩 나간다");
        try (var c = db.getConnection()) {
            assertEquals(0, stock.total(c, TAXI));
        }
    }
}
