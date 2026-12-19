package kr.shkworld.shktown.persistence.audit;

import kr.shkworld.shktown.core.audit.AdminAction;
import kr.shkworld.shktown.core.audit.AdminAction.Actor;
import kr.shkworld.shktown.core.audit.AdminAction.ActorType;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 관리 행위 기록 저장 (operations.md 8.2, POL-101). */
class AdminActionStorageH2Test {
    private final AdminActionStorage storage = new AdminActionStorage();
    private final UUID admin = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();
    private JdbcDataSource db;

    @BeforeEach
    void database() throws Exception {
        db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        storage.initialize(db);
    }

    @Test
    void everyFieldRoundTripsAndTheNewestComesFirst() throws SQLException {
        var first = action("credit.give", "1500 크레딧 지급", "0", "1500", "후원 지급", 1000);
        var second = action("credit.take", "500 크레딧 회수", "1500", "1000", "오지급 회수", 2000);
        JdbcTransaction.run(db, c -> {
            storage.record(c, first);
            return storage.record(c, second);
        });
        try (var c = db.getConnection()) {
            var rows = storage.recentForTarget(c, target, 10);
            assertEquals(2, rows.size());
            assertEquals(second, rows.get(0));
            assertEquals(first, rows.get(1));
            assertEquals(1, storage.recentForTarget(c, target, 1).size());
            assertTrue(storage.recentForTarget(c, UUID.randomUUID(), 10).isEmpty());
        }
    }

    @Test
    void consoleActorsAndOptionalValuesAreStoredAsNull() throws SQLException {
        var console = new AdminAction(Actor.console(), AdminAction.COMMAND, "stop.start", target, null,
                "안전 종료 준비 시작", null, null, "정기 재시작", 3000);
        JdbcTransaction.run(db, c -> storage.record(c, console));
        try (var c = db.getConnection()) {
            var row = storage.recentForTarget(c, target, 1).get(0);
            assertEquals(ActorType.CONSOLE, row.actor().type());
            assertNull(row.actor().id());
            assertNull(row.target());
            assertNull(row.before());
            assertNull(row.after());
        }
    }

    @Test
    void aFailedChangeLeavesNoRecord() throws SQLException {
        // 목적: 같은 트랜잭션에서 기록한 뒤 변경이 실패하면 기록도 남지 않는다 (기록만 있고 변경은 없는 상태 방지).
        assertThrows(SQLException.class, () -> JdbcTransaction.run(db, c -> {
            storage.record(c, action("bank.reward", "보상", "0", "100", "이벤트 보상", 1));
            throw new SQLException("변경 실패");
        }));
        try (var c = db.getConnection()) {
            assertTrue(storage.recentForTarget(c, target, 10).isEmpty());
        }
    }

    @Test
    void longValuesAreCutToTheColumnWithoutSplittingSurrogatePairs() throws SQLException {
        var detail = "가".repeat(AdminActionStorage.DETAIL_LENGTH + 5);
        var value = "😀".repeat(AdminActionStorage.VALUE_LENGTH + 1);
        JdbcTransaction.run(db, c -> storage.record(c, action("vitals.set", detail, value, "1", "오류 복구", 1)));
        try (var c = db.getConnection()) {
            var row = storage.recentForTarget(c, target, 1).get(0);
            assertEquals("가".repeat(AdminActionStorage.DETAIL_LENGTH - 1) + "…", row.detail());
            assertTrue(row.before().length() <= AdminActionStorage.VALUE_LENGTH, "열 길이 이하");
            assertTrue(row.before().endsWith("😀…"), "이모지를 반으로 자르지 않음");
        }
    }

    private AdminAction action(String key, String detail, String before, String after, String reason, long at) {
        return new AdminAction(new Actor(ActorType.PLAYER, admin, "Admin"), AdminAction.COMMAND, key, target,
                "Target", detail, before, after, reason, at);
    }
}
