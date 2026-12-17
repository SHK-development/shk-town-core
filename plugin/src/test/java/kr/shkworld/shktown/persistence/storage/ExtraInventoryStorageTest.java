package kr.shkworld.shktown.persistence.storage;

import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 추가 인벤토리: 줄은 최대 6줄까지 영구로 늘고, 내용은 더 새 revision만 저장된다. */
class ExtraInventoryStorageTest {
    private final ExtraInventoryStorage storage = new ExtraInventoryStorage();
    private final UUID player = UUID.randomUUID();
    private JdbcDataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        storage.initialize(db);
        storage.initialize(db);
    }

    private OptionalInt expand(int rows) throws Exception {
        return JdbcTransaction.run(db, c -> storage.expand(c, player, rows));
    }

    @Test
    void rowsGrowUpToSixAndRefuseOverflow() throws Exception {
        try (var c = db.getConnection()) {
            assertEquals(0, storage.rows(c, player), "확장 전에는 0줄");
        }
        assertEquals(OptionalInt.of(4), expand(4));
        assertEquals(OptionalInt.empty(), expand(4), "4줄 뒤 4줄 확장권은 쓸 수 없다 (기획서 예외 가)");
        assertEquals(OptionalInt.of(6), expand(2), "4줄 + 2줄 = 6줄 (기획서 적용 예시)");
        assertEquals(OptionalInt.empty(), expand(1), "6줄이면 더 늘릴 수 없다");
        assertThrows(IllegalArgumentException.class, () -> expand(0));
    }

    @Test
    void newerRevisionWinsAndContentsSurviveExpansion() throws Exception {
        expand(1);
        try (var c = db.getConnection()) {
            assertTrue(storage.save(c, player, new byte[]{1}, 2));
            assertFalse(storage.save(c, player, new byte[]{9}, 1), "늦게 끝난 옛 저장은 덮지 않는다");
        }
        expand(1);
        try (var c = db.getConnection()) {
            var box = storage.contents(c, player).orElseThrow();
            assertArrayEquals(new byte[]{1}, box.contents());
            assertEquals(2, box.revision());
            assertEquals(2, storage.rows(c, player));
        }
    }

    @Test
    void saveWithoutRowDoesNothing() throws Exception {
        try (var c = db.getConnection()) {
            assertFalse(storage.save(c, player, new byte[]{1}, 1), "확장한 적 없으면 저장할 곳이 없다");
            assertTrue(storage.contents(c, player).isEmpty());
        }
    }

    @Test
    void concurrentExpansionsNeverExceedSixRows() throws Exception {
        var pool = Executors.newFixedThreadPool(6);
        try {
            var tasks = new java.util.ArrayList<Callable<OptionalInt>>();
            for (int i = 0; i < 6; i++) {
                tasks.add(() -> expand(4));
            }
            long applied = pool.invokeAll(tasks).stream().filter(future -> {
                try {
                    return future.get().isPresent();
                } catch (Exception e) {
                    return false;
                }
            }).count();
            assertEquals(1, applied, "4줄 확장은 한 번만 성공한다");
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
        try (var c = db.getConnection()) {
            assertEquals(4, storage.rows(c, player));
        }
    }
}
