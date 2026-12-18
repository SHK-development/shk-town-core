package kr.shkworld.shktown.persistence.treasury;

import kr.shkworld.shktown.core.treasury.TreasuryTypes.Kind;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Outcome;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Result;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 국고 장부의 핵심 약속: 적자는 허용하되 갱신이 유실되지 않고, 같은 참조는 한 번만 반영되며, 이체는 반쪽만 반영되지 않고,
 * 동시 요청에서도 장부 합계가 어긋나지 않는다.
 */
abstract class TreasuryStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private static final long NOW = 1_000L;
    private final TreasuryStorage storage = new TreasuryStorage();
    private DataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        storage.initialize(db);
        run(c -> storage.ensureAccount(c, "police", "경찰청", NOW));
    }

    private interface Work<T> {
        T run(java.sql.Connection c) throws Exception;
    }

    private <T> T run(Work<T> work) throws Exception {
        return JdbcTransaction.run(db, c -> {
            try {
                return work.run(c);
            } catch (java.sql.SQLException | RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    private Result deposit(String account, long amount, String ref) throws Exception {
        return run(c -> storage.deposit(c, account, amount, Kind.DEPOSIT, ref, "test", null, NOW));
    }

    private long balance(String account) throws Exception {
        try (var c = db.getConnection()) {
            return storage.find(c, account).orElseThrow().balance();
        }
    }

    @Test
    void stateAccountAlwaysExistsAndStartsEmpty() throws Exception {
        assertEquals(0, balance("treasury"));
    }

    @Test
    void depositAndWithdrawChangeBalanceAndLeaveLedger() throws Exception {
        assertEquals(1_000, deposit("treasury", 1_000, "a").balanceAfter());
        var out = run(c -> storage.withdraw(c, "treasury", 300, Kind.WITHDRAW, "b", "test", "급여", NOW));

        assertEquals(Outcome.APPLIED, out.outcome());
        assertEquals(700, balance("treasury"));
        try (var c = db.getConnection()) {
            var entries = storage.recent(c, "treasury", 10);
            assertEquals(2, entries.size());
            assertEquals(-300, entries.get(0).delta(), "최근 항목이 먼저");
            assertEquals(700, entries.get(0).balanceAfter());
        }
    }

    @Test
    void withdrawBeyondBalanceLeavesDeficit() throws Exception {
        deposit("treasury", 100, "a");

        var out = run(c -> storage.withdraw(c, "treasury", 101, Kind.WITHDRAW, "b", "test", null, NOW));

        assertEquals(Outcome.APPLIED, out.outcome());
        assertEquals(-1, balance("treasury"));
    }

    @Test
    void schemaMigrationDropsOldNonNegativeConstraint() throws Exception {
        try (var c = db.getConnection(); var statement = c.createStatement()) {
            statement.execute("ALTER TABLE treasury_accounts ADD CONSTRAINT chk_treasury_balance CHECK (balance >= 0)");
        }

        // 기동 순서와 같게: 스키마 이전 → 저장소 초기화 (v1이 S14 제약을 없앤다, T-CORE-019)
        kr.shkworld.shktown.persistence.schema.SchemaMigrations.migrate(db,
                kr.shkworld.shktown.persistence.schema.SchemaHistory.MIGRATIONS, NOW);
        storage.initialize(db);

        assertEquals(Outcome.APPLIED,
                run(c -> storage.withdraw(c, "treasury", 1, Kind.WITHDRAW, "w", "test", null, NOW)).outcome());
    }

    @Test
    void sameRefKeyIsAppliedOnlyOncePerAccount() throws Exception {
        assertEquals(Outcome.APPLIED, deposit("treasury", 500, "tx-1").outcome());
        assertEquals(Outcome.DUPLICATE, deposit("treasury", 500, "tx-1").outcome());

        assertEquals(500, balance("treasury"), "같은 거래의 수입이 두 번 들어가면 안 된다");
        assertEquals(Outcome.APPLIED, deposit("police", 500, "tx-1").outcome(), "다른 계정은 같은 참조를 쓸 수 있다");
    }

    @Test
    void unknownAccountIsReportedNotCreated() throws Exception {
        assertEquals(Outcome.NO_ACCOUNT, deposit("ghost", 1, "x").outcome());
        try (var c = db.getConnection()) {
            assertTrue(storage.find(c, "ghost").isEmpty());
        }
    }

    @Test
    void transferMovesMoneyAtomically() throws Exception {
        deposit("treasury", 1_000, "seed");

        var moved = run(c -> storage.transfer(c, "treasury", "police", 400, "t1", "test", "예산 배정", NOW));

        assertEquals(Outcome.APPLIED, moved.outcome());
        assertEquals(600, balance("treasury"));
        assertEquals(400, balance("police"));
    }

    @Test
    void transferToUnknownAccountChangesNothing() throws Exception {
        deposit("treasury", 100, "seed");

        var moved = run(c -> storage.transfer(c, "treasury", "ghost", 50, "t1", "test", null, NOW));

        assertEquals(Outcome.NO_ACCOUNT, moved.outcome());
        assertEquals(100, balance("treasury"));
    }

    @Test
    void repeatedTransferWithSameRefIsIgnored() throws Exception {
        deposit("treasury", 1_000, "seed");
        run(c -> storage.transfer(c, "treasury", "police", 400, "t1", "test", null, NOW));

        var again = run(c -> storage.transfer(c, "treasury", "police", 400, "t1", "test", null, NOW));

        assertEquals(Outcome.DUPLICATE, again.outcome());
        assertEquals(600, balance("treasury"));
        assertEquals(400, balance("police"));
    }

    @Test
    void failedWorkRollsBackLedgerWithTheRestOfTheTransaction() throws Exception {
        assertThrows(IllegalStateException.class, () -> run(c -> {
            storage.deposit(c, "treasury", 700, Kind.DEPOSIT, "tx-9", "test", null, NOW);
            throw new IllegalStateException("거래 확정 실패");
        }));

        assertEquals(0, balance("treasury"), "Journal 확정이 실패하면 국고 수입도 남지 않는다");
        assertEquals(Outcome.APPLIED, deposit("treasury", 700, "tx-9").outcome(), "롤백됐으므로 같은 참조로 다시 반영할 수 있다");
    }

    @Test
    void changesRequireATransaction() throws Exception {
        try (var c = db.getConnection()) {
            assertTrue(c.getAutoCommit());
            assertThrows(IllegalStateException.class,
                    () -> storage.deposit(c, "treasury", 1, Kind.DEPOSIT, null, "test", null, NOW));
        }
    }

    @Test
    void concurrentDepositsWithSameRefApplyOnce() throws Exception {
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var applied = new AtomicInteger();
        var futures = new ArrayList<java.util.concurrent.Future<?>>();
        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                if (deposit("treasury", 100, "same-tx").applied()) {
                    applied.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get();
        }
        pool.shutdown();

        assertEquals(1, applied.get());
        assertEquals(100, balance("treasury"));
    }

    @Test
    void concurrentWithdrawalsAreAllRecorded() throws Exception {
        deposit("treasury", 500, "seed");
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var applied = new AtomicInteger();
        var futures = new ArrayList<java.util.concurrent.Future<?>>();
        for (int i = 0; i < 8; i++) {
            int n = i;
            futures.add(pool.submit(() -> {
                start.await();
                var out = run(c -> storage.withdraw(c, "treasury", 100, Kind.WITHDRAW, "w" + n, "test", null, NOW));
                if (out.applied()) {
                    applied.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get();
        }
        pool.shutdown();

        assertEquals(8, applied.get());
        assertEquals(-300, balance("treasury"), "동시 지출이 유실 없이 적자로 남는다");
    }

    @Test
    void opposingTransfersDoNotDeadlockAndKeepTotal() throws Exception {
        deposit("treasury", 1_000, "seed");
        deposit("police", 1_000, "seed");
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var futures = new ArrayList<java.util.concurrent.Future<?>>();
        for (int i = 0; i < 8; i++) {
            int n = i;
            futures.add(pool.submit(() -> {
                start.await();
                var from = n % 2 == 0 ? "treasury" : "police";
                var to = n % 2 == 0 ? "police" : "treasury";
                run(c -> storage.transfer(c, from, to, 10, "x" + n, "test", null, NOW));
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get(30, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertEquals(2_000, balance("treasury") + balance("police"), "이체는 합계를 바꾸지 않는다");
    }
}
