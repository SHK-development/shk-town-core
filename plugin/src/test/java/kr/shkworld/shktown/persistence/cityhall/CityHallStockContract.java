package kr.shkworld.shktown.persistence.cityhall;

import kr.shkworld.shktown.core.cityhall.CityHallCatalog.Part;
import kr.shkworld.shktown.core.cityhall.CityHallCatalog.Quote;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.service.cityhall.CityHallPurchases;
import kr.shkworld.shktown.service.cityhall.CityHallPurchases.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 시청 물품 주문 결제와 창고 재고 (CITYHALL-REQ-013·014·019). 공금 차감과 입고가 한 트랜잭션인지, 같은 주문이 한 번만 반영되는지,
 * 재고가 음수가 되거나 동시에 꺼내도 넘치지 않는지, 재기동 뒤에도 재고가 남는지를 H2(MySQL 모드)와 실제 MySQL에서 같게 확인한다.
 */
abstract class CityHallStockContract {
    abstract DataSource newDatabase() throws Exception;

    private static final String ACCOUNT = "cityhall";
    private static final String TAXI = "shktown:cityhall_taxi_ticket";
    private DataSource db;
    private final TreasuryStorage treasury = new TreasuryStorage();
    private final CityHallStockStorage stock = new CityHallStockStorage();
    private final CityHallPurchases purchases = new CityHallPurchases(treasury, stock);
    private final UUID orderer = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        treasury.initialize(db);
        stock.initialize(db);
        try (var c = db.getConnection()) {
            treasury.ensureAccount(c, ACCOUNT, "시청 국고", 1);
        }
    }

    private static Quote quote(long total, Part... lines) {
        return new Quote("k", 1, List.of(lines), total);
    }

    private CityHallPurchases.Purchase buy(UUID orderId, Quote quote) throws Exception {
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
        buy(UUID.randomUUID(), quote(40_000, new Part("shktown:cityhall_uniform_head", 2), new Part(TAXI, 2)));

        var restarted = new CityHallStockStorage();
        restarted.initialize(db);
        try (var c = db.getConnection()) {
            var all = restarted.all(c);
            assertEquals(2L, all.get("shktown:cityhall_uniform_head"));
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
}
