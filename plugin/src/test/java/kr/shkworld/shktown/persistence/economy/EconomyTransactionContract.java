package kr.shkworld.shktown.persistence.economy;

import kr.shkworld.shktown.core.economy.EconomyTypes;

import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository.BeginResult;
import kr.shkworld.shktown.core.economy.EconomyTypes.ActorType;
import kr.shkworld.shktown.core.economy.EconomyTypes.Change;
import kr.shkworld.shktown.core.economy.EconomyTypes.Event;
import kr.shkworld.shktown.core.economy.EconomyTypes.IssueKind;
import kr.shkworld.shktown.core.economy.EconomyTypes.NewTransaction;
import kr.shkworld.shktown.core.economy.EconomyTypes.Outcome;
import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 같은 시나리오를 H2와 실제 MySQL 8.4에서 실행한다. 동시성 판정의 기준은 MySQL 결과다. */
abstract class EconomyTransactionContract {
    static final Instant NOW = Instant.parse("2026-12-08T03:00:00.123456Z");

    final EconomyTransactionRepository repository = new EconomyTransactionRepository();
    DataSource db;

    /** 테스트마다 비어 있는 새 데이터베이스. */
    abstract DataSource newDatabase() throws Exception;

    /**
     * 동시 전이에서 진 쪽이 예외를 받아도 되는지. MySQL InnoDB는 행 잠금을 기다린 뒤 최신 값으로 WHERE를 다시
     * 평가해 0행(false)을 돌려준다. H2는 같은 상황에서 동시 갱신 예외를 던질 수 있다.
     */
    abstract boolean losersMayThrow();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        EconomySchema.initialize(db);
    }

    @Test
    void schemaInitializationCanRunAgain() throws Exception {
        EconomySchema.initialize(db);
    }

    @Test
    void beginWritesIntentRowAndFirstEventAtomically() throws Exception {
        var request = promotion(UUID.randomUUID(), 5);
        var result = JdbcTransaction.run(db, c -> repository.begin(c, request, playerEvent(request), NOW));

        assertEquals(new BeginResult.Started(request.txId()), result);
        try (var c = db.getConnection()) {
            var row = repository.find(c, request.txId()).orElseThrow();
            assertEquals(TransactionState.INTENT, row.state());
            assertEquals(1, row.lastSeq());
            assertEquals(request.dedupeKey(), row.dedupeKey());
            assertEquals(0, new BigDecimal("1500").compareTo(row.amount()));
            assertEquals(EconomyTransactionRepository.utc(NOW), row.createdAt(), "UTC, 밀리초 단위로 저장");
            var events = repository.events(c, request.txId());
            assertEquals(1, events.size());
            assertEquals(1, events.getFirst().seq());
            assertNull(events.getFirst().fromState());
            assertEquals(TransactionState.INTENT, events.getFirst().toState());
        }
    }

    @Test
    void writesOutsideTransactionAreRefused() throws Exception {
        var request = promotion(UUID.randomUUID(), 5);
        try (var c = db.getConnection()) {
            c.setAutoCommit(true);
            assertThrows(IllegalStateException.class, () -> repository.begin(c, request, playerEvent(request), NOW));
        }
    }

    /** ECONOMY-AC-020 (순차): 미완료 거래가 있으면 새 거래 ID의 같은 요청은 아무것도 쓰지 않고 거부. */
    @Test
    void activeDuplicateIsRejectedAndTerminalOneIsNot() throws Exception {
        var player = UUID.randomUUID();
        var first = promotion(player, 5);
        var second = promotion(player, 5);
        start(first);

        var duplicate = JdbcTransaction.run(db, c -> repository.begin(c, second, playerEvent(second), NOW));
        assertEquals(new BeginResult.Duplicate(java.util.Optional.of(first.txId())), duplicate);
        assertEquals(1, countTransactions());
        assertEquals(1, countEvents());

        assertTrue(close(first.txId(), 1, TransactionState.CANCELLED));
        var retry = promotion(player, 5);
        assertInstanceOf(BeginResult.Started.class,
                JdbcTransaction.run(db, c -> repository.begin(c, retry, playerEvent(retry), NOW)),
                "종료된 거래는 dedupe_key가 NULL이라 새 요청을 막지 않는다");
    }

    /**
     * 개발자 설계 (2026-12-08): 보류된 거래도 미완료이므로 같은 승급의 재요청을 막는다 (7.7.4).
     * 돈만 빠졌든 돈과 재료가 모두 빠졌든, 저장소 수준에서는 둘 다 "INTENT + hold_reason"이다.
     */
    @Test
    void heldTransactionStillBlocksTheSameRequest() throws Exception {
        // Arrange: 출금 결과를 기록한 뒤 보류된 거래 (예: 출금은 됐는데 승급 확정이 안 됨)
        var player = UUID.randomUUID();
        var held = promotion(player, 5);
        start(held);
        assertTrue(transition(held.txId(), 1, new Change.Append(),
                Event.system("DEBIT_RESULT", Outcome.OK, ReceiptState.DEBITED, null)));
        assertTrue(transition(held.txId(), 2, new Change.Hold("PROMOTION_NOT_APPLIED"),
                Event.system("HELD", Outcome.UNKNOWN, ReceiptState.DEBITED, "승급 UPDATE 0행")));
        int eventsBefore = countEvents();

        // Act: 유저가 같은 승급을 다시 요청한다 (새 거래 ID)
        var retry = promotion(player, 5);
        var result = JdbcTransaction.run(db, c -> repository.begin(c, retry, playerEvent(retry), NOW));

        // Assert: 거부되고, 기존 거래 ID를 안내할 수 있고, 아무것도 기록되지 않았고, 보류 거래도 그대로다
        assertEquals(new BeginResult.Duplicate(java.util.Optional.of(held.txId())), result);
        assertEquals(1, countTransactions());
        assertEquals(eventsBefore, countEvents());
        try (var c = db.getConnection()) {
            var row = repository.find(c, held.txId()).orElseThrow();
            assertEquals(TransactionState.INTENT, row.state());
            assertEquals("PROMOTION_NOT_APPLIED", row.holdReason());
            assertEquals(3, row.lastSeq());
            assertTrue(repository.find(c, retry.txId()).isEmpty());
        }
    }

    @Test
    void reusingTransactionIdIsABug() throws Exception {
        var first = promotion(UUID.randomUUID(), 5);
        start(first);
        close(first.txId(), 1, TransactionState.CANCELLED);
        var reuse = new NewTransaction(first.txId(), "LICENSE_PROMOTION", UUID.randomUUID(), "mining:6",
                null, null, "{}");
        assertThrows(IllegalStateException.class,
                () -> JdbcTransaction.run(db, c -> repository.begin(c, reuse, playerEvent(reuse), NOW)));
    }

    @Test
    void transitionsAdvanceSequenceAndTerminalStatesNeverReopen() throws Exception {
        var request = promotion(UUID.randomUUID(), 5);
        start(request);
        var tx = request.txId();

        assertTrue(transition(tx, 1, new Change.Append(), Event.system("DEBIT_RESULT", Outcome.OK, ReceiptState.DEBITED, null)));
        assertTrue(transition(tx, 2, new Change.Hold("RECEIPT_UNAVAILABLE"), Event.system("HELD", Outcome.UNKNOWN, ReceiptState.UNAVAILABLE, "조회 불가")));
        assertFalse(transition(tx, 2, new Change.Append(), Event.system("SWEEP_CHECK", Outcome.INFO, null, null)),
                "이미 지난 순번으로는 갱신할 수 없다");
        assertTrue(close(tx, 3, TransactionState.CONFIRMED));

        assertFalse(close(tx, 4, TransactionState.CANCELLED), "CONFIRMED는 다시 열 수 없다");
        assertFalse(transition(tx, 4, new Change.Hold("X"), Event.system("HELD", Outcome.UNKNOWN, null, null)));
        assertFalse(transition(tx, 4, new Change.Append(), Event.system("SWEEP_CHECK", Outcome.INFO, null, null)));

        try (var c = db.getConnection()) {
            var row = repository.find(c, tx).orElseThrow();
            assertEquals(TransactionState.CONFIRMED, row.state());
            assertNull(row.dedupeKey());
            assertNull(row.holdReason());
            assertEquals(4, row.lastSeq());
            var events = repository.events(c, tx);
            assertEquals(List.of(1, 2, 3, 4), events.stream().map(EconomyTypes.EventRow::seq).toList());
            assertEquals(TransactionState.INTENT, events.get(3).fromState());
            assertEquals(TransactionState.CONFIRMED, events.get(3).toState());
            assertTrue(repository.checkConsistency(c, NOW.minus(1, ChronoUnit.HOURS)).isEmpty());
        }
        assertThrows(IllegalArgumentException.class, () -> new Change.Close(TransactionState.INTENT));
    }

    /** ECONOMY-AC-014: 상태 UPDATE 후 이벤트 INSERT가 실패하면 둘 다 롤백된다. */
    @Test
    void failedEventInsertRollsBackTheStateChange() throws Exception {
        var request = promotion(UUID.randomUUID(), 5);
        start(request);
        // 이벤트 seq=2를 미리 넣어 두면 전이의 UPDATE는 성공하고 이벤트 INSERT만 PK 충돌로 실패한다.
        JdbcTransaction.run(db, c -> {
            try (var s = c.prepareStatement("INSERT INTO economy_transaction_events"
                    + " (tx_id, seq, event_type, actor_type, outcome, created_at) VALUES (?, 2, 'PLANTED', 'SYSTEM', 'INFO', ?)")) {
                s.setString(1, request.txId().toString());
                s.setObject(2, EconomyTransactionRepository.utc(NOW));
                return s.executeUpdate();
            }
        });

        assertThrows(SQLException.class, () -> close(request.txId(), 1, TransactionState.CONFIRMED));

        try (var c = db.getConnection()) {
            var row = repository.find(c, request.txId()).orElseThrow();
            assertEquals(TransactionState.INTENT, row.state(), "UPDATE도 함께 롤백");
            assertEquals(1, row.lastSeq());
            assertNotNull(row.dedupeKey());
            assertEquals("PLANTED", repository.events(c, request.txId()).get(1).eventType());
        }
    }

    /** ECONOMY-AC-015: 같은 거래를 여러 처리가 동시에 종료하려 하면 정확히 하나만 성공한다. */
    @Test
    void concurrentTransitionsSucceedExactlyOnce() throws Exception {
        var request = promotion(UUID.randomUUID(), 5);
        start(request);
        int threads = 8;
        var outcomes = race(threads, index -> () -> close(request.txId(), 1,
                index % 2 == 0 ? TransactionState.CONFIRMED : TransactionState.CANCELLED));

        long winners = outcomes.stream().filter(Boolean.TRUE::equals).count();
        assertEquals(1, winners, "결과: " + outcomes);
        assertLosersAreClean(outcomes);
        try (var c = db.getConnection()) {
            assertEquals(2, repository.events(c, request.txId()).size(), "이벤트는 INTENT + 승자 1개");
            assertEquals(2, repository.find(c, request.txId()).orElseThrow().lastSeq());
            assertTrue(repository.checkConsistency(c, NOW.minus(1, ChronoUnit.HOURS)).isEmpty());
        }
    }

    /** ECONOMY-AC-020 (동시): 새 거래 ID로 같은 승급을 동시에 요청해도 거래 행은 1개다. */
    @Test
    void concurrentDuplicateBeginsCreateOneTransaction() throws Exception {
        var player = UUID.randomUUID();
        int threads = 8;
        var outcomes = race(threads, index -> () -> {
            var request = promotion(player, 5);
            return JdbcTransaction.run(db, c -> repository.begin(c, request, playerEvent(request), NOW));
        });

        long started = outcomes.stream().filter(BeginResult.Started.class::isInstance).count();
        assertEquals(1, started, "결과: " + outcomes);
        for (var outcome : outcomes) {
            // 진 쪽은 Duplicate이거나, InnoDB 데드락 등으로 예외(=출금 전 거부)여야 한다. 둘 다 아무것도 쓰지 않는다.
            assertTrue(outcome instanceof BeginResult || outcome instanceof SQLException, "결과: " + outcome);
        }
        assertEquals(1, countTransactions());
        assertEquals(1, countEvents());
    }

    /** 운영 MySQL의 무결성 제약이 실제로 집행되는지 (H2 호환을 위해 약화하지 않았는지) 확인. */
    @Test
    void databaseRejectsRowsThatBreakTheInvariants() throws Exception {
        var request = promotion(UUID.randomUUID(), 5);
        start(request);
        String tx = request.txId().toString();
        assertRejected("UPDATE economy_transactions SET state = 'BOGUS' WHERE tx_id = '" + tx + "'");
        assertRejected("UPDATE economy_transactions SET dedupe_key = NULL WHERE tx_id = '" + tx + "'");
        assertRejected("UPDATE economy_transactions SET state = 'CANCELLED' WHERE tx_id = '" + tx + "'");
        assertRejected("UPDATE economy_transactions SET last_seq = 0 WHERE tx_id = '" + tx + "'");
        assertRejected("UPDATE economy_transactions SET amount = NULL WHERE tx_id = '" + tx + "'");
        assertRejected("UPDATE economy_transactions SET amount = -1 WHERE tx_id = '" + tx + "'");
        assertRejected("INSERT INTO economy_transaction_events (tx_id, seq, event_type, actor_type, outcome, created_at)"
                + " VALUES ('" + tx + "', 2, 'X', 'ADMIN', 'OK', '2026-12-08 00:00:00')");
        assertRejected("INSERT INTO economy_transaction_events (tx_id, seq, event_type, actor_type, outcome, created_at)"
                + " VALUES ('" + tx + "', 2, 'X', 'SYSTEM', 'MAYBE', '2026-12-08 00:00:00')");
        assertRejected("INSERT INTO economy_transaction_events (tx_id, seq, event_type, actor_type, outcome, created_at)"
                + " VALUES ('" + UUID.randomUUID() + "', 1, 'X', 'SYSTEM', 'OK', '2026-12-08 00:00:00')");
        assertRejected("INSERT INTO economy_transaction_events (tx_id, seq, event_type, actor_type, outcome, created_at)"
                + " VALUES ('" + tx + "', 0, 'X', 'SYSTEM', 'OK', '2026-12-08 00:00:00')");
    }

    /** ECONOMY-AC-016: 손상된 데이터를 직접 만들면 점검 질의가 탐지한다 (자동 수정하지 않음). */
    @Test
    void consistencyCheckFindsGapsMismatchesAndStaleIntents() throws Exception {
        var gap = promotion(UUID.randomUUID(), 5);
        var mismatch = promotion(UUID.randomUUID(), 6);
        var stale = promotion(UUID.randomUUID(), 7);
        var held = promotion(UUID.randomUUID(), 8);
        start(gap);
        start(mismatch);
        start(stale);
        start(held);
        transition(gap.txId(), 1, new Change.Append(), Event.system("DEBIT_RESULT", Outcome.OK, ReceiptState.DEBITED, null));
        transition(gap.txId(), 2, new Change.Append(), Event.system("MATERIALS_TAKEN", Outcome.OK, null, null));
        close(mismatch.txId(), 1, TransactionState.CONFIRMED);
        transition(held.txId(), 1, new Change.Hold("RECEIPT_UNAVAILABLE"), Event.system("HELD", Outcome.UNKNOWN, null, null));
        JdbcTransaction.run(db, c -> {
            try (var s = c.createStatement()) {
                // 테스트에서만 하는 손상 주입. 애플리케이션에는 이벤트 DELETE/UPDATE 경로가 없다.
                s.executeUpdate("DELETE FROM economy_transaction_events WHERE tx_id = '" + gap.txId() + "' AND seq = 2");
                s.executeUpdate("UPDATE economy_transactions SET state = 'CANCELLED' WHERE tx_id = '" + mismatch.txId() + "'");
            }
            return null;
        });

        var later = NOW.plus(2, ChronoUnit.HOURS);
        try (var c = db.getConnection()) {
            var issues = repository.checkConsistency(c, later);
            assertTrue(issues.contains(new EconomyTypes.Issue(gap.txId(), IssueKind.SEQUENCE_GAP,
                    "last_seq=3, events=2, max_seq=3")), issues.toString());
            assertTrue(issues.stream().anyMatch(i -> i.txId().equals(mismatch.txId())
                    && i.kind() == IssueKind.STATE_EVENT_MISMATCH), issues.toString());
            assertTrue(issues.stream().anyMatch(i -> i.txId().equals(stale.txId())
                    && i.kind() == IssueKind.STALE_INTENT), issues.toString());
            assertTrue(issues.stream().noneMatch(i -> i.txId().equals(held.txId())), "보류 거래는 오래된 미완료가 아니다");

            var pending = repository.findPending(c, later, 10).stream().map(EconomyTypes.TransactionRow::txId).toList();
            assertTrue(pending.containsAll(List.of(gap.txId(), stale.txId(), held.txId())), pending.toString());
            assertFalse(pending.contains(mismatch.txId()));
            assertEquals(List.of(held.txId()),
                    repository.findPending(c, NOW.minus(1, ChronoUnit.HOURS), 10).stream()
                            .map(EconomyTypes.TransactionRow::txId).toList(), "오래되지 않았으면 보류 거래만");
        }
    }

    @Test
    void koreanAndEmojiNotesRoundTrip() throws Exception {
        var request = promotion(UUID.randomUUID(), 5);
        start(request);
        var admin = UUID.randomUUID();
        String note = "관리자 확인: 재료 차감 확정 ✅🪓";
        assertTrue(transition(request.txId(), 1, new Change.Append(),
                new Event("ADMIN_NOTE", ActorType.ADMIN, admin, Outcome.INFO, null, null, null, note)));
        try (var c = db.getConnection()) {
            var event = repository.events(c, request.txId()).get(1);
            assertEquals(note, event.note());
            assertEquals(admin, event.actorId());
        }
    }

    // ---- helpers ----

    static NewTransaction promotion(UUID player, int grade) {
        return new NewTransaction(UUID.randomUUID(), "LICENSE_PROMOTION", player, "woodcutting:" + grade,
                "won", new BigDecimal("1500"), "{\"license\":\"woodcutting\",\"grade\":" + grade + "}");
    }

    static Event playerEvent(NewTransaction request) {
        return new Event("INTENT", ActorType.PLAYER, request.playerId(), Outcome.OK, null, null, null, null);
    }

    void start(NewTransaction request) throws SQLException {
        assertEquals(new BeginResult.Started(request.txId()),
                JdbcTransaction.run(db, c -> repository.begin(c, request, playerEvent(request), NOW)));
    }

    boolean transition(UUID tx, int expectedSeq, Change change, Event event) throws SQLException {
        return JdbcTransaction.run(db, c -> repository.transition(c, tx, expectedSeq, change, event, NOW));
    }

    boolean close(UUID tx, int expectedSeq, TransactionState to) throws SQLException {
        var event = Event.system(to == TransactionState.CONFIRMED ? "PROMOTED" : "AUTO_CANCEL", Outcome.OK, null, null);
        return transition(tx, expectedSeq, new Change.Close(to), event);
    }

    int countTransactions() throws SQLException {
        return count("SELECT COUNT(*) FROM economy_transactions");
    }

    int countEvents() throws SQLException {
        return count("SELECT COUNT(*) FROM economy_transaction_events");
    }

    private int count(String sql) throws SQLException {
        try (var c = db.getConnection(); var s = c.createStatement(); var rows = s.executeQuery(sql)) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private void assertRejected(String sql) {
        assertThrows(SQLException.class, () -> JdbcTransaction.run(db, c -> {
            try (var s = c.createStatement()) {
                return s.executeUpdate(sql);
            }
        }), sql);
    }

    private void assertLosersAreClean(List<Object> outcomes) {
        for (var outcome : outcomes) {
            if (Boolean.TRUE.equals(outcome) || Boolean.FALSE.equals(outcome)) {
                continue;
            }
            if (outcome instanceof SQLException && losersMayThrow()) {
                continue;
            }
            fail("허용되지 않은 결과: " + outcome);
        }
    }

    interface Task {
        Callable<Object> create(int index);
    }

    /** 모든 스레드가 장벽에서 동시에 출발한다. 예외는 결과 값으로 모은다. */
    static List<Object> race(int threads, Task task) throws InterruptedException {
        var barrier = new CyclicBarrier(threads);
        var pool = Executors.newFixedThreadPool(threads);
        try {
            var futures = new ArrayList<java.util.concurrent.Future<Object>>();
            for (int i = 0; i < threads; i++) {
                var work = task.create(i);
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    try {
                        return work.call();
                    } catch (SQLException e) {
                        return e;
                    }
                }));
            }
            var outcomes = new ArrayList<Object>();
            for (var future : futures) {
                try {
                    outcomes.add(future.get(60, TimeUnit.SECONDS));
                } catch (ExecutionException e) {
                    outcomes.add(e.getCause());
                } catch (java.util.concurrent.TimeoutException e) {
                    outcomes.add(e);
                }
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }
}
