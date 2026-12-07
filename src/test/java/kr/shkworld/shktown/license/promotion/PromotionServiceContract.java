package kr.shkworld.shktown.license.promotion;

import kr.shkworld.shktown.economy.journal.EconomySchema;
import kr.shkworld.shktown.economy.journal.EconomyTransactionRepository;
import kr.shkworld.shktown.economy.journal.EconomyTypes.EventRow;
import kr.shkworld.shktown.economy.journal.EconomyTypes.Outcome;
import kr.shkworld.shktown.economy.journal.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.economy.journal.EconomyTypes.TransactionRow;
import kr.shkworld.shktown.economy.journal.EconomyTypes.TransactionState;
import kr.shkworld.shktown.economy.payment.ReceiptPayments;
import kr.shkworld.shktown.economy.payment.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.economy.payment.ReceiptPayments.DebitResult;
import kr.shkworld.shktown.economy.payment.ReceiptPayments.ReceiptLookup;
import kr.shkworld.shktown.economy.payment.ReceiptPayments.ReceiptReference;
import kr.shkworld.shktown.license.LicenseType;
import kr.shkworld.shktown.license.life.LifeLicenseRepository;
import kr.shkworld.shktown.license.life.LifeLicenseSchema;
import kr.shkworld.shktown.license.promotion.PromotionService.Request;
import kr.shkworld.shktown.license.promotion.PromotionService.Result;
import kr.shkworld.shktown.license.promotion.PromotionService.Start;
import kr.shkworld.shktown.platform.db.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 승급 서비스 시나리오. H2와 MySQL 8.4에서 같은 테스트를 실행한다. 가짜 결제·가짜 인벤토리를 쓴다. */
abstract class PromotionServiceContract {
    static final Map<String, Integer> LOGS = Map.of("shktown:log_e", 64);

    final EconomyTransactionRepository journal = new EconomyTransactionRepository();
    final LifeLicenseRepository licenses = new LifeLicenseRepository();
    final FakePayments payments = new FakePayments();
    final PromotionService service = new PromotionService(journal, payments, licenses,
            Clock.fixed(Instant.parse("2026-12-08T05:00:00Z"), ZoneOffset.UTC), UUID::randomUUID);
    DataSource db;
    UUID player;

