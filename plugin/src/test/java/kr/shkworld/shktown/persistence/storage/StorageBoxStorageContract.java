package kr.shkworld.shktown.persistence.storage;

import kr.shkworld.shktown.core.storage.StoragePrices;
import kr.shkworld.shktown.core.storage.StorageSite;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 개인 창고의 핵심 약속: 열 수는 한 번에 하나씩만 늘고 줄거나 넘치지 않으며, 늦게 끝난 옛 저장이 새 내용을 덮지 않고,
 * 해금 전에는 저장되지 않으며, 장소·플레이어는 서로 섞이지 않는다.
 */
abstract class StorageBoxStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private final StorageBoxStorage storage = new StorageBoxStorage();
    private DataSource db;
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        storage.initialize(db);
    }

    private boolean addRow(UUID player, StorageSite site, int expected) throws Exception {
        try (var c = db.getConnection()) {
            return storage.addRow(c, player, site, expected);
        }
    }

    private boolean save(UUID player, StorageSite site, byte[] contents, long revision) throws Exception {
        try (var c = db.getConnection()) {
            return storage.save(c, player, site, contents, revision);
        }
    }

    private StorageBoxStorage.Box find(UUID player, StorageSite site) throws Exception {
        try (var c = db.getConnection()) {
            return storage.find(c, player, site).orElse(null);
        }
    }

    @Test
    void lockedBoxHasNoRowAndRejectsSave() throws Exception {
        assertNull(find(alice, StorageSite.PLAZA), "해금 전에는 행이 없다");
        assertFalse(save(alice, StorageSite.PLAZA, new byte[] {1}, 1), "해금 전에는 저장되지 않는다");
        assertNull(find(alice, StorageSite.PLAZA), "저장 시도가 행을 만들면 안 된다");
    }

    @Test
    void unlockCreatesOneRowAndOnlyOnce() throws Exception {
        assertTrue(addRow(alice, StorageSite.PLAZA, 0));
        assertFalse(addRow(alice, StorageSite.PLAZA, 0), "이미 해금했으면 다시 해금되지 않는다");

        var box = find(alice, StorageSite.PLAZA);
        assertEquals(1, box.rows());
        assertNull(box.contents());
        assertEquals(0, box.revision());
    }

    @Test
    void rowsGrowOneAtATimeAndStopAtMax() throws Exception {
        for (int rows = 0; rows < StoragePrices.MAX_ROWS; rows++) {
            assertTrue(addRow(alice, StorageSite.MINE, rows), rows + "열에서 한 열 확장");
        }
        assertEquals(StoragePrices.MAX_ROWS, find(alice, StorageSite.MINE).rows());
        assertFalse(addRow(alice, StorageSite.MINE, StoragePrices.MAX_ROWS), "최대 열 수를 넘지 못한다");
        assertEquals(StoragePrices.MAX_ROWS, find(alice, StorageSite.MINE).rows());
    }

    @Test
    void expansionWithStaleRowCountIsRejected() throws Exception {
        assertTrue(addRow(alice, StorageSite.FARM, 0));
        assertTrue(addRow(alice, StorageSite.FARM, 1));

        assertFalse(addRow(alice, StorageSite.FARM, 1), "이미 늘어난 열 수를 기준으로 또 늘리면 안 된다(이중 결제 방지)");
        assertFalse(addRow(alice, StorageSite.FARM, -1));
        assertEquals(2, find(alice, StorageSite.FARM).rows());
    }

    @Test
    void concurrentExpansionsGrantOnlyOneRow() throws Exception {
        assertTrue(addRow(alice, StorageSite.LOGGING, 0));
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var wins = new AtomicInteger();
        var futures = new ArrayList<Future<?>>();
        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                if (addRow(alice, StorageSite.LOGGING, 1)) {
                    wins.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get();
        }
        pool.shutdown();

        assertEquals(1, wins.get(), "같은 열 수에서 동시에 확장해도 한 번만 반영");
        assertEquals(2, find(alice, StorageSite.LOGGING).rows());
    }

    @Test
    void concurrentUnlockCreatesOneRow() throws Exception {
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var wins = new AtomicInteger();
        var futures = new ArrayList<Future<?>>();
        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                if (addRow(alice, StorageSite.FISHING, 0)) {
                    wins.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get();
        }
        pool.shutdown();

        assertEquals(1, wins.get(), "동시 해금도 한 번만");
        assertEquals(1, find(alice, StorageSite.FISHING).rows());
    }

    @Test
    void saveKeepsContentsAndRejectsOlderOrEqualRevision() throws Exception {
        addRow(alice, StorageSite.PLAZA, 0);
        var first = new byte[] {1, 2, 3};
        var second = new byte[] {9, 9};

        assertTrue(save(alice, StorageSite.PLAZA, first, 5));
        assertArrayEquals(first, find(alice, StorageSite.PLAZA).contents());
        assertEquals(5, find(alice, StorageSite.PLAZA).revision());

        assertTrue(save(alice, StorageSite.PLAZA, second, 7));
        assertFalse(save(alice, StorageSite.PLAZA, first, 6), "늦게 끝난 옛 저장이 새 내용을 덮으면 안 된다");
        assertFalse(save(alice, StorageSite.PLAZA, first, 7), "같은 revision의 재저장도 반영하지 않는다");

        var box = find(alice, StorageSite.PLAZA);
        assertArrayEquals(second, box.contents(), "새 내용이 유지된다");
        assertEquals(7, box.revision());
    }

    @Test
    void expansionKeepsSavedContents() throws Exception {
        addRow(alice, StorageSite.SLAUGHTER, 0);
        var contents = new byte[] {4, 5, 6};
        save(alice, StorageSite.SLAUGHTER, contents, 3);

        assertTrue(addRow(alice, StorageSite.SLAUGHTER, 1));

        var box = find(alice, StorageSite.SLAUGHTER);
        assertEquals(2, box.rows());
        assertArrayEquals(contents, box.contents(), "열을 늘려도 넣어 둔 물건은 그대로");
        assertEquals(3, box.revision());
    }

    @Test
    void sitesAndPlayersAreIndependent() throws Exception {
        addRow(alice, StorageSite.PLAZA, 0);
        addRow(alice, StorageSite.MINE, 0);
        addRow(bob, StorageSite.PLAZA, 0);
        save(alice, StorageSite.PLAZA, new byte[] {1}, 1);
        addRow(alice, StorageSite.PLAZA, 1);

        assertNull(find(bob, StorageSite.MINE), "다른 플레이어의 다른 장소는 해금되지 않는다");
        assertNull(find(bob, StorageSite.PLAZA).contents(), "다른 플레이어의 창고 내용이 섞이면 안 된다");
        assertEquals(1, find(bob, StorageSite.PLAZA).rows());
        assertNull(find(alice, StorageSite.MINE).contents());
        assertEquals(1, find(alice, StorageSite.MINE).rows());

        try (var c = db.getConnection()) {
            var rows = storage.rows(c, alice);
            assertEquals(2, rows.size());
            assertEquals(2, rows.get(StorageSite.PLAZA));
            assertEquals(1, rows.get(StorageSite.MINE));
        }
    }
}
