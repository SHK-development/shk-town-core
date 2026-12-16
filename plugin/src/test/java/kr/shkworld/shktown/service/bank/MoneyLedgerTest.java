package kr.shkworld.shktown.service.bank;

import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.core.economy.EconomyTypes.ActorType;
import kr.shkworld.shktown.core.economy.EconomyTypes.Event;
import kr.shkworld.shktown.core.economy.EconomyTypes.NewTransaction;
import kr.shkworld.shktown.core.economy.EconomyTypes.Outcome;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.bank.BankStorage;
import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.testsupport.MutableClock;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 기타 입출금 감지 (bank.md BANK-REQ-012): 처음 보는 사람은 기준만 잡고, 차이는 OTHER 한 줄로 남기며, Core 돈 작업이
 * 진행 중이거나 읽은 뒤 시작됐으면 잘못 잡지 않도록 이번 감지를 버린다.
 */
class MoneyLedgerTest {
    private final BankStorage storage = new BankStorage();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T05:00:00Z"));
    private final UUID player = UUID.randomUUID();
    private JdbcDataSource db;
    /** 다음 비동기 작업 직전에 한 번 실행할 일 (경합 재현). */
    private final AtomicReference<Runnable> beforeAsync = new AtomicReference<>();
    private MoneyLedger ledger;

    @BeforeEach
    void setUp() throws Exception {
        db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        EconomySchema.initialize(db);
        storage.initialize(db);
        Executor async = task -> {
            var hook = beforeAsync.getAndSet(null);
            if (hook != null) {
                hook.run();
            }
            task.run();
        };
        ledger = new MoneyLedger(db, storage, async, Logger.getAnonymousLogger(), clock);
    }

    private Optional<BigDecimal> reconcile(double balance) {
        var result = new AtomicReference<Optional<BigDecimal>>();
        ledger.reconcile(player, () -> balance, result::set);
        return result.get();
    }

    private List<BankStorage.Entry> entries() throws SQLException {
        try (var c = db.getConnection()) {
            return storage.recent(c, player, 50);
        }
    }

    @Test
    void firstSightOnlySetsBaselineThenDifferenceBecomesOneOtherLine() throws Exception {
        assertEquals(Optional.of(BigDecimal.ZERO), reconcile(10_000), "처음에는 기록 없이 기준만");
        assertTrue(entries().isEmpty());

        assertEquals(0, reconcile(12_500).orElseThrow().compareTo(new BigDecimal("2500")));

        var other = entries().getFirst();
        assertEquals("OTHER", other.kind());
        assertEquals(new BigDecimal("2500.00"), other.amount());
        assertEquals(Optional.of(BigDecimal.ZERO), reconcile(12_500), "맞춘 뒤에는 차이가 없다");
    }

    @Test
    void ledgerLinesMoveTheExpectedBalanceSoKnownMoneyIsNotOther() throws Exception {
        reconcile(10_000);
        var work = ledger.begin(player);
        ledger.recordAfter(work, LedgerKind.WAGE_PARTTIME, new BigDecimal("3000"), null, null);

        assertTrue(ledger.quiet(player), "기록이 끝나면 진행 표시가 닫힌다");
        assertEquals(Optional.of(BigDecimal.ZERO), reconcile(13_000));
        assertEquals(1, entries().size());
    }

    @Test
    void skipsWhileCoreMoneyWorkIsInProgress() throws Exception {
        reconcile(10_000);
        var work = ledger.begin(player);

        assertEquals(Optional.empty(), reconcile(13_000), "Vault에 반영됐지만 장부에 아직 없는 돈일 수 있다");
        assertTrue(entries().isEmpty());
        ledger.abandon(work);
    }

    @Test
    void discardsWhenWorkStartsAfterBalanceWasRead() throws Exception {
        reconcile(10_000);
        beforeAsync.set(() -> ledger.abandon(ledger.begin(player)));

        assertEquals(Optional.empty(), reconcile(13_000), "읽은 뒤 시작된 작업이 있으면 이번 감지를 버린다");
        assertTrue(entries().isEmpty());
        assertEquals(0, reconcile(13_000).orElseThrow().compareTo(new BigDecimal("3000")), "다음 감지에서 잡는다");
    }

    @Test
    void skipsWhileAnUnfinishedTransactionExists() throws Exception {
        reconcile(10_000);
        var journal = new EconomyTransactionRepository();
        JdbcTransaction.run(db, c -> journal.begin(c, new NewTransaction(UUID.randomUUID(), "ITEM_PURCHASE", player,
                "tool", "money", new BigDecimal("500"), "{}"),
                new Event("INTENT", ActorType.PLAYER, player, Outcome.OK, null, null, null, null), clock.instant()));

        assertEquals(Optional.empty(), reconcile(9_500), "끝나지 않은 거래의 돈은 아직 장부에 없다");
        assertTrue(entries().isEmpty());
    }

    @Test
    void confirmHookWritesWhatThePlayerPaidForKnownSourcesOnly() throws Exception {
        var journal = new EconomyTransactionRepository();
        var tx = UUID.randomUUID();
        JdbcTransaction.run(db, c -> journal.begin(c, new NewTransaction(tx, "ITEM_PURCHASE", player, "tool", "money",
                new BigDecimal("3000"), "{}"), new Event("INTENT", ActorType.PLAYER, player, Outcome.OK, null, null,
                null, null), clock.instant()));
        var sink = new LedgerRevenueSink(kr.shkworld.shktown.service.treasury.RevenueSink.NONE, ledger, journal);

        JdbcTransaction.run(db, c -> {
            sink.credit(c, tx, "ITEM_PURCHASE", new BigDecimal("3000"), clock.instant());
            sink.credit(c, tx, BankTransferService.FEE_SOURCE, new BigDecimal("100"), clock.instant());
            return null;
        });

        assertEquals(1, entries().size(), "송금 수수료는 송금이 직접 쓰므로 여기서 쓰지 않는다");
        assertEquals("ITEM_PURCHASE", entries().getFirst().kind());
        assertEquals(new BigDecimal("-3000.00"), entries().getFirst().amount());
    }
}
