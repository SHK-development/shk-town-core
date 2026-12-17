package kr.shkworld.shktown.service.medical;

import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.core.economy.Actor;
import kr.shkworld.shktown.core.economy.EconomyTypes.ActorType;
import kr.shkworld.shktown.core.economy.EconomyTypes.Change;
import kr.shkworld.shktown.core.economy.EconomyTypes.Event;
import kr.shkworld.shktown.core.economy.EconomyTypes.NewTransaction;
import kr.shkworld.shktown.core.economy.EconomyTypes.Outcome;
import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionRow;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitResult;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptLookup;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptReference;
import kr.shkworld.shktown.core.medical.MedicalFees;
import kr.shkworld.shktown.core.medical.RescueRecovery;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.service.economy.TransactionRecoveryService;
import kr.shkworld.shktown.service.medical.RescuePaymentService.Escrow;
import kr.shkworld.shktown.service.medical.RescuePaymentService.PayoutResult;
import kr.shkworld.shktown.service.medical.RescuePaymentService.Prepay;
import kr.shkworld.shktown.service.medical.RescuePaymentService.Result;
import kr.shkworld.shktown.testsupport.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 119 선결제의 돈 약속 (medical.md MEDICAL-REQ-001·002·006~008·011, 개발자 결정 2026-12-17 A안):
 * 대상이 먼저 내고 부족하면 신고자가 낸다. 보관한 선결제는 한 번만 돌려주거나(실패 종료) 한 번만 나눈다(구조 성공).
 * 환불이 확인되지 않거나 지급 결과를 모르면 보류한다. 서버가 꺼진 뒤에는 지급을 시작하지 않은 것만 환불한다.
 */
abstract class RescuePaymentServiceContract {
    abstract DataSource newDatabase() throws Exception;

    private static final String MONEY = "money";
    private static final long FEE = 30_000;
    private static final MedicalFees.Split SPLIT = MedicalFees.DRAFT.rescue();

