package kr.shkworld.shktown.service.repair;

import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitResult;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptLookup;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptReference;
import kr.shkworld.shktown.core.treasury.RevenueShare;
import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.service.repair.RepairPaymentService.Request;
import kr.shkworld.shktown.service.repair.RepairPaymentService.Result;
import kr.shkworld.shktown.service.repair.RepairPaymentService.Start;
import kr.shkworld.shktown.service.treasury.TreasuryRevenueSink;
import kr.shkworld.shktown.testsupport.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 수리비 결제의 약속 (REPAIR-REQ-012/035): 출금이 확인된 경우에만 결과를 반영하고(반영은 최대 1회, 난수도 그 안에서 한 번),
 * 출금 여부를 모르면 반영 없이 보류하며, 같은 플레이어의 진행 중 수리는 두 번 출금하지 않는다. 수리비는 싱크다.
 */
abstract class RepairPaymentServiceContract {
    abstract DataSource newDatabase() throws Exception;

    private final EconomyTransactionRepository journal = new EconomyTransactionRepository();
    private final FakePayments payments = new FakePayments();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T05:00:00Z"));
    private final TreasuryStorage treasury = new TreasuryStorage();
    private DataSource db;
    private RepairPaymentService service;
    private final UUID player = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        EconomySchema.initialize(db);
        treasury.initialize(db);
        service = serviceWith(Map.of());
    }

    private RepairPaymentService serviceWith(Map<String, BigDecimal> share) {
        return new RepairPaymentService(journal, payments, new InFlightTransactions(), clock, UUID::randomUUID,
                new TreasuryRevenueSink(treasury, new RevenueShare(share)));
    }

    private Request request() {
        return new Request(player, "station", "shktown:logging_axe", 12, new BigDecimal("2500"), "money");
    }

    private Start.Started start() throws SQLException {
        try (var c = db.getConnection()) {
            return assertInstanceOf(Start.Started.class, service.start(c, request()));
        }
    }

    private Result finish(Start.Started started, RepairPaymentService.Delivery delivery) throws SQLException {
        var settlement = service.settle(started, delivery);
        try (var c = db.getConnection()) {
            return service.record(c, started, settlement);
        }
    }

    private TransactionState state(UUID tx) throws SQLException {
        try (var c = db.getConnection()) {
            return journal.find(c, tx).orElseThrow().state();
        }
    }

    private String holdReason(UUID tx) throws SQLException {
        try (var c = db.getConnection()) {
            return journal.find(c, tx).orElseThrow().holdReason();
        }
    }

    private long treasuryBalance() throws SQLException {
        try (var c = db.getConnection()) {
            return treasury.find(c, "treasury").orElseThrow().balance();
        }
    }

    private static final class CountingDelivery implements RepairPaymentService.Delivery {
        final AtomicInteger applies = new AtomicInteger();
        boolean online = true;
        RuntimeException failure;

        @Override
        public boolean online() {
            return online;
        }

        @Override
        public String apply() {
            applies.incrementAndGet();
            if (failure != null) {
                throw failure;
            }
            return "SUCCESS";
        }
    }

    /** 의류·악세사리 수리 (EQUIP-REQ-043): 프리미엄 2,000원을 내도 국고에는 할인 전의 절반 1,500원이 들어간다. */
    @Test
    void fixedTreasuryAmountIsCreditedOnlyWhenApplied() throws Exception {
        var request = new Request(player, "equipment-repair", "shktown:shirt", 9, new BigDecimal("2000"), "money", 1_500);
        long before = treasuryBalance();
        payments.next = DebitOutcome.DEBITED;
        try (var c = db.getConnection()) {
            var started = assertInstanceOf(Start.Started.class, service.start(c, request));
            assertEquals(Result.CONFIRMED, finish(started, new CountingDelivery()));
        }
        assertEquals(before + 1_500, treasuryBalance());

        var gone = new CountingDelivery();
        gone.online = false;
        try (var c = db.getConnection()) {
            var started = assertInstanceOf(Start.Started.class, service.start(c, request));
            assertEquals(Result.REFUNDED, finish(started, gone));
        }
        assertEquals(before + 1_500, treasuryBalance(), "환불하면 국고에 들어가지 않는다");
        assertThrows(IllegalArgumentException.class,
                () -> new Request(player, "x", "x", 0, new BigDecimal("2000"), "money", 2_001));
    }

    @Test
    void debitedThenAppliesExactlyOnceAndConfirms() throws Exception {
        payments.next = DebitOutcome.DEBITED;
        var delivery = new CountingDelivery();
        var started = start();

        assertEquals(Result.CONFIRMED, finish(started, delivery));

        assertEquals(1, delivery.applies.get(), "출금 뒤 반영(난수 포함)은 정확히 한 번");
        assertEquals(TransactionState.CONFIRMED, state(started.txId()));
        assertEquals(1, payments.debits.size());
    }

    @Test
    void notDebitedCancelsWithoutApplyingAndAllowsRetry() throws Exception {
        payments.next = DebitOutcome.NOT_DEBITED;
        var delivery = new CountingDelivery();
        var started = start();

        assertEquals(Result.CANCELLED, finish(started, delivery));

        assertEquals(0, delivery.applies.get(), "출금되지 않았다면 장비를 고치면 안 된다");
        assertEquals(TransactionState.CANCELLED, state(started.txId()));
        start();
    }

    @Test
    void unknownDebitIsHeldWithoutApplying() throws Exception {
        payments.next = DebitOutcome.UNKNOWN;
        var delivery = new CountingDelivery();
        var started = start();

        assertEquals(Result.HELD, finish(started, delivery));

        assertEquals(0, delivery.applies.get());
        assertEquals(TransactionState.INTENT, state(started.txId()));
        assertEquals(RepairPaymentService.RECEIPT_UNKNOWN, holdReason(started.txId()));
    }

    @Test
    void playerLeftAfterDebitIsRefundedAndCancelled() throws Exception {
        payments.next = DebitOutcome.DEBITED;
        var delivery = new CountingDelivery();
        delivery.online = false;
        var started = start();

        assertEquals(Result.REFUNDED, finish(started, delivery));

        assertEquals(0, delivery.applies.get(), "나간 플레이어의 장비는 건드리지 않는다");
        assertEquals(TransactionState.CANCELLED, state(started.txId()));
        assertEquals(started.txId().toString(), payments.refunds.get(0).value(), "출금과 같은 영수증을 환불한다");
        assertEquals(1, payments.refunds.size());
        start();
    }

    @Test
    void itemChangedBeforeApplyIsRefundedAndCancelled() throws Exception {
        // 목적: 결제 도중 장비가 옮겨지거나 내구도가 바뀌어도 "돈만 빠지는" 경로가 남지 않는다 (REQ-035).
        service = serviceWith(Map.of(RepairPaymentService.TX_TYPE, new BigDecimal("10")));
        payments.next = DebitOutcome.DEBITED;
        var delivery = new CountingDelivery();
        delivery.failure = new RepairPaymentService.ItemUntouchedException("장비가 확인 때와 다릅니다");
        var started = start();

        assertEquals(Result.REFUNDED, finish(started, delivery));

        assertEquals(1, delivery.applies.get());
        assertEquals(TransactionState.CANCELLED, state(started.txId()));
        assertEquals(1, payments.refunds.size());
        assertEquals(0, treasuryBalance(), "환불된 거래의 돈은 국고에 들어가지 않는다");
        start();
    }

    @Test
    void refundNotConfirmedIsHeldAsRefundFailed() throws Exception {
        payments.next = DebitOutcome.DEBITED;
        payments.refundConfirmed = false;
        var delivery = new CountingDelivery();
        delivery.failure = new RepairPaymentService.ItemUntouchedException("장비가 확인 때와 다릅니다");
        var started = start();

        assertEquals(Result.HELD, finish(started, delivery));

        assertEquals(TransactionState.INTENT, state(started.txId()));
        assertEquals(RepairPaymentService.REFUND_FAILED, holdReason(started.txId()));
        assertEquals(1, payments.refunds.size(), "환불 요청은 한 번만 하고 자동으로 재시도하지 않는다");
    }

    @Test
    void refundExceptionIsHeldAsRefundFailed() throws Exception {
        payments.next = DebitOutcome.DEBITED;
        payments.refundThrows = true;
        var delivery = new CountingDelivery();
        delivery.online = false;
        var started = start();

        assertEquals(Result.HELD, finish(started, delivery));

        assertEquals(RepairPaymentService.REFUND_FAILED, holdReason(started.txId()));
    }

    @Test
    void applyFailureAfterTheItemChangedIsHeldAndNeverRefunded() throws Exception {
        // 목적: 장비를 바꾼 뒤의 실패를 환불하면 수리가 공짜가 된다. 환불하지 않고 구분되는 사유로 보류한다.
        payments.next = DebitOutcome.DEBITED;
        var delivery = new CountingDelivery();
        delivery.failure = new IllegalStateException("저장 실패");
        var started = start();

        assertEquals(Result.HELD, finish(started, delivery));

        assertEquals(1, delivery.applies.get(), "실패해도 다시 굴리거나 반영하지 않는다");
        assertEquals(RepairPaymentService.APPLY_FAILED, holdReason(started.txId()));
        assertEquals(0, payments.refunds.size());
    }

    @Test
    void unfinishedRepairBlocksSecondRequestWithoutDebitingAgain() throws Exception {
        payments.next = DebitOutcome.DEBITED;
        var first = start();

        try (var c = db.getConnection()) {
            assertInstanceOf(Start.Duplicate.class, service.start(c, request()));
        }

        assertEquals(1, payments.debits.size(), "진행 중인 수리는 두 번 출금하지 않는다");
        assertEquals(TransactionState.INTENT, state(first.txId()));
    }

    @Test
    void confirmedRepairFreesTheScopeForTheNextRepair() throws Exception {
        payments.next = DebitOutcome.DEBITED;
        assertEquals(Result.CONFIRMED, finish(start(), new CountingDelivery()));

        start();

        assertEquals(2, payments.debits.size());
    }

    @Test
    void feeIsASinkWhenTreasuryShareHasNoRepairEntry() throws Exception {
        payments.next = DebitOutcome.DEBITED;

        assertEquals(Result.CONFIRMED, finish(start(), new CountingDelivery()));

        assertEquals(0, treasuryBalance(), "수리비는 귀속 비율을 정하기 전까지 국고에 들어가지 않는다");
    }

    @Test
    void configuredShareIsCreditedOnlyForConfirmedRepairs() throws Exception {
        service = serviceWith(Map.of(RepairPaymentService.TX_TYPE, new BigDecimal("10")));
        payments.next = DebitOutcome.DEBITED;
        assertEquals(Result.CONFIRMED, finish(start(), new CountingDelivery()));
        assertEquals(250, treasuryBalance(), "2500원의 10%");

        payments.next = DebitOutcome.NOT_DEBITED;
        assertEquals(Result.CANCELLED, finish(start(), new CountingDelivery()));
        payments.next = DebitOutcome.UNKNOWN;
        assertEquals(Result.HELD, finish(start(), new CountingDelivery()));

        assertEquals(250, treasuryBalance(), "확정되지 않은 거래의 돈은 국고에 들어가지 않는다");
    }

    @Test
    void requestRejectsNonPositiveFee() {
        assertThrows(IllegalArgumentException.class,
                () -> new Request(player, "station", "x", 0, BigDecimal.ZERO, "money"));
    }

    private static final class FakePayments implements ReceiptPayments {
        volatile DebitOutcome next = DebitOutcome.DEBITED;
        final CopyOnWriteArrayList<ReceiptReference> debits = new CopyOnWriteArrayList<>();
        final CopyOnWriteArrayList<ReceiptReference> refunds = new CopyOnWriteArrayList<>();
        volatile boolean refundConfirmed = true;
        volatile boolean refundThrows;

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public DebitResult debit(UUID player, String currency, BigDecimal amount, ReceiptReference reference) {
            debits.add(reference);
            var observed = next == DebitOutcome.DEBITED ? ReceiptState.DEBITED
                    : next == DebitOutcome.NOT_DEBITED ? ReceiptState.MISSING : null;
            return new DebitResult(next, observed, next.name());
        }

        @Override
        public boolean refund(UUID player, String currency, ReceiptReference reference) {
            refunds.add(reference);
            if (refundThrows) {
                throw new IllegalStateException("provider down");
            }
            return refundConfirmed;
        }

        @Override
        public ReceiptLookup lookup(UUID player, String currency, ReceiptReference reference) {
            return new ReceiptLookup(refunds.contains(reference) && refundConfirmed ? ReceiptState.REFUNDED
                    : ReceiptState.UNAVAILABLE, null);
        }
    }
}
