package kr.shkworld.shktown.persistence.credit;

import kr.shkworld.shktown.core.credit.CreditTypes.Kind;
import kr.shkworld.shktown.core.credit.CreditTypes.Outcome;
import kr.shkworld.shktown.core.credit.CreditTypes.Result;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 크레딧 지갑의 약속: 잔액은 음수가 되지 않고, 같은 참조는 한 번만 반영되며, 동시 사용에도 초과 차감이 없다. */
abstract class CreditStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private static final long NOW = 1_000L;
    private final CreditStorage storage = new CreditStorage();
    private final UUID player = UUID.randomUUID();
    private DataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        storage.initialize(db);
    }

    private Result grant(long amount, String ref) throws Exception {
        return JdbcTransaction.run(db, c -> storage.grant(c, player, amount, Kind.GRANT, ref, "test", null, NOW));
    }

    private Result spend(long amount, String ref) throws Exception {
        return JdbcTransaction.run(db, c -> storage.spend(c, player, amount, Kind.SPEND, ref, "test", null, NOW));
    }

    private long balance() throws Exception {
        try (var c = db.getConnection()) {
            return storage.balance(c, player);
        }
    }

    @Test
    void unknownPlayerHasZeroBalance() throws Exception {
        assertEquals(0, balance());
    }

    @Test
    void grantAndSpendChangeBalanceAndLeaveLedger() throws Exception {
        grant(1_200, "g");

        assertEquals(500, spend(700, "s").balance());

        assertEquals(500, balance());
        try (var c = db.getConnection()) {
            var entries = storage.recent(c, player, 10);
            assertEquals(2, entries.size());
            assertEquals(-700, entries.get(0).delta(), "최근 항목이 먼저");
        }
    }

    @Test
    void spendBeyondBalanceChangesNothing() throws Exception {
        grant(100, null);

        var result = spend(101, "s");

        assertEquals(Outcome.INSUFFICIENT, result.outcome());
        assertEquals(100, balance());
    }

    @Test
    void sameReferenceIsAppliedOnce() throws Exception {
        grant(100, "g");

        assertEquals(Outcome.DUPLICATE, grant(100, "g").outcome());
        assertEquals(100, balance());
    }

    @Test
    void concurrentSpendsNeverOverdraw() throws Exception {
        grant(300, null);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(8);
        try {
            var tasks = new ArrayList<java.util.concurrent.Future<Result>>();
            for (int i = 0; i < 8; i++) {
                tasks.add(pool.submit(() -> {
                    start.await();
                    return spend(100, null);
                }));
            }
            start.countDown();
            int applied = 0;
            for (var task : tasks) {
                if (task.get(30, TimeUnit.SECONDS).applied()) {
                    applied++;
                }
            }
            assertEquals(3, applied);
            assertEquals(0, balance());
        } finally {
            pool.shutdownNow();
        }
    }
}