    abstract DataSource newDatabase() throws Exception;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        LifeLicenseSchema.initialize(db);
        EconomySchema.initialize(db);
        player = newPlayer(7, 120);
    }

    @Test
    void debitedAndMaterialsTakenPromotesAtomically() throws Exception {
        payments.next = debited();
        var inventory = new FakeInventory();

        var started = started(start(request(player)));
        assertEquals(Result.PROMOTED, finish(started, inventory));

        assertEquals(new LifeLicenseRepository.Progress(6, 0), progress(player));
        assertEquals(1, inventory.takes);
        assertEquals(1, inventory.saves, "차감 직후 저장");
        assertEquals(List.of(ReceiptReference.of(started.txId())), payments.debits, "거래 ID = 영수증 reference");
        assertEquals(TransactionState.CONFIRMED, row(started.txId()).state());
        assertEquals(List.of("INTENT", "DEBIT_RESULT", "MATERIALS_TAKEN", "PROMOTED"), eventTypes(started.txId()));
        assertEquals(ReceiptState.DEBITED, events(started.txId()).get(1).receiptState());
    }

    /** 결정 2·3: 출금 안 됨이 관측됐거나 호출하지 않았으면 취소. 재료는 건드리지 않고, 같은 승급을 다시 요청할 수 있다. */
    @Test
    void notDebitedOrNotAttemptedCancelsWithoutTouchingMaterials() throws Exception {
        for (var outcome : List.of(DebitOutcome.NOT_DEBITED, DebitOutcome.NOT_ATTEMPTED)) {
            var id = newPlayer(7, 120);
            payments.next = new DebitResult(outcome, outcome == DebitOutcome.NOT_DEBITED ? ReceiptState.MISSING : null, "test");
            var inventory = new FakeInventory();

            var started = started(start(request(id)));
            assertEquals(Result.CANCELLED, finish(started, inventory), outcome.name());

            assertEquals(0, inventory.takes + inventory.saves, outcome + ": 재료·저장 호출 없음");
            assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(id));
            assertEquals(TransactionState.CANCELLED, row(started.txId()).state());
            assertEquals(List.of("INTENT", "DEBIT_RESULT"), eventTypes(started.txId()));
            assertEquals(Outcome.FAILED, events(started.txId()).get(1).outcome());
            assertInstanceOf(Start.Started.class, start(request(id)), "취소된 승급은 다시 요청 가능");
        }
    }

    @Test
    void unknownDebitIsHeldWithoutTouchingMaterials() throws Exception {
        payments.next = new DebitResult(DebitOutcome.UNKNOWN, ReceiptState.UNAVAILABLE, "debit=false, receipt=UNAVAILABLE");
        var inventory = new FakeInventory();

        var started = started(start(request(player)));
        assertEquals(Result.HELD, finish(started, inventory));

        assertEquals(0, inventory.takes);
        assertHeld(started.txId(), PromotionService.RECEIPT_UNKNOWN, List.of("INTENT", "DEBIT_RESULT", "HELD"));
        assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(player));
    }

    /** 출금 후 재료가 사라졌거나 플레이어가 나갔으면 보류. 자동 환불은 없다 (어댑터에 환불 경로 자체가 없음). */
    @Test
    void debitedButCannotTakeMaterialsIsHeld() throws Exception {
        payments.next = debited();
        var gone = new FakeInventory();
        gone.has = false;
        var a = started(start(request(player)));
        assertEquals(Result.HELD, finish(a, gone));
        assertEquals(0, gone.takes);
        assertHeld(a.txId(), PromotionService.MATERIALS_MISSING, List.of("INTENT", "DEBIT_RESULT", "HELD"));

        var other = newPlayer(7, 120);
        var offline = new FakeInventory();
        offline.online = false;
        var b = started(start(request(other)));
        assertEquals(Result.HELD, finish(b, offline));
        assertHeld(b.txId(), PromotionService.PLAYER_OFFLINE_AFTER_DEBIT, List.of("INTENT", "DEBIT_RESULT", "HELD"));
        assertEquals(2, payments.debits.size(), "출금은 요청당 한 번뿐, 재시도 없음");
    }

    @Test
    void saveFailureAfterTakingMaterialsIsHeld() throws Exception {
        payments.next = debited();
        var inventory = new FakeInventory();
        inventory.saveFailure = new IllegalStateException("disk");

        var started = started(start(request(player)));
        assertEquals(Result.HELD, finish(started, inventory));

        assertEquals(1, inventory.takes);
        assertHeld(started.txId(), PromotionService.SAVE_FAILED, List.of("INTENT", "DEBIT_RESULT", "MATERIALS_TAKEN", "HELD"));
        assertEquals(Outcome.UNKNOWN, events(started.txId()).get(2).outcome());
        assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(player), "확정하지 않음");
    }

    /** 그 사이 경험치가 바뀌어 승급 UPDATE가 0행이면 환불이 아니라 보류 (REQ-006). */
    @Test
    void promotionUpdateMissIsHeld() throws Exception {
        payments.next = debited();
        var started = started(start(request(player)));
        var settlement = service.settle(started, new FakeInventory());
        sql("UPDATE life_license_progress SET experience = 0 WHERE player_uuid = '" + player + "'");

        assertEquals(Result.HELD, record(started, settlement));
        assertHeld(started.txId(), PromotionService.PROMOTION_NOT_APPLIED,
                List.of("INTENT", "DEBIT_RESULT", "MATERIALS_TAKEN", "HELD"));
        assertEquals(new LifeLicenseRepository.Progress(7, 0), progress(player));
    }

    /** ③ 도중 실패하면 승급 UPDATE까지 전부 롤백되고 거래는 INTENT로 남는다 (DEC-007). */
    @Test
    void failureWhileRecordingRollsBackThePromotion() throws Exception {
        payments.next = debited();
        var started = started(start(request(player)));
        var settlement = service.settle(started, new FakeInventory());
        // PROMOTED 이벤트(seq 4) 자리를 미리 차지해, 승급 UPDATE 이후의 마지막 INSERT가 실패하게 한다.
        sql("INSERT INTO economy_transaction_events (tx_id, seq, event_type, actor_type, outcome, created_at)"
                + " VALUES ('" + started.txId() + "', 4, 'PLANTED', 'SYSTEM', 'INFO', '2026-12-08 00:00:00')");

        assertThrows(SQLException.class, () -> record(started, settlement));

        assertEquals(new LifeLicenseRepository.Progress(7, 120), progress(player), "승급 UPDATE도 롤백");
        var row = row(started.txId());
        assertEquals(TransactionState.INTENT, row.state());
        assertEquals(1, row.lastSeq());
    }

    /** ECONOMY-AC-020 완성: 미완료 승급이 있으면 새 요청은 출금 전에 거부된다. */
    @Test
    void duplicateRequestNeverDebitsAgain() throws Exception {
        payments.next = new DebitResult(DebitOutcome.UNKNOWN, ReceiptState.UNAVAILABLE, "x");
        var first = started(start(request(player)));
        finish(first, new FakeInventory());

        var second = start(request(player));
        assertEquals(new Start.Duplicate(java.util.Optional.of(first.txId())), second);
        assertEquals(1, payments.debits.size(), "새 출금 없음");
    }

    @Test
    void concurrentRequestsDebitOnce() throws Exception {
        payments.next = debited();
        int threads = 8;
        var barrier = new CyclicBarrier(threads);
        var pool = Executors.newFixedThreadPool(threads);
        var results = new ArrayList<Object>();
        try {
            var futures = new ArrayList<Future<Object>>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    try {
                        return start(request(player));
                    } catch (SQLException e) {
                        return e; // 데드락 등: 출금 전 거부와 같다
                    }
                }));
            }
            for (var future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, results.stream().filter(Start.Started.class::isInstance).count(), results.toString());
        assertEquals(1, payments.debits.size(), "출금은 한 번만");
    }

    // ---- helpers ----

    Request request(UUID id) {
        return new Request(id, LicenseType.WOODCUTTING, 7, 100, new BigDecimal("1500"), "money", LOGS);
    }

    static DebitResult debited() {
        return new DebitResult(DebitOutcome.DEBITED, ReceiptState.DEBITED, "debit=true, receipt=DEBITED");
    }

    Start start(Request request) throws SQLException {
        try (var c = db.getConnection()) {
            return service.start(c, request);
        }
    }

    static Start.Started started(Start start) {
        return assertInstanceOf(Start.Started.class, start);
    }

    Result finish(Start.Started started, PromotionInventory inventory) throws SQLException {
        return record(started, service.settle(started, inventory));
    }

    Result record(Start.Started started, PromotionService.Settlement settlement) throws SQLException {
        try (var c = db.getConnection()) {
            return service.record(c, started, settlement);
        }
    }

    UUID newPlayer(int grade, int experience) throws SQLException {
        var id = UUID.randomUUID();
        JdbcTransaction.run(db, c -> {
            licenses.grantIfMissing(c, id, LicenseType.WOODCUTTING, grade, experience);
            return null;
        });
        return id;
    }

    LifeLicenseRepository.Progress progress(UUID id) throws SQLException {
        try (var c = db.getConnection()) {
            return licenses.findProgress(c, id, LicenseType.WOODCUTTING).orElseThrow();
        }
    }

    TransactionRow row(UUID tx) throws SQLException {
        try (var c = db.getConnection()) {
            return journal.find(c, tx).orElseThrow();
        }
    }

    List<EventRow> events(UUID tx) throws SQLException {
        try (var c = db.getConnection()) {
            return journal.events(c, tx);
        }
    }

    List<String> eventTypes(UUID tx) throws SQLException {
        return events(tx).stream().map(EventRow::eventType).toList();
    }

    void assertHeld(UUID tx, String reason, List<String> eventTypes) throws SQLException {
        var row = row(tx);
        assertEquals(TransactionState.INTENT, row.state());
        assertEquals(reason, row.holdReason());
        assertEquals(eventTypes, eventTypes(tx));
    }

    void sql(String statement) throws SQLException {
        JdbcTransaction.run(db, c -> {
            try (var s = c.createStatement()) {
                return s.executeUpdate(statement);
            }
        });
    }

    static final class FakePayments implements ReceiptPayments {
        volatile DebitResult next;
        final List<ReceiptReference> debits = new CopyOnWriteArrayList<>();

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public DebitResult debit(UUID player, String currency, BigDecimal amount, ReceiptReference reference) {
            debits.add(reference);
            return next;
        }

        @Override
        public ReceiptLookup lookup(UUID player, String currency, ReceiptReference reference) {
            throw new UnsupportedOperationException("승급 흐름은 lookup을 직접 쓰지 않는다");
        }
    }

    static final class FakeInventory implements PromotionInventory {
        boolean online = true;
        boolean has = true;
        RuntimeException saveFailure;
        int takes;
        int saves;

        @Override
        public boolean online() {
            return online;
        }

        @Override
        public boolean has(Map<String, Integer> materials) {
            return has;
        }

        @Override
        public void take(Map<String, Integer> materials) {
            takes++;
        }

        @Override
        public void save() {
            saves++;
            if (saveFailure != null) {
                throw saveFailure;
            }
        }
    }
}
