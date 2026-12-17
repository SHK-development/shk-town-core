package kr.shkworld.shktown.service.bank;

import kr.shkworld.shktown.core.bank.TransferRules;
import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitResult;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptLookup;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptReference;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.bank.BankStorage;
import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.service.bank.BankTransferService.Request;
import kr.shkworld.shktown.service.bank.BankTransferService.Resolution;
import kr.shkworld.shktown.service.bank.BankTransferService.Result;
import kr.shkworld.shktown.service.bank.BankTransferService.Settlement;
import kr.shkworld.shktown.service.bank.BankTransferService.Start;
import kr.shkworld.shktown.service.treasury.RevenueSink;
import kr.shkworld.shktown.testsupport.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 송금의 핵심 약속 (bank.md BANK-REQ-005~008): 출금이 확인된 경우에만 입금하고(최대 1회), 입금이 확실히 실패하면 환불하며,
 * 결과를 모르면 다시 입금하지 않고 보류한다. 보내는 사람마다 진행 중 송금은 하나이고, 1일 한도는 진행 중·보류를 센다.
 */
abstract class BankTransferServiceContract {
    abstract DataSource newDatabase() throws Exception;

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final EconomyTransactionRepository journal = new EconomyTransactionRepository();
    private final FakePayments payments = new FakePayments();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T05:00:00Z"));
    private final BankStorage storage = new BankStorage();
    private final InFlightTransactions inFlight = new InFlightTransactions();
    private DataSource db;
    private MoneyLedger ledger;
    private BankTransferService service;
    private final UUID sender = UUID.randomUUID();
    private final UUID receiver = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        EconomySchema.initialize(db);
        storage.initialize(db);
        ledger = new MoneyLedger(db, storage, Runnable::run, Logger.getAnonymousLogger(), clock);
        service = service(RevenueSink.NONE, new TransferRules(1_000_000, 5_000_000, BigDecimal.ZERO, 0, 0));
    }

    private BankTransferService service(RevenueSink revenue, TransferRules rules) {
        return new BankTransferService(journal, payments, inFlight, storage, ledger, revenue, rules, SEOUL, clock,
                UUID::randomUUID);
    }

    private Request request(long amount, long fee) {
        return new Request(sender, "보낸이", receiver, "받는이", amount, fee, "money");
    }

    private Start start(BankTransferService using, Request request) throws SQLException {
        try (var c = db.getConnection()) {
            return using.start(c, request);
        }
    }

    private Start.Started started(long amount) throws SQLException {
        return assertInstanceOf(Start.Started.class, start(service, request(amount, 0)));
    }

    private Result finish(BankTransferService using, Start.Started started, CountingDeposit deposit) throws SQLException {
        var settlement = using.settle(started, deposit, false);
        try (var c = db.getConnection()) {
            return using.record(c, started, settlement);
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

    private List<BankStorage.Entry> entries(UUID player) throws SQLException {
        try (var c = db.getConnection()) {
            return storage.recent(c, player, 50);
        }
    }

    private long sentToday() throws SQLException {
        try (var c = db.getConnection()) {
            return storage.sentOn(c, sender, service.today());
        }
    }

    private static final class CountingDeposit implements BankTransferService.Deposit {
        final AtomicInteger calls = new AtomicInteger();
        boolean succeed = true;
        RuntimeException failure;

        @Override
        public boolean deposit(UUID receiver, long amount) {
            calls.incrementAndGet();
            if (failure != null) {
                throw failure;
            }
            return succeed;
        }
    }

    @Test
    void debitedDepositsOnceConfirmsAndWritesBothLedgerLines() throws Exception {
        var deposit = new CountingDeposit();
        var started = started(50_000);

        assertEquals(Result.CONFIRMED, finish(service, started, deposit));

        assertEquals(1, deposit.calls.get(), "입금은 정확히 한 번");
        assertEquals(TransactionState.CONFIRMED, state(started.txId()));
        assertEquals(new BigDecimal("-50000.00"), entries(sender).getFirst().amount());
        assertEquals("TRANSFER_OUT", entries(sender).getFirst().kind());
        assertEquals("받는이", entries(sender).getFirst().counterpart());
        assertEquals(new BigDecimal("50000.00"), entries(receiver).getFirst().amount());
        assertEquals("TRANSFER_IN", entries(receiver).getFirst().kind());
        assertEquals("보낸이", entries(receiver).getFirst().counterpart());
        assertEquals(50_000, sentToday());
        assertTrue(inFlight.ids().isEmpty(), "끝나면 진행 중 목록에서 빠진다");
    }

    @Test
    void notDebitedCancelsWithoutDepositAndFreesTheLimit() throws Exception {
        payments.next = DebitOutcome.NOT_DEBITED;
        var deposit = new CountingDeposit();
        var started = started(50_000);

        assertEquals(Result.CANCELLED, finish(service, started, deposit));

        assertEquals(0, deposit.calls.get(), "출금되지 않았으면 입금하면 안 된다");
        assertEquals(TransactionState.CANCELLED, state(started.txId()));
        assertTrue(entries(sender).isEmpty() && entries(receiver).isEmpty());
        assertEquals(0, sentToday(), "취소된 송금은 1일 한도에 세지 않는다");
        payments.next = DebitOutcome.DEBITED;
        started(50_000); // 다시 보낼 수 있다
    }

    @Test
    void unknownDebitIsHeldWithoutDepositAndBlocksNextTransfer() throws Exception {
        payments.next = DebitOutcome.UNKNOWN;
        var deposit = new CountingDeposit();
        var started = started(50_000);

        assertEquals(Result.HELD, finish(service, started, deposit));

        assertEquals(0, deposit.calls.get(), "출금 여부를 모르면 입금하지 않는다 (이중 지급 방지)");
        assertEquals(BankTransferService.RECEIPT_UNKNOWN, holdReason(started.txId()));
        assertInstanceOf(Start.Duplicate.class, start(service, request(10, 0)),
                "보류된 송금이 있으면 해소 전까지 새로 보낼 수 없다");
        assertEquals(50_000, sentToday(), "보류 송금도 1일 한도에 센다");
    }

    @Test
    void failedDepositIsRefundedAndCancelled() throws Exception {
        payments.refundTo = ReceiptState.REFUNDED;
        var deposit = new CountingDeposit();
        deposit.succeed = false;
        var started = started(50_000);

        assertEquals(Result.REFUNDED, finish(service, started, deposit));

        assertEquals(1, payments.refunds.get());
        assertEquals(TransactionState.CANCELLED, state(started.txId()));
        assertTrue(entries(sender).isEmpty() && entries(receiver).isEmpty());
        assertEquals(0, sentToday());
    }

    @Test
    void failedDepositWithUnconfirmedRefundIsHeld() throws Exception {
        payments.refundTo = ReceiptState.DEBITED;
        var deposit = new CountingDeposit();
        deposit.succeed = false;
        var started = started(50_000);

        assertEquals(Result.HELD, finish(service, started, deposit));

        assertEquals(BankTransferService.REFUND_FAILED, holdReason(started.txId()));
    }

    @Test
    void depositExceptionIsHeldBecauseItMayHaveHappened() throws Exception {
        var deposit = new CountingDeposit();
        deposit.failure = new IllegalStateException("provider down");
        var started = started(50_000);

        assertEquals(Result.HELD, finish(service, started, deposit));

        assertEquals(BankTransferService.DEPOSIT_UNKNOWN, holdReason(started.txId()));
        assertEquals(0, payments.refunds.get(), "입금됐을 수 있으면 환불하지 않는다");
    }

    @Test
    void dailyLimitCountsConfirmedAndRefusalLeavesNothing() throws Exception {
        for (int i = 0; i < 4; i++) {
            finish(service, started(1_000_000), new CountingDeposit());
        }
        finish(service, started(500_000), new CountingDeposit());
        int debitsBefore = payments.debits.size();

        var refused = assertInstanceOf(Start.Refused.class, start(service, request(500_001, 0)));

        assertEquals(TransferRules.Refusal.OVER_DAY, refused.refusal());
        assertEquals(4_500_000, refused.sentToday());
        assertEquals(debitsBefore, payments.debits.size(), "거절이면 출금하지 않는다");
        assertTrue(inFlight.ids().isEmpty());
        started(500_000); // 거절은 거래 행을 남기지 않아 바로 다시 보낼 수 있다
    }

    @Test
    void limitResetsOnTheNextSeoulDay() throws Exception {
        for (int i = 0; i < 5; i++) {
            finish(service, started(1_000_000), new CountingDeposit());
        }
        assertInstanceOf(Start.Refused.class, start(service, request(1, 0)));

        clock.advance(java.time.Duration.ofHours(10)); // 05:00Z → 15:00Z = 서울 12-18 00:00

        started(1_000_000);
    }

    @Test
    void feeIsDebitedWithAmountAndGoesToTreasury() throws Exception {
        var treasury = new kr.shkworld.shktown.persistence.treasury.TreasuryStorage();
        treasury.initialize(db);
        var share = new kr.shkworld.shktown.core.treasury.RevenueShare(
                Map.of(BankTransferService.FEE_SOURCE, new BigDecimal("100")));
        var paid = service(new kr.shkworld.shktown.service.treasury.TreasuryRevenueSink(treasury, share),
                new TransferRules(1_000_000, 5_000_000, BigDecimal.ONE, 100, 0));
        var request = request(50_000, paid.rules().fee(50_000));
        var started = assertInstanceOf(Start.Started.class, start(paid, request));

        assertEquals(Result.CONFIRMED, finish(paid, started, new CountingDeposit()));

        assertEquals(new BigDecimal("50500"), payments.amounts.getFirst(), "수수료는 보내는 사람이 낸다");
        assertEquals(new BigDecimal("-50500.00"), entries(sender).getFirst().amount());
        assertEquals(new BigDecimal("50000.00"), entries(receiver).getFirst().amount(), "받는 금액은 입력 금액 그대로");
        try (var c = db.getConnection()) {
            assertEquals(500, treasury.find(c, "treasury").orElseThrow().balance());
        }
    }

    @Test
    void adminConfirmsHeldTransferWithoutDepositingAgain() throws Exception {
        payments.next = DebitOutcome.UNKNOWN;
        var started = started(50_000);
        finish(service, started, new CountingDeposit());
        var admin = UUID.randomUUID();

        Resolution first;
        Resolution second;
        try (var c = db.getConnection()) {
            first = service.resolveDeposited(c, started.txId(), admin, "MeowEco 감사 기록에서 입금 확인");
            second = service.resolveDeposited(c, started.txId(), admin, "다시");
        }

        assertEquals(Resolution.DONE, first);
        assertEquals(Resolution.NOT_PENDING, second, "두 번 확정하지 않는다");
        assertEquals(TransactionState.CONFIRMED, state(started.txId()));
        assertEquals("보낸이", entries(receiver).getFirst().counterpart(), "보낸 사람 이름은 거래 params에서 읽는다");
        assertEquals(1, entries(sender).size());
    }

    @Test
    void adminRefundClosesOnlyWhenRefundIsObserved() throws Exception {
        payments.next = DebitOutcome.UNKNOWN;
        var started = started(50_000);
        finish(service, started, new CountingDeposit());

        payments.refundTo = ReceiptState.DEBITED;
        try (var c = db.getConnection()) {
            assertEquals(Resolution.REFUND_UNCONFIRMED, service.resolveRefund(c, started.txId(), null, "환불 시도"));
        }
        assertEquals(TransactionState.INTENT, state(started.txId()));

        payments.refundTo = ReceiptState.REFUNDED;
        try (var c = db.getConnection()) {
            assertEquals(Resolution.DONE, service.resolveRefund(c, started.txId(), null, "환불 확인"));
        }
        assertEquals(TransactionState.CANCELLED, state(started.txId()));
        assertEquals(0, sentToday());
    }

    @Test
    void depositResolutionDuringRefundIsRefused() throws Exception {
        payments.next = DebitOutcome.UNKNOWN;
        var started = started(50_000);
        finish(service, started, new CountingDeposit());
        var during = new java.util.concurrent.atomic.AtomicReference<Resolution>();
        payments.duringRefund = () -> {
            try (var other = db.getConnection()) {
                during.set(service.resolveDeposited(other, started.txId(), null, "동시에 입금 확인"));
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
        };

        Resolution refund;
        try (var c = db.getConnection()) {
            refund = service.resolveRefund(c, started.txId(), null, "환불");
        }

        assertEquals(Resolution.IN_FLIGHT, during.get(), "환불 해소 중에는 입금 확인 해소가 들어오지 못한다");
        assertEquals(Resolution.DONE, refund);
        assertEquals(TransactionState.CANCELLED, state(started.txId()), "확정되지 않고 취소로 끝난다");
        assertTrue(inFlight.ids().isEmpty(), "해소가 끝나면 진행 표시를 지운다");
    }

    @Test
    void concurrentConfirmsFromOneSenderStartOnlyOneTransfer() throws Exception {
        int threads = 8;
        var pool = Executors.newFixedThreadPool(threads);
        var ready = new CountDownLatch(threads);
        var go = new CountDownLatch(1);
        var futures = new ArrayList<Future<Start>>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return start(service, request(10_000, 0));
                }));
            }
            ready.await();
            go.countDown();
            int startedCount = 0;
            for (var future : futures) {
                var start = future.get(30, TimeUnit.SECONDS);
                if (start instanceof Start.Started) {
                    startedCount++;
                } else {
                    assertInstanceOf(Start.Duplicate.class, start);
                }
            }
            assertEquals(1, startedCount, "같은 사람의 동시 확인은 한 건만 시작한다");
            assertEquals(1, payments.debits.size(), "출금도 한 번");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentTransfersToOneReceiverKeepLedgerBalanceExact() throws Exception {
        int senders = 6;
        // 받는 사람의 장부 기준을 먼저 잡는다 (기준이 있어야 장부상 잔액이 움직인다).
        JdbcTransaction.run(db, c -> storage.reconcile(c, receiver, new BigDecimal("1000.00"), clock.instant(), "base", 0));
        var pool = Executors.newFixedThreadPool(senders);
        var go = new CountDownLatch(1);
        var futures = new ArrayList<Future<Result>>();
        try {
            for (int i = 0; i < senders; i++) {
                var from = UUID.randomUUID();
                futures.add(pool.submit(() -> {
                    go.await();
                    Start.Started started;
                    try (var c = db.getConnection()) {
                        started = assertInstanceOf(Start.Started.class,
                                service.start(c, new Request(from, "s", receiver, "받는이", 7_000, 0, "money")));
                    }
                    return finish(service, started, new CountingDeposit());
                }));
            }
            go.countDown();
            for (var future : futures) {
                assertEquals(Result.CONFIRMED, future.get(30, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
        // 실제 잔액이 1000 + 6 × 7000이면 기타 입출금이 생기지 않아야 한다.
        var other = JdbcTransaction.run(db, c -> storage.reconcile(c, receiver, new BigDecimal("43000.00"),
                clock.instant().plusSeconds(60), "check", 1));
        assertEquals(0, other.orElseThrow().signum(), "동시 입금 뒤에도 장부상 잔액이 정확하다");
    }

    /** 출금 결과를 정해 두는 가짜 Provider. 환불 뒤 조회는 refundTo 상태를 돌려준다. */
    static final class FakePayments implements ReceiptPayments {
        volatile DebitOutcome next = DebitOutcome.DEBITED;
        volatile ReceiptState refundTo = ReceiptState.REFUNDED;
        /** 환불 도중에 할 일 (동시 해소 시험). */
        volatile Runnable duringRefund = () -> { };
        final CopyOnWriteArrayList<ReceiptReference> debits = new CopyOnWriteArrayList<>();
        final CopyOnWriteArrayList<BigDecimal> amounts = new CopyOnWriteArrayList<>();
        final AtomicInteger refunds = new AtomicInteger();
        final Set<ReceiptReference> refunded = ConcurrentHashMap.newKeySet();

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public DebitResult debit(UUID player, String currency, BigDecimal amount, ReceiptReference reference) {
            throw new AssertionError("송금은 debitTransfer를 써야 한다 (송금할 수 없는 자금 제외)");
        }

        @Override
        public DebitResult debitTransfer(UUID player, String currency, BigDecimal amount, ReceiptReference reference) {
            debits.add(reference);
            amounts.add(amount);
            var observed = next == DebitOutcome.DEBITED ? ReceiptState.DEBITED
                    : next == DebitOutcome.NOT_DEBITED ? ReceiptState.MISSING : null;
            return new DebitResult(next, observed, next.name());
        }

        @Override
        public boolean refund(UUID player, String currency, ReceiptReference reference) {
            refunds.incrementAndGet();
            duringRefund.run();
            if (refundTo == ReceiptState.REFUNDED) {
                refunded.add(reference);
            }
            return refundTo == ReceiptState.REFUNDED;
        }

        @Override
        public ReceiptLookup lookup(UUID player, String currency, ReceiptReference reference) {
            return new ReceiptLookup(refunded.contains(reference) ? ReceiptState.REFUNDED : ReceiptState.DEBITED, null);
        }
    }
}
