package kr.shkworld.shktown.persistence.cityhall;

import kr.shkworld.shktown.core.cityhall.Arrival;
import kr.shkworld.shktown.core.cityhall.Arrival.Stage;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.SqlSchema;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * QA L2 프로브(2026-12-18)에서 옮긴 계약: 전달 대기 표가 기존 DB에 추가되고 옛 행을 건드리지 않는가,
 * 여러 시민이 같은 순간 심화돼도(근무 공무원이 0명이 된 틱) 모두 기록되는가, 같은 시민의 안내·심화가 겹치면 대기는 심화가 이긴 경우에만 남는가.
 */
abstract class ArrivalPendingConcurrencyContract {
    abstract DataSource newDatabase() throws Exception;

    private static int count(DataSource db, String table) throws SQLException {
        try (var c = db.getConnection(); var s = c.createStatement(); var rows = s.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rows.next();
            return rows.getInt(1);
        }
    }

    @Test
    void existingDatabaseGetsThePendingTableAndKeepsOldRows() throws Exception {
        var db = newDatabase();
        SqlSchema.run(db, List.of("/db/cityhall_arrivals.sql")); // 이전 버전(main ce977c8) 스키마
        var waiting = UUID.randomUUID();
        var oldAdvanced = UUID.randomUUID();
        try (var c = db.getConnection(); var s = c.createStatement()) {
            s.executeUpdate("INSERT INTO cityhall_arrivals (player_uuid, stage, started_at, updated_at, guided_by) VALUES ('"
                    + waiting + "', 'WAITING', 1000, 1000, NULL)");
            s.executeUpdate("INSERT INTO cityhall_arrivals (player_uuid, stage, started_at, updated_at, guided_by) VALUES ('"
                    + oldAdvanced + "', 'ADVANCED', 1000, 2000, NULL)");
        }
        assertThrows(SQLException.class, () -> count(db, "cityhall_arrival_pending"), "이전 스키마에는 전달 대기 표가 없다");
        var storage = new ArrivalStorage();
        storage.initialize(db);
        assertEquals(0, count(db, "cityhall_arrival_pending"));
        assertEquals(2, count(db, "cityhall_arrivals"));
        try (var c = db.getConnection()) {
            assertEquals(new Arrival(waiting, Stage.WAITING, 1_000), storage.find(c, waiting).orElseThrow());
            assertEquals(Stage.ADVANCED, storage.find(c, oldAdvanced).orElseThrow().stage());
            assertFalse(storage.pendingAdvanced(c, oldAdvanced), "변경 전 심화 시민은 보충하지 않는다 (현재 동작)");
        }
        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, waiting, Stage.ADVANCED, null, 3_000)));
        var restarted = new ArrivalStorage();
        restarted.initialize(db); // 다음 기동: IF NOT EXISTS, 대기 유지
        try (var c = db.getConnection()) {
            assertTrue(restarted.pendingAdvanced(c, waiting), "기존 DB에서 심화된 시민의 전달 대기가 재기동 뒤에도 남는다");
        }
        assertEquals(1, count(db, "cityhall_arrival_pending"));
    }

    /** 한 라운드에서 시민 8명이 동시에 심화된다. kinds[i]가 true면 튜토리얼 완료(공무원 0명 → insert가 바로 심화), false면 대기 → 공무원 0명 판정(finish). */
    private List<String> concurrentAdvances(String label, boolean[] kinds) throws Exception {
        var db = newDatabase();
        var storage = new ArrivalStorage();
        storage.initialize(db);
        int threads = kinds.length;
        var pool = Executors.newFixedThreadPool(threads);
        var failures = new ArrayList<String>();
        try {
            for (int round = 0; round < 5; round++) {
                var players = new ArrayList<UUID>();
                for (int i = 0; i < threads; i++) {
                    var p = UUID.randomUUID();
                    players.add(p);
                    if (!kinds[i]) {
                        JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(p, 1, 1_000), 1_000));
                    }
                }
                var start = new CountDownLatch(1);
                var results = new ArrayList<Future<Boolean>>();
                for (int i = 0; i < threads; i++) {
                    var p = players.get(i);
                    boolean tutorial = kinds[i];
                    results.add(pool.submit(() -> {
                        start.await();
                        return tutorial
                                ? JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(p, 0, 2_000), 2_000))
                                : JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, p, Stage.ADVANCED, null, 2_000));
                    }));
                }
                start.countDown();
                for (int i = 0; i < threads; i++) {
                    try {
                        if (!results.get(i).get(60, TimeUnit.SECONDS)) {
                            failures.add(label + " round " + round + " #" + i + ": false");
                        }
                    } catch (ExecutionException e) {
                        failures.add(label + " round " + round + " #" + i + (kinds[i] ? " tutorial: " : " finish: ") + e.getCause());
                    }
                }
                try (var c = db.getConnection()) {
                    for (var p : players) {
                        var found = storage.find(c, p);
                        if (found.isEmpty() || found.get().stage() != Stage.ADVANCED || !storage.pendingAdvanced(c, p)) {
                            failures.add(label + " round " + round + " " + p + ": " + found.map(a -> a.stage().name()).orElse("없음")
                                    + " pending=" + storage.pendingAdvanced(c, p));
                        }
                    }
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return failures;
    }

    /** 근무 공무원이 0명이 되면 check()가 대기 시민 모두를 같은 틱에 finish → 비동기 트랜잭션이 동시에 돈다. 8명 × 5회 = 40건. */
    @Test
    void manyCitizensAdvancingAtOnceAreAllRecorded() throws Exception {
        var failures = concurrentAdvances("finish", new boolean[] {false, false, false, false, false, false, false, false});
        assertEquals(List.of(), failures, "동시 심화(공무원 0명 판정) " + failures.size() + "건 실패");
    }

    /** 공무원이 없을 때 튜토리얼을 동시에 마친 시민들: insert가 바로 심화하고 전달 대기를 남긴다. 8명 × 5회 = 40건. */
    @Test
    void manyCitizensFinishingTheTutorialWithNoStaffAreAllRecorded() throws Exception {
        var failures = concurrentAdvances("tutorial", new boolean[] {true, true, true, true, true, true, true, true});
        assertEquals(List.of(), failures, "동시 튜토리얼 완료 심화 " + failures.size() + "건 실패");
    }

    /** 두 경로가 같은 순간에 섞인다: 4명은 튜토리얼 완료, 4명은 대기 판정. 8명 × 5회 = 40건. */
    @Test
    void tutorialAndStaffZeroAdvancesTogetherAreAllRecorded() throws Exception {
        var failures = concurrentAdvances("mixed", new boolean[] {true, false, true, false, true, false, true, false});
        assertEquals(List.of(), failures, "두 경로 섞인 동시 심화 " + failures.size() + "건 실패");
    }

    @Test
    void guideAndAdvanceRacingLeavePendingOnlyWhenAdvanceWins() throws Exception {
        var db = newDatabase();
        var storage = new ArrivalStorage();
        storage.initialize(db);
        var pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 20; i++) {
                var p = UUID.randomUUID();
                JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(p, 1, 1_000), 1_000));
                var start = new CountDownLatch(1);
                Future<Boolean> advance = pool.submit(() -> {
                    start.await();
                    return JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, p, Stage.ADVANCED, null, 2_000));
                });
                Future<Boolean> guide = pool.submit(() -> {
                    start.await();
                    return JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, p, Stage.GUIDED, UUID.randomUUID(), 2_000));
                });
                start.countDown();
                boolean a = advance.get(60, TimeUnit.SECONDS);
                boolean g = guide.get(60, TimeUnit.SECONDS);
                assertTrue(a ^ g, "하나만 이긴다: advance=" + a + " guide=" + g);
                try (var c = db.getConnection()) {
                    assertEquals(a ? Stage.ADVANCED : Stage.GUIDED, storage.find(c, p).orElseThrow().stage());
                    assertEquals(a, storage.pendingAdvanced(c, p), "전달 대기는 심화가 이겼을 때만");
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
