package kr.shkworld.shktown.persistence.economy;

import kr.shkworld.shktown.core.economy.EconomyTypes.ActorType;
import kr.shkworld.shktown.core.economy.EconomyTypes.Change;
import kr.shkworld.shktown.core.economy.EconomyTypes.Event;
import kr.shkworld.shktown.core.economy.EconomyTypes.EventRow;
import kr.shkworld.shktown.core.economy.EconomyTypes.Issue;
import kr.shkworld.shktown.core.economy.EconomyTypes.IssueKind;
import kr.shkworld.shktown.core.economy.EconomyTypes.NewTransaction;
import kr.shkworld.shktown.core.economy.EconomyTypes.Outcome;
import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionRow;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.persistence.JdbcTransaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 거래 행(Journal)과 이벤트 행(Audit)의 저장소 (economy.md 7.5, 7.7).
 *
 * <p>책임 경계: 이 클래스는 <b>commit/rollback을 하지 않는다.</b> 쓰기 메서드는 호출자가 연 트랜잭션
 * ({@code autoCommit=false}, 보통 {@link JdbcTransaction#run})에서만 호출할 수 있고, 실패는 예외로 알린다.
 * 예외가 나면 트랜잭션 소유자가 전체를 롤백한다.
 *
 * <p>이벤트 테이블에는 INSERT와 SELECT만 있다. UPDATE/DELETE 경로를 두지 않는다 (규칙 3).
 */
public final class EconomyTransactionRepository {
    public sealed interface BeginResult {
        /** 거래 행(last_seq=1)과 INTENT 이벤트(seq=1)가 기록됐다. 외부 작업을 시작해도 된다. */
        record Started(UUID txId) implements BeginResult {}

        /**
         * 같은 업무의 미완료 거래가 이미 있다. 아무것도 기록하지 않았다. <b>외부 작업(출금)을 시작하면 안 된다.</b>
         * existing은 경합 중 그 거래가 막 종료됐다면 비어 있을 수 있다.
         */
        record Duplicate(Optional<UUID> existing) implements BeginResult {}
    }

    private static final String INSERT_TRANSACTION = """
            INSERT INTO economy_transactions
                (tx_id, tx_type, player_uuid, scope_key, currency, amount, params,
                 state, hold_reason, dedupe_key, last_seq, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'INTENT', NULL, ?, 1, ?, ?)
            """;

    private static final String INSERT_EVENT = """
            INSERT INTO economy_transaction_events
                (tx_id, seq, event_type, from_state, to_state, actor_type, actor_uuid, outcome,
                 receipt_state, balance_before, balance_after, note, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    // 세 UPDATE 모두 "INTENT이고 내가 본 last_seq 그대로일 때만" 갱신한다 (조건부 갱신, 낙관적 동시성).
    private static final String WHERE_EXPECTED = " WHERE tx_id = ? AND state = 'INTENT' AND last_seq = ?";
    private static final String UPDATE_APPEND =
            "UPDATE economy_transactions SET last_seq = last_seq + 1, updated_at = ?" + WHERE_EXPECTED;
    private static final String UPDATE_HOLD =
            "UPDATE economy_transactions SET hold_reason = ?, last_seq = last_seq + 1, updated_at = ?" + WHERE_EXPECTED;
    private static final String UPDATE_CLOSE =
            "UPDATE economy_transactions SET state = ?, hold_reason = NULL, dedupe_key = NULL,"
                    + " last_seq = last_seq + 1, updated_at = ?" + WHERE_EXPECTED;

    private static final String SELECT_TRANSACTION = """
            SELECT tx_id, tx_type, player_uuid, scope_key, currency, amount, params, state, hold_reason,
                   dedupe_key, last_seq, created_at, updated_at
            FROM economy_transactions
            """;

    /**
     * T1: 미완료 거래가 없을 때만 INTENT 거래를 시작한다.
     *
     * <p>중복 판정은 사전 SELECT가 아니라 {@code dedupe_key} UNIQUE 제약으로 한다. SELECT 후 INSERT는 두 요청이
     * 동시에 "없음"을 보고 둘 다 INSERT할 수 있지만, UNIQUE는 DB가 한 쪽만 통과시킨다.
     * 종료된 거래는 dedupe_key가 NULL이라 충돌하지 않는다 (= 미완료 거래 기준 중복 방지).
     */
    public BeginResult begin(Connection connection, NewTransaction request, Event intent, Instant now)
            throws SQLException {
        requireTransaction(connection);
        var at = utc(now);
        try (var statement = connection.prepareStatement(INSERT_TRANSACTION)) {
            statement.setString(1, request.txId().toString());
            statement.setString(2, request.txType());
            statement.setString(3, request.playerId().toString());
            statement.setString(4, request.scopeKey());
            statement.setString(5, request.currency());
            statement.setBigDecimal(6, request.amount());
            statement.setString(7, request.params());
            statement.setString(8, request.dedupeKey());
            statement.setObject(9, at);
            statement.setObject(10, at);
            statement.executeUpdate();
        } catch (SQLException e) {
            if (!isIntegrityViolation(e)) {
                throw e;
            }
            // 실패한 INSERT 문장만 취소되고 트랜잭션은 계속 쓸 수 있다 (MySQL InnoDB, H2 공통).
            if (find(connection, request.txId()).isPresent()) {
                throw new IllegalStateException("이미 사용된 거래 ID입니다 (영수증 reference 재사용): " + request.txId(), e);
            }
            boolean dedupe = mentions(e, "uq_economy_tx_dedupe");
            Optional<UUID> existing;
            try {
                existing = findActiveByDedupeKey(connection, request.dedupeKey());
            } catch (SQLException lookup) {
                // 같은 키로 동시에 여러 요청이 오면 중복 키 오류가 건 공유 잠금과 FOR UPDATE가 서로 기다려 MySQL이 교착으로
                // 끝낸다 (QA T-QA-033, 동시 송금 확정). 중복이라는 사실은 이미 확인했으므로 "중복(상대 거래 모름)"으로 돌려준다.
                // MySQL은 교착 때 트랜잭션 전체를 되돌린다: 호출자는 Duplicate를 받으면 같은 트랜잭션에서 더 쓰지 않는다
                // (현재 호출자 모두 바로 돌아가거나 예외로 되돌린다).
                if (dedupe && isLockConflict(lookup)) {
                    return new BeginResult.Duplicate(Optional.empty());
                }
                throw lookup;
            }
            if (existing.isEmpty() && !dedupe) {
                throw e; // 중복이 아닌 다른 무결성 위반은 숨기지 않는다.
            }
            return new BeginResult.Duplicate(existing);
        }
        insertEvent(connection, request.txId(), 1, null, TransactionState.INTENT, intent, at);
        return new BeginResult.Started(request.txId());
    }

    /**
     * 기대한 상태(INTENT)와 순번(expectedSeq)이 그대로일 때만 전이하고, 같은 트랜잭션에서 이벤트
     * (seq = expectedSeq + 1)를 추가한다.
     *
     * @return 갱신이 1행이면 true. 0행이면(이미 종료됨, 다른 처리가 먼저 순번을 올림, 거래 없음) 아무것도
     *         쓰지 않고 false.
     * @throws SQLException 이벤트 INSERT 등이 실패하면. 이미 실행된 UPDATE는 트랜잭션 소유자가 롤백한다.
     */
    public boolean transition(Connection connection, UUID txId, int expectedSeq, Change change, Event event,
                              Instant now) throws SQLException {
        requireTransaction(connection);
        var at = utc(now);
        int updated;
        TransactionState toState;
        PreparedStatement statement = null;
        try {
            switch (change) {
                case Change.Append ignored -> {
                    statement = connection.prepareStatement(UPDATE_APPEND);
                    statement.setObject(1, at);
                    statement.setString(2, txId.toString());
                    statement.setInt(3, expectedSeq);
                    toState = null;
                }
                case Change.Hold hold -> {
                    statement = connection.prepareStatement(UPDATE_HOLD);
                    statement.setString(1, hold.reason());
                    statement.setObject(2, at);
                    statement.setString(3, txId.toString());
                    statement.setInt(4, expectedSeq);
                    toState = null;
                }
                case Change.Close close -> {
                    statement = connection.prepareStatement(UPDATE_CLOSE);
                    statement.setString(1, close.to().name());
                    statement.setObject(2, at);
                    statement.setString(3, txId.toString());
                    statement.setInt(4, expectedSeq);
                    toState = close.to();
                }
            }
            updated = statement.executeUpdate();
        } finally {
            if (statement != null) {
                statement.close();
            }
        }
        if (updated == 0) {
            return false;
        }
        if (updated != 1) {
            throw new IllegalStateException("거래 하나에 " + updated + "행이 갱신되었습니다: " + txId);
        }
        var fromState = toState == null ? null : TransactionState.INTENT;
        insertEvent(connection, txId, expectedSeq + 1, fromState, toState, event, at);
        return true;
    }

    public Optional<TransactionRow> find(Connection connection, UUID txId) throws SQLException {
        try (var statement = connection.prepareStatement(SELECT_TRANSACTION + " WHERE tx_id = ?")) {
            statement.setString(1, txId.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(transaction(rows)) : Optional.empty();
            }
        }
    }

    public List<EventRow> events(Connection connection, UUID txId) throws SQLException {
        String sql = """
                SELECT tx_id, seq, event_type, from_state, to_state, actor_type, actor_uuid, outcome,
                       receipt_state, balance_before, balance_after, note, created_at
                FROM economy_transaction_events
                WHERE tx_id = ?
                ORDER BY seq
                """;
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, txId.toString());
            try (var rows = statement.executeQuery()) {
                var result = new ArrayList<EventRow>();
                while (rows.next()) {
                    result.add(new EventRow(
                            UUID.fromString(rows.getString("tx_id")),
                            rows.getInt("seq"),
                            rows.getString("event_type"),
                            state(rows.getString("from_state")),
                            state(rows.getString("to_state")),
                            ActorType.valueOf(rows.getString("actor_type")),
                            uuid(rows.getString("actor_uuid")),
                            Outcome.valueOf(rows.getString("outcome")),
                            receipt(rows.getString("receipt_state")),
                            rows.getBigDecimal("balance_before"),
                            rows.getBigDecimal("balance_after"),
                            rows.getString("note"),
                            rows.getObject("created_at", LocalDateTime.class)
                    ));
                }
                return result;
            }
        }
    }

    /** 관리자 대상 미완료 거래: 보류 중이거나 staleBefore 이전부터 갱신되지 않은 INTENT. */
    public List<TransactionRow> findPending(Connection connection, Instant staleBefore, int limit)
            throws SQLException {
        String sql = SELECT_TRANSACTION + """
                 WHERE state = 'INTENT' AND (hold_reason IS NOT NULL OR updated_at < ?)
                ORDER BY updated_at
                LIMIT ?
                """;
        try (var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, utc(staleBefore));
            statement.setInt(2, limit);
            try (var rows = statement.executeQuery()) {
                var result = new ArrayList<TransactionRow>();
                while (rows.next()) {
                    result.add(transaction(rows));
                }
                return result;
            }
        }
    }

    /** 유형별 미종료(INTENT) 거래 중 createdBefore 이전에 만든 것, 오래된 순 (보류 포함, 기동 복구용). */
    public List<TransactionRow> findOpen(Connection connection, String txType, Instant createdBefore, int limit)
            throws SQLException {
        String sql = SELECT_TRANSACTION + """
                 WHERE state = 'INTENT' AND tx_type = ? AND created_at < ?
                ORDER BY created_at
                LIMIT ?
                """;
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, txType);
            statement.setObject(2, utc(createdBefore));
            statement.setInt(3, limit);
            try (var rows = statement.executeQuery()) {
                var result = new ArrayList<TransactionRow>();
                while (rows.next()) {
                    result.add(transaction(rows));
                }
                return result;
            }
        }
    }

    /** 자동 점검(T5) 후보: 보류 아님, staleBefore 이전부터 갱신 없음, 영수증 흐름(통화 있음)인 INTENT. */
    public List<TransactionRow> findStale(Connection connection, Instant staleBefore, int limit) throws SQLException {
        String sql = SELECT_TRANSACTION + """
                 WHERE state = 'INTENT' AND hold_reason IS NULL AND currency IS NOT NULL AND updated_at < ?
                ORDER BY updated_at
                LIMIT ?
                """;
        try (var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, utc(staleBefore));
            statement.setInt(2, limit);
            try (var rows = statement.executeQuery()) {
                var result = new ArrayList<TransactionRow>();
                while (rows.next()) {
                    result.add(transaction(rows));
                }
                return result;
            }
        }
    }

    /** {@link #findPending}와 같은 조건의 건수 (운영진 접속 알림용). */
    public int countPending(Connection connection, Instant staleBefore) throws SQLException {
        String sql = "SELECT COUNT(*) FROM economy_transactions"
                + " WHERE state = 'INTENT' AND (hold_reason IS NOT NULL OR updated_at < ?)";
        try (var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, utc(staleBefore));
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    /**
     * 점검 질의 (7.5 규칙 7). 결과를 보고만 하고 고치지 않는다.
     * 알파 규모를 전제로 전체 테이블을 훑는다.
     */
    public List<Issue> checkConsistency(Connection connection, Instant staleBefore) throws SQLException {
        var issues = new ArrayList<Issue>();
        // (b) 순번 연속: seq는 1 이상이고 (tx_id, seq)가 유일하므로, 개수 = 최댓값 = last_seq 이면 빈 곳이 없다.
        String gaps = """
                SELECT t.tx_id, t.last_seq, COUNT(e.seq) AS event_count, MAX(e.seq) AS max_seq
                FROM economy_transactions t
                LEFT JOIN economy_transaction_events e ON e.tx_id = t.tx_id
                GROUP BY t.tx_id, t.last_seq
                HAVING COUNT(e.seq) <> t.last_seq OR MAX(e.seq) IS NULL OR MAX(e.seq) <> t.last_seq
                """;
        try (var statement = connection.prepareStatement(gaps); var rows = statement.executeQuery()) {
            while (rows.next()) {
                issues.add(new Issue(UUID.fromString(rows.getString("tx_id")), IssueKind.SEQUENCE_GAP,
                        "last_seq=" + rows.getInt("last_seq") + ", events=" + rows.getInt("event_count")
                                + ", max_seq=" + rows.getObject("max_seq")));
            }
        }
        // (a) 상태와 마지막 이벤트: 종료 상태면 마지막 이벤트가 그 상태로의 전이여야 하고,
        //     INTENT면 마지막 이벤트가 종료 전이여서는 안 된다.
        String mismatch = """
                SELECT t.tx_id, t.state, e.to_state
                FROM economy_transactions t
                JOIN economy_transaction_events e ON e.tx_id = t.tx_id AND e.seq = t.last_seq
                WHERE (t.state <> 'INTENT' AND (e.to_state IS NULL OR e.to_state <> t.state))
                   OR (t.state = 'INTENT' AND e.to_state IS NOT NULL AND e.to_state <> 'INTENT')
                """;
        try (var statement = connection.prepareStatement(mismatch); var rows = statement.executeQuery()) {
            while (rows.next()) {
                issues.add(new Issue(UUID.fromString(rows.getString("tx_id")), IssueKind.STATE_EVENT_MISMATCH,
                        "state=" + rows.getString("state") + ", last event to_state=" + rows.getString("to_state")));
            }
        }
        // (c) 오래된 미완료 (보류 아님). 자동 취소 여부는 T5(S5)가 영수증까지 확인해 판단한다.
        String stale = "SELECT tx_id, updated_at FROM economy_transactions"
                + " WHERE state = 'INTENT' AND hold_reason IS NULL AND updated_at < ?";
        try (var statement = connection.prepareStatement(stale)) {
            statement.setObject(1, utc(staleBefore));
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    issues.add(new Issue(UUID.fromString(rows.getString("tx_id")), IssueKind.STALE_INTENT,
                            "updated_at=" + rows.getObject("updated_at", LocalDateTime.class)));
                }
            }
        }
        return issues;
    }

    private void insertEvent(Connection connection, UUID txId, int seq, TransactionState from, TransactionState to,
                             Event event, LocalDateTime at) throws SQLException {
        try (var statement = connection.prepareStatement(INSERT_EVENT)) {
            statement.setString(1, txId.toString());
            statement.setInt(2, seq);
            statement.setString(3, event.eventType());
            setNullable(statement, 4, from == null ? null : from.name());
            setNullable(statement, 5, to == null ? null : to.name());
            statement.setString(6, event.actorType().name());
            setNullable(statement, 7, event.actorId() == null ? null : event.actorId().toString());
            statement.setString(8, event.outcome().name());
            setNullable(statement, 9, event.receiptState() == null ? null : event.receiptState().name());
            statement.setBigDecimal(10, event.balanceBefore());
            statement.setBigDecimal(11, event.balanceAfter());
            setNullable(statement, 12, event.note());
            statement.setObject(13, at);
            statement.executeUpdate();
        }
    }

    /**
     * 잠금 읽기(FOR UPDATE)로 최신 커밋 값을 본다. 일반 SELECT는 MySQL REPEATABLE READ에서 트랜잭션의
     * 이전 스냅숏을 읽어, 방금 충돌한 상대 거래를 못 볼 수 있다.
     */
    private Optional<UUID> findActiveByDedupeKey(Connection connection, String dedupeKey) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT tx_id FROM economy_transactions WHERE dedupe_key = ? FOR UPDATE")) {
            statement.setString(1, dedupeKey);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(UUID.fromString(rows.getString(1))) : Optional.empty();
            }
        }
    }

    private static TransactionRow transaction(ResultSet rows) throws SQLException {
        return new TransactionRow(
                UUID.fromString(rows.getString("tx_id")),
                rows.getString("tx_type"),
                UUID.fromString(rows.getString("player_uuid")),
                rows.getString("scope_key"),
                rows.getString("currency"),
                rows.getBigDecimal("amount"),
                rows.getString("params"),
                TransactionState.valueOf(rows.getString("state")),
                rows.getString("hold_reason"),
                rows.getString("dedupe_key"),
                rows.getInt("last_seq"),
                rows.getObject("created_at", LocalDateTime.class),
                rows.getObject("updated_at", LocalDateTime.class)
        );
    }

    private static void requireTransaction(Connection connection) throws SQLException {
        if (connection.getAutoCommit()) {
            throw new IllegalStateException("경제 거래 기록은 트랜잭션 안에서 호출해야 합니다.");
        }
    }

    /** DATETIME(3)은 초과 자릿수를 반올림하므로 밀리초로 미리 자른다. 세션 시간대와 무관하게 UTC 값을 저장한다. */
    static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
    }

    private static boolean isIntegrityViolation(SQLException e) {
        return e.getSQLState() != null && e.getSQLState().startsWith("23");
    }

    /** 교착(MySQL 1213, SQLState 40001)이나 잠금 대기 시간 초과(1205). */
    private static boolean isLockConflict(SQLException e) {
        return "40001".equals(e.getSQLState()) || e.getErrorCode() == 1213 || e.getErrorCode() == 1205;
    }

    private static boolean mentions(SQLException e, String constraint) {
        return e.getMessage() != null && e.getMessage().toLowerCase().contains(constraint);
    }

    private static void setNullable(PreparedStatement statement, int index, String value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.VARCHAR);
        } else {
            statement.setString(index, value);
        }
    }

    private static TransactionState state(String value) {
        return value == null ? null : TransactionState.valueOf(value);
    }

    private static ReceiptState receipt(String value) {
        return value == null ? null : ReceiptState.valueOf(value);
    }

    private static UUID uuid(String value) {
        return value == null ? null : UUID.fromString(value);
    }
}
