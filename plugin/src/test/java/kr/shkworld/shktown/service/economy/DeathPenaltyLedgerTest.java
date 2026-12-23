package kr.shkworld.shktown.service.economy;

import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.service.bank.LedgerHook;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 사망 벌금은 실제로 빠져나갔을 때만 거래 내역에 한 번 남는다. */
class DeathPenaltyLedgerTest {
    private static final UUID PLAYER = UUID.randomUUID();

    private final List<String> written = new ArrayList<>();
    private final LedgerHook ledger = new LedgerHook() {
        @Override
        public Ticket begin(UUID player) {
            throw new AssertionError("확정과 같은 트랜잭션에서 써야 한다");
        }

        @Override
        public void append(Connection c, UUID player, LedgerKind kind, BigDecimal amount, String counterpart, String ref, String memo) {
            written.add(player + " " + kind + " " + amount + " " + ref);
        }
    };

    private DeathPenaltyService.Result charge(UUID tx, ReceiptPayments.DebitOutcome outcome) throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        EconomySchema.initialize(db);
        var service = new DeathPenaltyService(null, new EconomyTransactionRepository(), new Payments(outcome), new InFlightTransactions(),
                null, null, "money", () -> new BigDecimal("5"), player -> false, ledger, Clock.systemUTC());
        try (var connection = db.getConnection()) {
            return service.charge(connection, PLAYER, tx, new BigDecimal("5"), new BigDecimal("4750"), new BigDecimal("95000"), "faint");
        }
    }

    @Test
    void chargedPenaltyIsWrittenOnce() throws Exception {
        var tx = UUID.randomUUID();
        assertEquals(DeathPenaltyService.Result.CHARGED, charge(tx, ReceiptPayments.DebitOutcome.DEBITED));
        assertEquals(List.of(PLAYER + " DEATH_PENALTY -4750 tx:" + tx), written);
    }

    @Test
    void penaltyThatDidNotLeaveTheWalletIsNotWritten() throws Exception {
        assertEquals(DeathPenaltyService.Result.NOT_CHARGED, charge(UUID.randomUUID(), ReceiptPayments.DebitOutcome.NOT_DEBITED));
        assertEquals(DeathPenaltyService.Result.HELD, charge(UUID.randomUUID(), ReceiptPayments.DebitOutcome.UNKNOWN));
        assertEquals(List.of(), written);
    }

    private record Payments(DebitOutcome outcome) implements ReceiptPayments {
        @Override
        public boolean available() {
            return true;
        }

        @Override
        public DebitResult debit(UUID player, String currency, BigDecimal amount, ReceiptReference reference) {
            return new DebitResult(outcome, null, null);
        }

        @Override
        public ReceiptLookup lookup(UUID player, String currency, ReceiptReference reference) {
            return new ReceiptLookup(ReceiptState.UNAVAILABLE, null);
        }
    }
}
