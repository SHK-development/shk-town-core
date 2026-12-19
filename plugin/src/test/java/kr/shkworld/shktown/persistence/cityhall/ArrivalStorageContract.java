package kr.shkworld.shktown.persistence.cityhall;

import kr.shkworld.shktown.core.cityhall.Arrival;
import kr.shkworld.shktown.core.cityhall.Arrival.AdvanceReason;
import kr.shkworld.shktown.core.cityhall.Arrival.Stage;
import kr.shkworld.shktown.core.cityhall.DutyWatch;
import kr.shkworld.shktown.core.cityhall.WeeklyArrivals;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 전입 상태 저장 (CITYHALL-REQ-003, AC-004). H2(MySQL 모드)와 실제 MySQL에서 같은 동작을 확인한다. */
abstract class ArrivalStorageContract {
    abstract DataSource newDatabase() throws Exception;

    private DataSource db;
    private final ArrivalStorage storage = new ArrivalStorage();
    private final UUID player = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        storage.initialize(db);
    }

    @Test
    void startTimeSurvivesARestart() throws Exception {
        var waiting = Arrival.start(player, 1, 1_000);
        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, waiting, 1_000)));

        var restarted = new ArrivalStorage();
        restarted.initialize(db);
        try (var c = db.getConnection()) {
            assertEquals(Optional.of(waiting), restarted.find(c, player), "재기동 뒤에도 대기와 시작 시각 그대로");
            assertEquals(Optional.empty(), restarted.find(c, UUID.randomUUID()));
        }
    }

    @Test
    void finishingTheTutorialAgainKeepsTheFirstStart() throws Exception {
        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(player, 1, 1_000), 1_000)));

        assertFalse(JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(player, 0, 9_000), 9_000)),
                "튜토리얼 완료가 다시 와도 처음 기록을 유지 (5분을 새로 세지 않는다)");
        try (var c = db.getConnection()) {
            assertEquals(new Arrival(player, Stage.WAITING, 1_000), storage.find(c, player).orElseThrow());
        }
    }

    @Test
    void onlyOneFinishWinsWhenGuideAndAdvanceOverlap() throws Exception {
        var staff = UUID.randomUUID();
        JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(player, 1, 1_000), 1_000));

        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, player, Stage.GUIDED, staff, 2_000)));
        assertFalse(JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, player, Stage.ADVANCED, null, 2_001)),
                "먼저 안내됐으면 심화로 바뀌지 않는다");
        try (var c = db.getConnection()) {
            assertEquals(new Arrival(player, Stage.GUIDED, 1_000), storage.find(c, player).orElseThrow());
        }
    }

    @Test
    void anAdvancedStartCannotBeFinishedAgain() throws Exception {
        JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(player, 0, 1_000), 1_000));

        assertFalse(JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, player, Stage.GUIDED, UUID.randomUUID(), 2_000)));
        assertThrows(IllegalArgumentException.class,
                () -> JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, player, Stage.WAITING, null, 2_000)));
    }

    /** 심화 전달 대기: 심화 기록과 같은 트랜잭션에 남고, 재기동 뒤에도 보이며, 지우면 한 번만 지워진다 (QA 권장 2026-12-17). */
    @Test
    void advancingLeavesADeliveryPendingUntilCleared() throws Exception {
        var guided = UUID.randomUUID();
        var direct = UUID.randomUUID();
        JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(player, 1, 1_000), 1_000));
        JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(guided, 1, 1_000), 1_000));
        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(direct, 0, 1_000), 1_000)));
        try (var c = db.getConnection()) {
            assertFalse(storage.pendingAdvanced(c, player), "대기 중에는 전달할 것이 없다");
            assertTrue(storage.pendingAdvanced(c, direct), "튜토리얼 종료 때 바로 심화");
        }

        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, player, Stage.ADVANCED, null, 2_000)));
        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.finish(c, guided, Stage.GUIDED, UUID.randomUUID(), 2_000)));
        var restarted = new ArrivalStorage();
        restarted.initialize(db);
        try (var c = db.getConnection()) {
            assertTrue(restarted.pendingAdvanced(c, player), "재기동 뒤에도 전달 대기");
            assertFalse(restarted.pendingAdvanced(c, guided), "안내 완료는 전달 대기를 두지 않는다");
        }

        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.clearPending(c, player)));
        assertFalse(JdbcTransaction.<Boolean>run(db, c -> storage.clearPending(c, player)), "두 번째 삭제는 없음");
        try (var c = db.getConnection()) {
            assertFalse(storage.pendingAdvanced(c, player));
            assertTrue(storage.pendingAdvanced(c, direct), "다른 시민의 대기는 그대로");
        }
    }

    /** 전입 표만 지우고 옛 전달 대기가 남아 있어도 다음 심화 기록이 막히지 않는다 (QA 참고①). */
    @Test
    void aLeftoverPendingDoesNotBlockTheNextAdvance() throws Exception {
        JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(player, 0, 1_000), 1_000));
        try (var c = db.getConnection(); var s = c.createStatement()) {
            s.executeUpdate("DELETE FROM cityhall_arrivals");
        }
        assertTrue(JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(player, 0, 5_000), 5_000)));
        try (var c = db.getConnection()) {
            assertEquals(new Arrival(player, Stage.ADVANCED, 5_000), storage.find(c, player).orElseThrow());
            assertTrue(storage.pendingAdvanced(c, player));
        }
    }

    /** 심화 기록이 롤백되면 전달 대기도 남지 않는다 (같은 트랜잭션). */
    @Test
    void aRolledBackAdvanceLeavesNoDeliveryPending() throws Exception {
        JdbcTransaction.<Boolean>run(db, c -> storage.insert(c, Arrival.start(player, 1, 1_000), 1_000));
        assertThrows(java.sql.SQLException.class, () -> JdbcTransaction.<Boolean>run(db, c -> {
            storage.finish(c, player, Stage.ADVANCED, null, 2_000);
            throw new java.sql.SQLException("기록 뒤 장애");
        }));
        try (var c = db.getConnection()) {
            assertEquals(Stage.WAITING, storage.find(c, player).orElseThrow().stage());
            assertFalse(storage.pendingAdvanced(c, player));
        }
    }

    /** 주간 안내 기록: 주 안의 기록만 사유별로 세고, 지연은 대기 시간 경과에만 직원별로 센다 (시청 기획서 2.바). */
    @Test
    void weeklyRecordsCountReasonsAndDelaysWithinTheWeek() throws Exception {
        var a = new DutyWatch.Staff(UUID.randomUUID(), "가");
        var b = new DutyWatch.Staff(UUID.randomUUID(), "나");
        JdbcTransaction.<Boolean>run(db, c -> {
            storage.recordAdvance(c, player, AdvanceReason.TIMEOUT, List.of(a, b), 1_000);
            storage.recordAdvance(c, UUID.randomUUID(), AdvanceReason.TIMEOUT, List.of(new DutyWatch.Staff(a.id(), "가2")), 2_000);
            storage.recordAdvance(c, UUID.randomUUID(), AdvanceReason.NO_STAFF_AT_START, List.of(b), 3_000);
            storage.recordAdvance(c, UUID.randomUUID(), AdvanceReason.TIMEOUT, List.of(b), 10_000); // 다음 주
            return true;
        });
        try (var c = db.getConnection()) {
            var report = storage.weekly(c, new WeeklyArrivals.Week(java.time.LocalDate.of(2026, 12, 14), 1_000, 10_000));
            assertEquals(3, report.total());
            assertEquals(2, report.byReason().get(AdvanceReason.TIMEOUT));
            assertEquals(1, report.byReason().get(AdvanceReason.NO_STAFF_AT_START));
            assertEquals(List.of(new WeeklyArrivals.Delay("가2", 2), new WeeklyArrivals.Delay("나", 1)), report.delays(),
                    "지연은 경과 사유에만, 이름은 마지막 기록, 많은 순");
        }
    }

    /** 심화로 바꾸는 트랜잭션이 롤백되면 주간 기록도 남지 않는다. */
    @Test
    void aRolledBackAdvanceLeavesNoWeeklyRecord() throws Exception {
        assertThrows(java.sql.SQLException.class, () -> JdbcTransaction.<Boolean>run(db, c -> {
            storage.recordAdvance(c, player, AdvanceReason.TIMEOUT, List.of(new DutyWatch.Staff(UUID.randomUUID(), "가")), 1_000);
            throw new java.sql.SQLException("기록 뒤 장애");
        }));
        try (var c = db.getConnection()) {
            var report = storage.weekly(c, new WeeklyArrivals.Week(java.time.LocalDate.of(2026, 12, 14), 0, 10_000));
            assertEquals(0, report.total());
            assertEquals(List.of(), report.delays());
        }
    }
}
