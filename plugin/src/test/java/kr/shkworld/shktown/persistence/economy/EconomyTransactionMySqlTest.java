package kr.shkworld.shktown.persistence.economy;

import kr.shkworld.shktown.core.economy.EconomyTypes;

import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository.BeginResult;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 격리된 Docker 컨테이너의 MySQL 8.4에서 실행한다 ({@code .\gradlew.bat mysqlTest}).
 * 운영 config.yml의 jdbc-url은 읽지 않는다. 테스트마다 무작위 이름의 새 데이터베이스를 만든다.
 */
@Tag("mysql")
class EconomyTransactionMySqlTest extends EconomyTransactionContract {
    @Override
    DataSource newDatabase() throws SQLException {
        return MySqlTestDatabase.newDatabase();
    }

    @Override
    boolean losersMayThrow() {
        return false;
    }

    @Test
    void serverIsMySql84WithStrictModeAndEnforcedChecks() throws Exception {
        try (var c = db.getConnection(); var s = c.createStatement()) {
            try (var rows = s.executeQuery("SELECT VERSION(), @@sql_mode, @@default_storage_engine,"
                    + " (SELECT TABLE_COLLATION FROM information_schema.TABLES"
                    + "  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'economy_transactions')")) {
                rows.next();
                assertTrue(rows.getString(1).startsWith("8.4."), rows.getString(1));
                assertTrue(rows.getString(2).contains("STRICT_TRANS_TABLES"), rows.getString(2));
                assertEquals("InnoDB", rows.getString(3));
                assertTrue(rows.getString(4).startsWith("utf8mb4"), rows.getString(4));
            }
            var names = new java.util.TreeSet<String>();
            try (var rows = s.executeQuery("SELECT CONSTRAINT_NAME FROM information_schema.CHECK_CONSTRAINTS"
                    + " WHERE CONSTRAINT_SCHEMA = DATABASE()")) {
                while (rows.next()) {
                    names.add(rows.getString(1));
                }
            }
            assertEquals(new java.util.TreeSet<>(java.util.List.of(
                    "ck_economy_tx_state", "ck_economy_tx_dedupe", "ck_economy_tx_hold", "ck_economy_tx_seq",
                    "ck_economy_tx_money", "ck_economy_event_seq", "ck_economy_event_actor",
                    "ck_economy_event_actor_uuid", "ck_economy_event_outcome", "ck_economy_event_receipt",
                    "ck_economy_event_states")), names, "승인된 CHECK 제약 11개가 모두 생성되고 집행 대상임");
        }
    }

    /** 세션 시간대가 UTC가 아니어도 DATETIME(3)에는 앱이 넘긴 UTC 값이 그대로 저장된다. */
    @Test
    void storedTimeDoesNotDependOnSessionTimeZone() throws Exception {
        var request = promotion(UUID.randomUUID(), 5);
        var result = JdbcTransaction.run(db, c -> {
            try (var s = c.createStatement()) {
                s.execute("SET time_zone = '+09:00'");
            }
            return repository.begin(c, request, playerEvent(request), NOW);
        });
        assertInstanceOf(BeginResult.Started.class, result);
        try (var c = db.getConnection(); var s = c.createStatement();
             var rows = s.executeQuery("SELECT DATE_FORMAT(created_at, '%Y-%m-%d %H:%i:%s.%f')"
                     + " FROM economy_transactions WHERE tx_id = '" + request.txId() + "'")) {
            rows.next();
            assertEquals("2026-12-08 03:00:00.123000", rows.getString(1));
            assertEquals(LocalDateTime.parse("2026-12-08T03:00:00.123"),
                    repository.find(c, request.txId()).orElseThrow().createdAt());
        }
    }

    /** strict 모드에서 길이를 넘는 값은 잘리지 않고 거부된다 (조용한 데이터 손실 없음). */
    @Test
    void oversizedValuesAreRejectedNotTruncated() {
        var request = new EconomyTypes.NewTransaction(UUID.randomUUID(), "LICENSE_PROMOTION", UUID.randomUUID(),
                "x".repeat(65), null, null, "{}");
        assertThrows(SQLException.class,
                () -> JdbcTransaction.run(db, c -> repository.begin(c, request, playerEvent(request), NOW)));
    }
}
