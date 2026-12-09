package kr.shkworld.shktown.service.economy;

import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitResult;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptLookup;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptReference;
import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.service.economy.ItemPurchaseService.Request;
import kr.shkworld.shktown.service.economy.ItemPurchaseService.Result;
import kr.shkworld.shktown.service.economy.ItemPurchaseService.Start;
import kr.shkworld.shktown.testsupport.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 아이템 구매 Journal의 핵심 약속: 출금이 확인된 경우에만 지급하고(지급은 최대 1회), 출금 여부를 알 수 없으면 지급 없이
 * 보류하며, 같은 구매의 진행 중 요청은 두 번 출금하지 않는다.
 */
abstract class ItemPurchaseServiceContract {
    abstract DataSource newDatabase() throws Exception;

    private final EconomyTransactionRepository journal = new EconomyTransactionRepository();
    private final FakePayments payments = new FakePayments();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T05:00:00Z"));
    private final ItemPurchaseService service = new ItemPurchaseService(journal, payments, new InFlightTransactions(),
            clock, UUID::randomUUID);
    private DataSource db;
    private final UUID player = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        EconomySchema.initialize(db);
    }

    private Request request() {
        return new Request(player, "tool:shktown:logging_axe", "shktown:logging_axe", 1, new BigDecimal("3000"), "money");
    }

    private Start.Started start() throws SQLException {
        try (var c = db.getConnection()) {
            return assertInstanceOf(Start.Started.class, service.start(c, request()));
        }
    }

    private Result finish(Start.Started started, ItemPurchaseService.Delivery delivery) throws SQLException {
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

    private static final class CountingDelivery implements ItemPurchaseService.Delivery {
        final AtomicInteger gives = new AtomicInteger();
        boolean online = true;
        RuntimeException failure;

        @Override
        public boolean online() {
            return online;
        }

        @Override
        public void give() {
            gives.incrementAndGet();
            if (failure != null) {
                throw failure;
            }
        }
    }

    @Test
    void debitedThenGivesExactlyOnceAndConfirms() throws Exception {
        payments.next = DebitOutcome.DEBITED;
        var delivery = new CountingDelivery();
        var started = start();

        assertEquals(Result.CONFIRMED, finish(started, delivery));

        assertEquals(1, delivery.gives.get(), "출금 뒤 지급은 정확히 한 번");
        assertEquals(TransactionState.CONFIRMED, state(started.txId()));
    }

    @Test
    void notDebitedCancelsWithoutGivingAndAllowsRetry() throws Exception {
        payments.next = DebitOutcome.NOT_DEBITED;
        var delivery = new CountingDelivery();
        var started = start();

        assertEquals(Result.CANCELLED, finish(started, delivery));

        assertEquals(0, delivery.gives.get(), "출금되지 않았다면 아이템을 주면 안 된다");
        assertEquals(TransactionState.CANCELLED, state(started.txId()));
        start(); // 취소된 구매는 다시 요청할 수 있다
    }

    @Test
    void unknownDebitIsHeldWithoutGiving() throws Exception {
        payments.next = DebitOutcome.UNKNOWN;
        var delivery = new CountingDelivery();
        var started = start();

        assertEquals(Result.HELD, finish(started, delivery));

        assertEquals(0, delivery.gives.get(), "출금 여부를 모르면 지급하지 않고 보류한다 (복제 방지)");
        assertEquals(TransactionState.INTENT, state(started.txId()));
        assertEquals(ItemPurchaseService.RECEIPT_UNKNOWN, holdReason(started.txId()));
    }

    @Test
    void playerLeftAfterDebitIsHeldForAdmin() throws Exception {
        payments.next = DebitOutcome.DEBITED;
        var delivery = new CountingDelivery();
        delivery.online = false;
        var started = start();

        assertEquals(Result.HELD, finish(started, delivery));

        assertEquals(0, delivery.gives.get());
        assertEquals(ItemPurchaseService.PLAYER_OFFLINE_AFTER_DEBIT, holdReason(started.txId()));
    }

    @Test
    void giveFailureAfterDebitIsHeldNotRetried() throws Exception {
        payments.next = DebitOutcome.DEBITED;
        var delivery = new CountingDelivery();
        delivery.failure = new IllegalStateException("저장 실패");
        var started = start();

        assertEquals(Result.HELD, finish(started, delivery));

        assertEquals(1, delivery.gives.get(), "실패해도 재지급을 시도하지 않는다");
        assertEquals(ItemPurchaseService.GIVE_FAILED, holdReason(started.txId()));
    }

    @Test
    void unfinishedPurchaseBlocksSecondRequestWithoutDebitingAgain() throws Exception {
        payments.next = DebitOutcome.DEBITED;
        var first = start();

        try (var c = db.getConnection()) {
            assertInstanceOf(Start.Duplicate.class, service.start(c, request()));
        }

        assertEquals(1, payments.debits.size(), "진행 중인 같은 구매는 두 번 출금하지 않는다");
        assertEquals(TransactionState.INTENT, state(first.txId()));
    }

    private static final class FakePayments implements ReceiptPayments {
        volatile DebitOutcome next = DebitOutcome.DEBITED;
        final CopyOnWriteArrayList<ReceiptReference> debits = new CopyOnWriteArrayList<>();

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
        public ReceiptLookup lookup(UUID player, String currency, ReceiptReference reference) {
            return new ReceiptLookup(ReceiptState.UNAVAILABLE, null);
        }
    }

    // --- S14: 국고 귀속 (같은 트랜잭션) ---

    private final kr.shkworld.shktown.persistence.treasury.TreasuryStorage treasury =
            new kr.shkworld.shktown.persistence.treasury.TreasuryStorage();

    private ItemPurchaseService serviceWithTreasury(String percent) throws Exception {
        treasury.initialize(db);
        var share = new kr.shkworld.shktown.core.treasury.RevenueShare(
                java.util.Map.of(ItemPurchaseService.TX_TYPE, new BigDecimal(percent)));
        return new ItemPurchaseService(journal, payments, new InFlightTransactions(), clock, UUID::randomUUID,
                new kr.shkworld.shktown.service.treasury.TreasuryRevenueSink(treasury, share));
    }

    private long treasuryBalance() throws SQLException {
        try (var c = db.getConnection()) {
            return treasury.find(c, "treasury").orElseThrow().balance();
        }
    }

    private Result finishWith(ItemPurchaseService svc, ItemPurchaseService.Delivery delivery) throws SQLException {
        Start.Started started;
        try (var c = db.getConnection()) {
            started = assertInstanceOf(Start.Started.class, svc.start(c, request()));
        }
        var settlement = svc.settle(started, delivery);
        try (var c = db.getConnection()) {
            return svc.record(c, started, settlement);
        }
    }

    @Test
    void confirmedPurchaseCreditsConfiguredShareToTreasury() throws Exception {
        payments.next = DebitOutcome.DEBITED;
        var svc = serviceWithTreasury("10");

        assertEquals(Result.CONFIRMED, finishWith(svc, new CountingDelivery()));

        assertEquals(300, treasuryBalance(), "3000원의 10%");
    }

    @Test
    void zeroShareLeavesTreasuryUntouched() throws Exception {
        payments.next = DebitOutcome.DEBITED;
        var svc = serviceWithTreasury("0");

        assertEquals(Result.CONFIRMED, finishWith(svc, new CountingDelivery()));

        assertEquals(0, treasuryBalance());
    }

    @Test
    void cancelledAndHeldPurchasesCreditNothing() throws Exception {
        var svc = serviceWithTreasury("10");
        payments.next = DebitOutcome.NOT_DEBITED;
        assertEquals(Result.CANCELLED, finishWith(svc, new CountingDelivery()));
        payments.next = DebitOutcome.UNKNOWN;
        assertEquals(Result.HELD, finishWith(svc, new CountingDelivery()));

        assertEquals(0, treasuryBalance(), "실제로 확정되지 않은 거래의 돈은 국고에 들어가지 않는다");
    }
}