    private final EconomyTransactionRepository journal = new EconomyTransactionRepository();
    private final FakePayments payments = new FakePayments();
    private final InFlightTransactions inFlight = new InFlightTransactions();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T05:00:00Z"));
    private final Map<UUID, AtomicInteger> treasuryDeposits = new ConcurrentHashMap<>();
    private final List<String> ledgerLines = new CopyOnWriteArrayList<>();
    private final UUID target = UUID.randomUUID();
    private final UUID reporter = UUID.randomUUID();
    private final UUID medic = UUID.randomUUID();
    private DataSource db;
    private RescuePaymentService service;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        EconomySchema.initialize(db);
        service = new RescuePaymentService(journal, payments, inFlight,
                (c, tx, amount, now) -> treasuryDeposits.computeIfAbsent(tx, k -> new AtomicInteger()).addAndGet((int) amount),
                (c, player, kind, amount, counterpart, ref) -> ledgerLines.add(line(player, kind, amount.longValueExact())),
                clock, UUID::randomUUID);
    }

    private static String line(UUID player, LedgerKind kind, long amount) {
        return player + " " + kind + " " + amount;
    }

    private Prepay prepay() throws SQLException {
        try (var c = db.getConnection()) {
            return service.prepay(c, target, reporter, FEE, MONEY);
        }
    }

    private Escrow escrowed() throws SQLException {
        return assertInstanceOf(Prepay.Paid.class, prepay()).escrow();
    }

    private Result refund(Escrow escrow) throws SQLException {
        try (var c = db.getConnection()) {
            return service.refund(c, escrow, "test");
        }
    }

    private TransactionRow row(UUID tx) throws SQLException {
        try (var c = db.getConnection()) {
            return journal.find(c, tx).orElseThrow();
        }
    }

    private RescuePaymentService.RecoveryReport recover() throws SQLException {
        clock.advance(Duration.ofMinutes(1)); // "다음 기동": 이전 프로세스가 만든 거래
        try (var c = db.getConnection()) {
            return service.recover(c, clock.instant());
        }
    }

    private Result rescue(Escrow escrow, PayoutResult result) throws SQLException {
        Escrow paying;
        try (var c = db.getConnection()) {
            paying = service.beginPayout(c, escrow, medic).orElseThrow();
        }
        try (var c = db.getConnection()) {
            return service.finishPayout(c, paying, medic, SPLIT, result);
        }
    }

    @Test
    void treatmentFeesAreHeldAsTheirOwnTypeBesideAnOpenRescue() throws Exception {
        payments.balances.put(target, 50_000L);
        var refs = new CopyOnWriteArrayList<String>();
        var treatment = new RescuePaymentService(RescuePaymentService.Service.TREATMENT, journal, payments, inFlight,
                (c, tx, amount, now) -> treasuryDeposits.computeIfAbsent(tx, k -> new AtomicInteger()).addAndGet((int) amount),
                (c, player, kind, amount, counterpart, ref) -> refs.add(counterpart + " " + ref.substring(0, ref.indexOf(':'))),
                clock, UUID::randomUUID);
        var rescue = escrowed();

        Escrow treated;
        try (var c = db.getConnection()) {
            treated = assertInstanceOf(Prepay.Paid.class, treatment.prepay(c, target, target, 5_000, MONEY)).escrow();
        }

        assertEquals(RescuePaymentService.TREATMENT_TX_TYPE, row(treated.txId()).txType());
        assertEquals(List.of("의료청 치료 treatment"), refs);
        assertEquals(List.of(target, target), payments.debited, "응급구조와 치료가 따로 출금·보관된다");
        var report = recover(); // 각 서비스는 자기 유형만 복구한다
        assertEquals(1, report.examined(), "응급구조 복구는 치료 거래를 보지 않는다: " + report);
        assertEquals(TransactionState.INTENT, row(treated.txId()).state());
        assertNotEquals(TransactionState.INTENT, row(rescue.txId()).state());
    }

    @Test
    void targetPaysFirstAndTheMoneyStaysHeldOpen() throws Exception {
        payments.balances.put(target, 50_000L);
        payments.balances.put(reporter, 50_000L);

        var escrow = escrowed();

        assertEquals(target, escrow.payer());
        var row = row(escrow.txId());
        assertEquals(TransactionState.INTENT, row.state(), "구조가 끝날 때까지 보관");
        assertNull(row.holdReason());
        assertEquals(List.of(target), payments.debited);
        assertEquals(List.of(line(target, LedgerKind.MEDICAL_FEE, -FEE)), ledgerLines,
                "출금과 같은 순간 장부에 써서 기타 입출금으로 잡히지 않는다");
        assertFalse(inFlight.contains(escrow.txId()), "보관 중에는 진행 중 등록을 하지 않는다 (안전 종료를 막지 않음)");
    }

    @Test
    void reporterPaysWhenTargetIsShort() throws Exception {
        payments.balances.put(target, 29_999L);
        payments.balances.put(reporter, 30_000L);

        assertEquals(reporter, escrowed().payer());
    }

    @Test
    void nobodyWithEnoughMoneyMeansNoChargeAndNoRecord() throws Exception {
        payments.balances.put(target, 1_000L);
        payments.balances.put(reporter, 1_000L);

        assertInstanceOf(Prepay.Insufficient.class, prepay());
        assertTrue(payments.debited.isEmpty());
        try (var c = db.getConnection()) {
            assertTrue(journal.findOpen(c, RescuePaymentService.TX_TYPE, clock.instant().plusSeconds(60), 10).isEmpty());
        }
    }

    @Test
    void debitRefusedClosesTheRecordAsCancelled() throws Exception {
        payments.balances.put(target, 50_000L);
        payments.nextDebit = DebitOutcome.NOT_DEBITED;

        assertInstanceOf(Prepay.Insufficient.class, prepay());
        try (var c = db.getConnection()) {
            assertTrue(journal.findOpen(c, RescuePaymentService.TX_TYPE, clock.instant().plusSeconds(1), 10).isEmpty());
        }
        assertTrue(ledgerLines.isEmpty());
    }

    @Test
    void unknownDebitIsHeldAndTheCallDoesNotOpen() throws Exception {
        payments.balances.put(target, 50_000L);
        payments.nextDebit = DebitOutcome.UNKNOWN;

        var unknown = assertInstanceOf(Prepay.Unknown.class, prepay());

        assertEquals(RescuePaymentService.HOLD_RECEIPT_UNKNOWN, row(unknown.txId()).holdReason());
        assertTrue(ledgerLines.isEmpty());
    }

    @Test
    void failedEndRefundsThePayerOnce() throws Exception {
        payments.balances.put(target, 10_000L);
        payments.balances.put(reporter, 50_000L);
        var escrow = escrowed();

        assertEquals(Result.REFUNDED, refund(escrow));
        assertEquals(Result.NOT_OPEN, refund(escrow), "같은 선결제를 다시 돌려주지 않는다");

        assertEquals(1, payments.refunds.get());
        assertEquals(TransactionState.CANCELLED, row(escrow.txId()).state());
        assertEquals(List.of(line(reporter, LedgerKind.MEDICAL_FEE, -FEE), line(reporter, LedgerKind.MEDICAL_FEE, FEE)),
                ledgerLines, "낸 사람(신고자)에게 돌려준다");
        assertFalse(inFlight.contains(escrow.txId()));
    }

    @Test
    void concurrentRefundsMoveMoneyOnce() throws Exception {
        payments.balances.put(target, 50_000L);
        var escrow = escrowed();
        var gate = new CountDownLatch(1);
        payments.duringRefund = () -> {
            try {
                gate.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        var pool = Executors.newFixedThreadPool(4);
        try {
            var results = new ArrayList<java.util.concurrent.Future<Result>>();
            for (int i = 0; i < 4; i++) {
                results.add(pool.submit(() -> refund(escrow)));
            }
            Thread.sleep(200);
            gate.countDown();
            int refunded = 0;
            for (var future : results) {
                if (future.get(10, TimeUnit.SECONDS) == Result.REFUNDED) {
                    refunded++;
                }
            }
            assertEquals(1, refunded);
            assertEquals(1, payments.refunds.get(), "환불 호출 자체가 한 번");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void unconfirmedRefundIsHeldForAnAdmin() throws Exception {
        payments.balances.put(target, 50_000L);
        var escrow = escrowed();
        payments.refundWorks = false;

        assertEquals(Result.HELD, refund(escrow));

        assertEquals(RescuePaymentService.HOLD_REFUND_FAILED, row(escrow.txId()).holdReason());
        assertEquals(1, ledgerLines.size(), "돌려주지 못했으니 환불 줄을 쓰지 않는다");
        var report = recover();
        assertEquals(0, report.refunded(), "보류된 것은 기동 복구가 건드리지 않는다 (관리자 확인)");
        assertEquals(1, payments.refunds.get());
    }

    @Test
    void successfulRescueSplitsTheFeeOnceAndRefundsNothing() throws Exception {
        payments.balances.put(target, 50_000L);
        var escrow = escrowed();

        assertEquals(Result.CONFIRMED, rescue(escrow, new PayoutResult.Deposited()));

        assertEquals(TransactionState.CONFIRMED, row(escrow.txId()).state());
        assertEquals(SPLIT.treasury(), treasuryDeposits.get(escrow.txId()).get(), "중앙 국고 25,000");
        assertTrue(ledgerLines.contains(line(medic, LedgerKind.MEDICAL_SHARE, SPLIT.medic())), "구급대원 5,000");
        assertEquals(0, payments.refunds.get());
        assertEquals(Result.NOT_OPEN, refund(escrow), "확정된 선결제는 돌려주지 않는다");
        assertEquals(0, payments.refunds.get());
    }

    @Test
    void refundIsRefusedOncePayoutHasStarted() throws Exception {
        payments.balances.put(target, 50_000L);
        var escrow = escrowed();
        try (var c = db.getConnection()) {
            assertTrue(service.beginPayout(c, escrow, medic).isPresent());
        }

        assertEquals(Result.NOT_OPEN, refund(escrow), "지급을 시작했으면 환불하지 않는다 (이중 지급 방지)");
        assertEquals(0, payments.refunds.get());
    }

    @Test
    void payoutFailureOrUnknownIsHeld() throws Exception {
        payments.balances.put(target, 100_000L);
        var failed = escrowed();
        assertEquals(Result.HELD, rescue(failed, new PayoutResult.Failed()));
        assertEquals(RescuePaymentService.HOLD_PAYOUT_FAILED, row(failed.txId()).holdReason());

        var otherTarget = UUID.randomUUID();
        payments.balances.put(otherTarget, 100_000L);
        Escrow unknown;
        try (var c = db.getConnection()) {
            unknown = assertInstanceOf(Prepay.Paid.class, service.prepay(c, otherTarget, otherTarget, FEE, MONEY)).escrow();
        }
        assertEquals(Result.HELD, rescue(unknown, new PayoutResult.Unknown("timeout")));
        assertEquals(RescuePaymentService.HOLD_PAYOUT_UNKNOWN, row(unknown.txId()).holdReason());
        assertTrue(treasuryDeposits.isEmpty(), "확정 전에는 국고에 넣지 않는다");
    }

    @Test
    void startupRecoveryRefundsLeftoverPrepayments() throws Exception {
        payments.balances.put(target, 50_000L);
        var escrow = escrowed(); // 서버가 이 상태에서 꺼졌다

        var report = recover();

        assertEquals(1, report.refunded());
        assertEquals(TransactionState.CANCELLED, row(escrow.txId()).state());
        assertEquals(1, payments.refunds.get());
        assertEquals(line(target, LedgerKind.MEDICAL_FEE, FEE), ledgerLines.getLast());
        assertEquals(0, recover().examined(), "두 번째 기동에는 할 일이 없다 (멱등)");
    }

    @Test
    void startupRecoveryHoldsAStartedPayout() throws Exception {
        payments.balances.put(target, 50_000L);
        var escrow = escrowed();
        try (var c = db.getConnection()) {
            service.beginPayout(c, escrow, medic).orElseThrow();
        }
        inFlight.release(escrow.txId()); // 프로세스가 죽었다

        var report = recover();

        assertEquals(1, report.held());
        assertEquals(RescueRecovery.HOLD_PAYOUT_UNKNOWN, row(escrow.txId()).holdReason());
        assertEquals(0, payments.refunds.get());
    }

    @Test
    void crashBetweenDebitAndItsRecordIsRefundedWithoutALedgerRefundLine() throws Exception {
        // INTENT만 기록된 뒤 출금되고 꺼졌다: 출금 줄을 쓰지 못했으니 환불 줄도 쓰지 않는다
        var tx = UUID.randomUUID();
        try (var c = db.getConnection()) {
            JdbcTransaction.run(c, x -> journal.begin(x, new NewTransaction(tx, RescuePaymentService.TX_TYPE, target,
                    target.toString(), MONEY, BigDecimal.valueOf(FEE), "{}"),
                    new Event("INTENT", ActorType.PLAYER, target, Outcome.OK, null, null, null, null), clock.instant()));
        }
        payments.receipts.put(ReceiptReference.of(tx), ReceiptState.DEBITED);

        assertEquals(1, recover().refunded());
        assertEquals(TransactionState.CANCELLED, row(tx).state());
        assertTrue(ledgerLines.isEmpty());
    }

    @Test
    void recoveryDoesNothingWhileTheProviderIsDown() throws Exception {
        payments.balances.put(target, 50_000L);
        var escrow = escrowed();
        payments.up = false;

        var report = recover();

        assertFalse(report.ran(), "복구하지 못했다고 알려야 Provider가 돌아온 뒤 다시 한다");
        assertEquals(0, report.examined());
        assertEquals(TransactionState.INTENT, row(escrow.txId()).state());
    }

    @Test
    void aHeldPrepaymentDoesNotBlockTheNextCallForTheSameTarget() throws Exception {
        // QA F1: 보류 행은 해소될 때까지 미종료라 중복 방지 키를 쥐고 있다. 그동안 같은 대상이 119를 못 부르면 사망으로 이어진다
        payments.balances.put(target, 100_000L);
        var first = escrowed();
        payments.refundWorks = false;
        assertEquals(Result.HELD, refund(first));
        payments.refundWorks = true;

        var second = escrowed();

        assertNotEquals(first.txId(), second.txId());
        assertEquals(RescuePaymentService.afterHeld(target, first.txId()), row(second.txId()).scopeKey());
        assertInstanceOf(Prepay.Busy.class, prepay(), "보류되지 않은 미종료 선결제는 여전히 한 건만");

        payments.refundWorks = false;
        assertEquals(Result.HELD, refund(second));
        payments.refundWorks = true;
        var third = escrowed();
        assertEquals(Result.REFUNDED, refund(third), "연속 보류도 건너뛴다");
        assertEquals(RescuePaymentService.HOLD_REFUND_FAILED, row(first.txId()).holdReason(), "보류 행은 관리자 해소 대기 그대로");
    }

    @Test
    void tooManyHeldPrepaymentsInARowMeanBusy() throws Exception {
        // QA 권장(0301712): 연속 보류는 MAX_HELD_SKIPS - 1개까지 건너뛰고, 그만큼 쌓이면 관리자 해소가 밀린 것으로 본다
        payments.balances.put(target, 1_000_000L);
        for (int held = 0; held < RescuePaymentService.MAX_HELD_SKIPS - 1; held++) {
            var escrow = escrowed();
            payments.refundWorks = false;
            assertEquals(Result.HELD, refund(escrow));
            payments.refundWorks = true;
        }
        var last = escrowed(); // 보류 7개를 건너뛰고 여덟 번째 행
        payments.refundWorks = false;
        assertEquals(Result.HELD, refund(last));
        payments.refundWorks = true;

        assertInstanceOf(Prepay.Busy.class, prepay(), "보류 8개가 이어지면 더 건너뛰지 않는다");
    }

    @Test
    void oneFailingRowDoesNotStopStartupRecovery() throws Exception {
        // QA F2: 다른 처리가 복구 중인 행을 먼저 보류하면 결과 기록이 예외를 낸다. 나머지 행은 계속 복구해야 한다
        var other = UUID.randomUUID();
        payments.balances.put(target, 50_000L);
        payments.balances.put(other, 50_000L);
        var a = escrowed();
        Escrow b;
        try (var c = db.getConnection()) {
            b = assertInstanceOf(Prepay.Paid.class, service.prepay(c, other, other, FEE, MONEY)).escrow();
        }
        var errors = new CopyOnWriteArrayList<UUID>();
        service.onRecoveryFailure((tx, e) -> errors.add(tx));
        var heldOnce = new AtomicBoolean();
        payments.duringRefund = () -> {
            if (heldOnce.compareAndSet(false, true)) {
                try (var c = db.getConnection()) {
                    JdbcTransaction.run(c, x -> journal.transition(x, a.txId(), a.seq(), new Change.Hold("TEST"),
                            Event.system("HELD", Outcome.UNKNOWN, null, "test"), clock.instant()));
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            }
        };

        var report = recover();

        assertTrue(report.ran());
        assertEquals(2, report.examined());
        assertEquals(1, report.failed());
        assertEquals(1, report.refunded());
        assertEquals(List.of(a.txId()), errors);
        assertEquals(TransactionState.CANCELLED, row(b.txId()).state(), "나머지 행은 계속 복구");
        assertEquals("TEST", row(a.txId()).holdReason(), "먼저 보류한 쪽을 덮어쓰지 않는다");
    }

    @Test
    void recoveryLeavesThisProcessesCallsAlone() throws Exception {
        payments.balances.put(target, 50_000L);
        var escrow = escrowed();
        try (var c = db.getConnection()) {
            assertEquals(0, service.recover(c, clock.instant().minusSeconds(1)).examined(), "기동 뒤에 연 신고");
        }
        assertEquals(TransactionState.INTENT, row(escrow.txId()).state());
    }

    @Test
    void sweepAndAdminLeaveAnOpenPrepaymentAlone() throws Exception {
        payments.balances.put(target, 50_000L);
        var escrow = escrowed();
        clock.advance(Duration.ofHours(1)); // 자동 점검의 "오래됨" 기준을 한참 넘긴다
        var recovery = new TransactionRecoveryService(db, journal, payments, inFlight, clock);

        recovery.sweep();
        var check = recovery.review(Actor.console(), Actor.Capability.RESOLVE, escrow.txId(), "test");

        var row = row(escrow.txId());
        assertNull(row.holdReason(), "자동 점검이 보관 중인 선결제를 보류하지 않는다");
        assertEquals(TransactionState.INTENT, row.state());
        assertInstanceOf(TransactionRecoveryService.Check.Refused.class, check, "보류 전에는 관리자 해소를 받지 않는다");
        assertEquals(Result.REFUNDED, refund(escrow), "보관은 그대로 이어진다");
    }

    static final class FakePayments implements ReceiptPayments {
        final Map<UUID, Long> balances = new ConcurrentHashMap<>();
        final Map<ReceiptReference, ReceiptState> receipts = new ConcurrentHashMap<>();
        final List<UUID> debited = new CopyOnWriteArrayList<>();
        final AtomicInteger refunds = new AtomicInteger();
        volatile DebitOutcome nextDebit = DebitOutcome.DEBITED;
        volatile boolean refundWorks = true;
        volatile boolean up = true;
        volatile Runnable duringRefund = () -> { };

        @Override
        public boolean available() {
            return up;
        }

        @Override
        public java.util.Optional<BigDecimal> balance(UUID player, String currency) {
            var value = balances.get(player);
            return value == null ? java.util.Optional.empty() : java.util.Optional.of(BigDecimal.valueOf(value));
        }

        @Override
        public DebitResult debit(UUID player, String currency, BigDecimal amount, ReceiptReference reference) {
            debited.add(player);
            if (nextDebit == DebitOutcome.DEBITED) {
                receipts.put(reference, ReceiptState.DEBITED);
                return new DebitResult(DebitOutcome.DEBITED, ReceiptState.DEBITED, "ok");
            }
            return new DebitResult(nextDebit, nextDebit == DebitOutcome.NOT_DEBITED ? ReceiptState.MISSING : null,
                    nextDebit.name());
        }

        @Override
        public boolean refund(UUID player, String currency, ReceiptReference reference) {
            refunds.incrementAndGet();
            duringRefund.run();
            if (refundWorks && receipts.get(reference) == ReceiptState.DEBITED) {
                receipts.put(reference, ReceiptState.REFUNDED);
                return true;
            }
            return false;
        }

        @Override
        public ReceiptLookup lookup(UUID player, String currency, ReceiptReference reference) {
            if (!up) {
                return new ReceiptLookup(ReceiptState.UNAVAILABLE, "down");
            }
            return new ReceiptLookup(receipts.getOrDefault(reference, ReceiptState.MISSING), null);
        }
    }
}
