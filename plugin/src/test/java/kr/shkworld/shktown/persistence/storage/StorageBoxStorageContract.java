package kr.shkworld.shktown.persistence.storage;

import kr.shkworld.shktown.core.credit.CreditTypes.Kind;
import kr.shkworld.shktown.core.storage.StoragePrices;
import kr.shkworld.shktown.core.storage.StorageSite;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.service.storage.StorageExpansion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 창고의 약속: 열은 결제한 만큼만 늘고, 이전 저장이 새 내용을 덮지 않으며, 장소·플레이어끼리 섞이지 않는다. */
abstract class StorageBoxStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private final StorageBoxStorage boxes = new StorageBoxStorage();
    private final CreditStorage credits = new CreditStorage();
    private final UUID player = UUID.randomUUID();
    private DataSource db;
    private StorageExpansion expansion;
    private static final StoragePrices PRICES =
            new StoragePrices(BigDecimal.valueOf(30_000), List.of(1_200L, 1_700L, 2_200L, 2_700L, 3_200L));

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        boxes.initialize(db);
        credits.initialize(db);
        expansion = new StorageExpansion(db, credits, boxes);
    }

    private StorageExpansion.Result expand(StorageSite site, int currentRows) throws Exception {
        return expansion.buy(player, site, currentRows, PRICES.creditsForNext(currentRows));
    }

    private boolean addRow(StorageSite site, int expected) throws Exception {
        return JdbcTransaction.run(db, c -> boxes.addRow(c, player, site, expected));
    }

    private int rows(StorageSite site) throws Exception {
        try (var c = db.getConnection()) {
            return boxes.find(c, player, site).map(StorageBoxStorage.Box::rows).orElse(0);
        }
    }

    private long credit() throws Exception {
        try (var c = db.getConnection()) {
            return credits.balance(c, player);
        }
    }

    private void grant(long amount) throws Exception {
        JdbcTransaction.run(db, c -> credits.grant(c, player, amount, Kind.GRANT, null, "test", null, 0));
    }

    @Test
    void unlockIsPerSiteAndOnlyOnce() throws Exception {
        assertTrue(addRow(StorageSite.PLAZA, 0));

        assertFalse(addRow(StorageSite.PLAZA, 0));
        assertEquals(1, rows(StorageSite.PLAZA));
        assertEquals(0, rows(StorageSite.MINE));
    }

    @Test
    void olderSaveNeverOverwritesNewerContents() throws Exception {
        addRow(StorageSite.PLAZA, 0);
        try (var c = db.getConnection()) {
            assertTrue(boxes.save(c, player, StorageSite.PLAZA, new byte[]{2}, 2));
            assertFalse(boxes.save(c, player, StorageSite.PLAZA, new byte[]{1}, 1));

            assertArrayEquals(new byte[]{2}, boxes.find(c, player, StorageSite.PLAZA).orElseThrow().contents());
        }
    }

    @Test
    void expansionChargesAndAddsOneRowUpToSix() throws Exception {
        addRow(StorageSite.PLAZA, 0);
        grant(11_000);

        for (int current = 1; current < 6; current++) {
            assertEquals(StorageExpansion.Result.EXPANDED, expand(StorageSite.PLAZA, current));
        }

        assertEquals(6, rows(StorageSite.PLAZA));
        assertEquals(0, credit());
    }

    @Test
    void insufficientCreditChangesNothing() throws Exception {
        addRow(StorageSite.PLAZA, 0);
        grant(1_199);

        assertEquals(StorageExpansion.Result.INSUFFICIENT, expand(StorageSite.PLAZA, 1));

        assertEquals(1, rows(StorageSite.PLAZA));
        assertEquals(1_199, credit());
    }

    @Test
    void staleOrRepeatedExpansionDoesNotCharge() throws Exception {
        addRow(StorageSite.PLAZA, 0);
        grant(10_000);
        expand(StorageSite.PLAZA, 1);

        assertEquals(StorageExpansion.Result.CHANGED, expand(StorageSite.PLAZA, 1));
        // 열 수가 맞지 않는 요청도 차감까지 롤백된다.
        assertEquals(StorageExpansion.Result.CHANGED, expand(StorageSite.PLAZA, 4));

        assertEquals(10_000 - 1_200, credit());
        assertEquals(2, rows(StorageSite.PLAZA));
    }

    @Test
    void lockedBoxHasNoRowAndRejectsSave() throws Exception {
        try (var c = db.getConnection()) {
            assertTrue(boxes.find(c, player, StorageSite.PLAZA).isEmpty(), "해금 전에는 행이 없다");
            assertFalse(boxes.save(c, player, StorageSite.PLAZA, new byte[]{1}, 1), "해금 전에는 저장되지 않는다");
            assertTrue(boxes.find(c, player, StorageSite.PLAZA).isEmpty(), "저장 시도가 행을 만들면 안 된다");
        }
    }

    @Test
    void rowsStopAtMaxAndStaleExpectedIsRejected() throws Exception {
        for (int rows = 0; rows < StoragePrices.MAX_ROWS; rows++) {
            assertTrue(addRow(StorageSite.MINE, rows), rows + "열에서 한 열 확장");
        }

        assertFalse(addRow(StorageSite.MINE, StoragePrices.MAX_ROWS), "최대 열 수를 넘지 못한다");
        assertFalse(addRow(StorageSite.MINE, 3), "이미 늘어난 열 수 기준의 요청은 거절");
        assertFalse(addRow(StorageSite.MINE, -1));
        assertEquals(StoragePrices.MAX_ROWS, rows(StorageSite.MINE));
    }

    @Test
    void sameOrOlderRevisionSaveIsRejectedAndExpansionKeepsContents() throws Exception {
        addRow(StorageSite.SLAUGHTER, 0);
        try (var c = db.getConnection()) {
            assertTrue(boxes.save(c, player, StorageSite.SLAUGHTER, new byte[]{7, 8}, 5));
            assertFalse(boxes.save(c, player, StorageSite.SLAUGHTER, new byte[]{9}, 5), "같은 revision 재저장은 반영하지 않는다");
        }

        assertTrue(addRow(StorageSite.SLAUGHTER, 1));

        try (var c = db.getConnection()) {
            var box = boxes.find(c, player, StorageSite.SLAUGHTER).orElseThrow();
            assertEquals(2, box.rows());
            assertArrayEquals(new byte[]{7, 8}, box.contents(), "열을 늘려도 넣어 둔 물건은 그대로");
            assertEquals(5, box.revision());
        }
    }

    @Test
    void concurrentUnlockAndExpansionApplyOnlyOnce() throws Exception {
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            assertEquals(1, race(pool, () -> addRow(StorageSite.FISHING, 0)), "동시 해금은 한 번만");
            assertEquals(1, race(pool, () -> addRow(StorageSite.FISHING, 1)), "같은 열 수에서 동시 확장은 한 번만");
        } finally {
            pool.shutdown();
        }
        assertEquals(2, rows(StorageSite.FISHING));
    }

    @Test
    void concurrentPaidExpansionChargesOnce() throws Exception {
        addRow(StorageSite.FARM, 0);
        grant(10_000);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            int expanded = race(pool, () -> expand(StorageSite.FARM, 1) == StorageExpansion.Result.EXPANDED);
            assertEquals(1, expanded, "동시 결제 확장은 한 번만 성공");
        } finally {
            pool.shutdown();
        }
        assertEquals(2, rows(StorageSite.FARM));
        assertEquals(10_000 - 1_200, credit(), "크레딧은 한 번만 차감");
    }

    @Test
    void otherPlayersAreIsolated() throws Exception {
        var other = UUID.randomUUID();
        addRow(StorageSite.PLAZA, 0);
        try (var c = db.getConnection()) {
            boxes.save(c, player, StorageSite.PLAZA, new byte[]{1}, 1);
            assertTrue(boxes.find(c, other, StorageSite.PLAZA).isEmpty(), "다른 플레이어는 해금되지 않는다");
            assertEquals(java.util.Map.of(StorageSite.PLAZA, 1), boxes.rows(c, player));
            assertTrue(boxes.rows(c, other).isEmpty());
        }
    }

    private int race(java.util.concurrent.ExecutorService pool, java.util.concurrent.Callable<Boolean> task)
            throws Exception {
        var start = new java.util.concurrent.CountDownLatch(1);
        var wins = new java.util.concurrent.atomic.AtomicInteger();
        var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                if (task.call()) {
                    wins.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get();
        }
        return wins.get();
    }
}
