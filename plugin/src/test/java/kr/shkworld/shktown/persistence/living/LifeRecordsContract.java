package kr.shkworld.shktown.persistence.living;

import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.testsupport.SwitchableDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 생활 도감 기록 계약 (core/life-dex.md): 콘텐츠·플레이어별로 시도·성공·아이템 수를 더하고, 낚시는 기존 표(fishing_*)를
 * 그대로 쓰며, 동시에 더해도 합이 맞고, 트랜잭션이 실패하면 아무것도 남지 않는다.
 */
abstract class LifeRecordsContract {
    SwitchableDataSource db;
    LifeRecords records = new LifeRecords();
    UUID me = UUID.randomUUID();
    UUID other = UUID.randomUUID();

    abstract DataSource newDatabase() throws SQLException;

    @BeforeEach
    void setUpDatabase() throws Exception {
        db = new SwitchableDataSource(newDatabase());
        records.initialize(db);
    }

    @Test
    void noRecordIsZeroAndEmpty() throws Exception {
        try (var c = db.getConnection()) {
            for (var content : DexContent.values()) {
                assertEquals(LifeRecords.Stats.EMPTY, records.stats(c, me, content), content.key());
            }
        }
    }

    @Test
    void triesSuccessesAndItemsAccumulatePerContentAndPlayer() throws Exception {
        try (var c = db.getConnection()) {
            records.attempt(c, me, DexContent.COOKING, false);
            records.attempt(c, me, DexContent.COOKING, true);
            records.attempt(c, me, DexContent.COOKING, true);
            records.caught(c, me, DexContent.COOKING, Map.of("shktown:stew", 2));
            records.caught(c, me, DexContent.COOKING, Map.of("shktown:stew", 1, "shktown:bread", 1));
            records.attempt(c, me, DexContent.MINING, true);
            records.caught(c, me, DexContent.MINING, Map.of("shktown:iron_ore", 4));
            records.attempt(c, other, DexContent.COOKING, true);

            assertEquals(new LifeRecords.Stats(3, 2, Map.of("shktown:stew", 3L, "shktown:bread", 1L)),
                    records.stats(c, me, DexContent.COOKING));
            assertEquals(new LifeRecords.Stats(1, 1, Map.of("shktown:iron_ore", 4L)), records.stats(c, me, DexContent.MINING));
            assertEquals(new LifeRecords.Stats(1, 1, Map.of()), records.stats(c, other, DexContent.COOKING));
            assertEquals(LifeRecords.Stats.EMPTY, records.stats(c, me, DexContent.FARMING));
        }
    }

    @Test
    void zeroNegativeAndEmptyItemsAreSkipped() throws Exception {
        try (var c = db.getConnection()) {
            records.caught(c, me, DexContent.FARMING, Map.of());
            records.caught(c, me, DexContent.FARMING, Map.of("shktown:wheat", 0, "shktown:corn", -3, "shktown:rice", 2));
            assertEquals(new LifeRecords.Stats(0, 0, Map.of("shktown:rice", 2L)), records.stats(c, me, DexContent.FARMING));
        }
    }

    @Test
    void fishingKeepsUsingTheDeployedTablesInBothDirections() throws Exception {
        var legacy = new FishingRecords();
        try (var c = db.getConnection()) {
            // 이미 배포된 낚시 기록 (옛 코드가 쓴 것)이 새 창구로 그대로 읽힌다
            legacy.attempt(c, me, true);
            legacy.caught(c, me, Map.of("shktown:carp", 2));
            assertEquals(new LifeRecords.Stats(1, 1, Map.of("shktown:carp", 2L)), records.stats(c, me, DexContent.FISHING));

            // 새 창구로 쓴 낚시 기록은 옛 표에 들어간다 (migration 없이 두 길이 같은 데이터를 본다)
            records.attempt(c, me, DexContent.FISHING, false);
            records.caught(c, me, DexContent.FISHING, Map.of("shktown:carp", 1));
            assertEquals(new FishingRecords.Stats(2, 1, Map.of("shktown:carp", 3L)), legacy.stats(c, me));

            // 새 표(dex_*)에는 낚시가 들어가지 않는다
            try (var rows = c.createStatement().executeQuery(
                    "SELECT (SELECT COUNT(*) FROM dex_stats) + (SELECT COUNT(*) FROM dex_catches)")) {
                rows.next();
                assertEquals(0, rows.getInt(1));
            }
        }
    }

    @Test
    void initializeTwiceKeepsExistingRecords() throws Exception {
        try (var c = db.getConnection()) {
            records.attempt(c, me, DexContent.WOODCUTTING, true);
            records.attempt(c, me, DexContent.FISHING, true);
        }
        new LifeRecords().initialize(db); // 서버 재시작
        try (var c = db.getConnection()) {
            assertEquals(1, records.stats(c, me, DexContent.WOODCUTTING).attempts());
            assertEquals(1, records.stats(c, me, DexContent.FISHING).attempts());
        }
    }

    @Test
    void concurrentWritersDoNotLoseCounts() throws Exception {
        int threads = 6;
        int each = 20;
        var pool = Executors.newFixedThreadPool(threads);
        try {
            List<Callable<Void>> jobs = new java.util.ArrayList<>();
            for (int t = 0; t < threads; t++) {
                jobs.add(() -> {
                    for (int i = 0; i < each; i++) {
                        JdbcTransaction.run(db, c -> {
                            records.attempt(c, me, DexContent.SKINNING, true);
                            records.caught(c, me, DexContent.SKINNING, Map.of("shktown:beef", 1));
                            return null;
                        });
                    }
                    return null;
                });
            }
            for (var future : pool.invokeAll(jobs)) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }
        try (var c = db.getConnection()) {
            assertEquals(new LifeRecords.Stats(threads * each, threads * each, Map.of("shktown:beef", (long) threads * each)),
                    records.stats(c, me, DexContent.SKINNING));
        }
    }

    @Test
    void failedTransactionLeavesNothingBehind() throws Exception {
        var tooLong = "shktown:" + "x".repeat(200); // item_id VARCHAR(96)을 넘는다
        assertThrows(SQLException.class, () -> JdbcTransaction.run(db, c -> {
            records.attempt(c, me, DexContent.MINING, true);
            records.caught(c, me, DexContent.MINING, Map.of(tooLong, 1));
            return null;
        }));
        try (var c = db.getConnection()) {
            assertEquals(LifeRecords.Stats.EMPTY, records.stats(c, me, DexContent.MINING));
        }
    }
}
