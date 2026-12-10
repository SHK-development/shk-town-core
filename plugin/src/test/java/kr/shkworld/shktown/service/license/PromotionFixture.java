package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.core.license.PromotionInventory;

import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.core.economy.EconomyTypes.EventRow;
import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionRow;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitResult;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptLookup;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptReference;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.LifeLicenseSchema;
import kr.shkworld.shktown.service.license.PromotionService.Request;
import kr.shkworld.shktown.service.license.PromotionService.Result;
import kr.shkworld.shktown.service.license.PromotionService.Start;
import kr.shkworld.shktown.testsupport.MutableClock;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 승급·복구 테스트 공용 준비물: 실제 DB(H2 또는 MySQL), 가짜 결제·인벤토리, 조작 가능한 시계. */
abstract class PromotionFixture {
    static final Map<String, Integer> LOGS = Map.of("shktown:log_e", 64);

    final EconomyTransactionRepository journal = new EconomyTransactionRepository();
    final LifeLicenseRepository licenses = new LifeLicenseRepository();
    final FakePayments payments = new FakePayments();
    final InFlightTransactions inFlight = new InFlightTransactions();
    final MutableClock clock = new MutableClock(Instant.parse("2026-12-08T05:00:00Z"));
    final PromotionService service = new PromotionService(journal, payments, licenses, inFlight, clock,
            UUID::randomUUID);
    DataSource db;
    UUID player;

    abstract DataSource newDatabase() throws Exception;

    @BeforeEach
    void setUpDatabase() throws Exception {
        db = newDatabase();
        LifeLicenseSchema.initialize(db);
        kr.shkworld.shktown.persistence.license.ProfessionalLicenseSchema.initialize(db);
        EconomySchema.initialize(db);
        player = newPlayer(7, 120);
    }

    Request request(UUID id) {
        return new Request(id, LicenseType.WOODCUTTING, 7, 100, new BigDecimal("1500"), "money", LOGS);
    }

    static DebitResult debited() {
        return new DebitResult(DebitOutcome.DEBITED, ReceiptState.DEBITED, "debit=true, receipt=DEBITED");
    }

    static DebitResult notDebited() {
        return new DebitResult(DebitOutcome.NOT_DEBITED, ReceiptState.MISSING, "debit=false, receipt=MISSING");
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

    /**
     * 가짜 MeowEco 영수증 결제. DEBITED를 돌려준 출금은 영수증이 남아 lookup에서 DEBITED로 보인다 (런타임 관찰 8.1).
     * {@link #blockDebits()} 후에는 출금 호출이 {@link #releaseDebits()}까지 멈춰 "출금 진행 중"을 재현한다.
     */
    static final class FakePayments implements ReceiptPayments {
        volatile boolean available = true;
        volatile DebitResult next;
        final List<ReceiptReference> debits = new CopyOnWriteArrayList<>();
        final Map<String, ReceiptState> receipts = new ConcurrentHashMap<>();
        private volatile CountDownLatch entered;
        private volatile CountDownLatch release;

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public DebitResult debit(UUID player, String currency, BigDecimal amount, ReceiptReference reference) {
            debits.add(reference);
            var gate = release;
            if (gate != null) {
                entered.countDown();
                try {
                    assertTrue(gate.await(30, TimeUnit.SECONDS), "출금 대기 시간 초과");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            var result = next;
            if (result.outcome() == DebitOutcome.DEBITED) {
                receipts.put(reference.value(), ReceiptState.DEBITED);
            }
            return result;
        }

        @Override
        public ReceiptLookup lookup(UUID player, String currency, ReceiptReference reference) {
            if (!available) {
                return new ReceiptLookup(ReceiptState.UNAVAILABLE, null);
            }
            var state = receipts.getOrDefault(reference.value(), ReceiptState.MISSING);
            return new ReceiptLookup(state, state.name());
        }

        void setReceipt(UUID txId, ReceiptState state) {
            receipts.put(ReceiptReference.of(txId).value(), state);
        }

        void blockDebits() {
            entered = new CountDownLatch(1);
            release = new CountDownLatch(1);
        }

        void awaitDebitEntered() throws InterruptedException {
            assertTrue(entered.await(30, TimeUnit.SECONDS), "출금 호출이 시작되지 않음");
        }

        void releaseDebits() {
            var gate = release;
            release = null;
            gate.countDown();
        }
    }

    static final class FakeInventory implements PromotionInventory {
        boolean online = true;
        boolean has = true;
        RuntimeException saveFailure;
        /** 차감 도중 예상하지 못한 오류 (② 중단 재현). */
        Error takeError;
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
            if (takeError != null) {
                throw takeError;
            }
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
