package kr.shkworld.shktown.service.economy;

import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.service.economy.SettlementGrants.Deposit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 정착 지원금 1회 보장(수령 표 기본 키)과 입금 결과별 거래 상태. H2·MySQL 공통. */
abstract class SettlementGrantsContract {
    private final EconomyTransactionRepository journal = new EconomyTransactionRepository();
    private final UUID player = UUID.randomUUID();
    private DataSource db;
    private SettlementGrants grants;

    abstract DataSource newDatabase() throws Exception;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        EconomySchema.initialize(db);
        SettlementGrants.initialize(db);
        SettlementGrants.initialize(db); // 다시 불러도 된다
        grants = new SettlementGrants(db, journal, Clock.fixed(Instant.parse("2026-12-16T12:00:00Z"), ZoneOffset.UTC),
                UUID::randomUUID, "money", new BigDecimal("50000"));
    }

    @Test
    void reloadedAmountAppliesToNewGrantsOnly() throws Exception {
        var started = grants.begin(player).orElseThrow();
        grants.reload(new BigDecimal("70000"));
        assertEquals(0, new BigDecimal("50000").compareTo(started.amount()));
        grants.finish(player, started, Deposit.PAID);
        assertEquals(0, new BigDecimal("50000").compareTo(row(started).amount()));
        assertEquals(0, new BigDecimal("70000").compareTo(grants.begin(UUID.randomUUID()).orElseThrow().amount()));

        grants.reload(BigDecimal.ZERO);
        assertTrue(grants.begin(UUID.randomUUID()).isEmpty(), "0이면 지급하지 않고 수령 기록도 남기지 않는다");
        assertEquals(2, count());
    }

    @Test
    void paysOnceThenRefusesRepeats() throws Exception {
        var tx = grants.begin(player).orElseThrow();
        assertTrue(grants.begin(player).isEmpty(), "입금 전 다시 완료해도 두 번째 거래를 만들지 않는다");
        grants.finish(player, tx, Deposit.PAID);

        assertTrue(grants.begin(player).isEmpty(), "받은 뒤에는 다시 받지 않는다");
        var row = row(tx);
        assertEquals(TransactionState.CONFIRMED, row.state());
        assertEquals(SettlementGrants.TX_TYPE, row.txType());
        assertEquals(0, new BigDecimal("50000").compareTo(row.amount()));
        assertEquals(1, count());
        assertTrue(grants.claimed(player));
        assertFalse(grants.claimed(UUID.randomUUID()));
    }

    @Test
    void otherPlayersAreIndependent() throws Exception {
        grants.begin(player).orElseThrow();
        assertTrue(grants.begin(UUID.randomUUID()).isPresent());
        assertEquals(2, count());
    }

    @Test
    void notAttemptedCancelsAndAllowsRetry() throws Exception {
        var tx = grants.begin(player).orElseThrow();
        grants.finish(player, tx, Deposit.NOT_ATTEMPTED);

        assertEquals(TransactionState.CANCELLED, row(tx).state());
        assertEquals(0, count());
        var retry = grants.begin(player).orElseThrow();
        grants.finish(player, retry, Deposit.PAID);
        assertEquals(TransactionState.CONFIRMED, row(retry).state());
    }

    @Test
    void unclearDepositsAreHeldAndNeverRepaid() throws Exception {
        var refused = grants.begin(player).orElseThrow();
        grants.finish(player, refused, Deposit.REFUSED);
        var other = UUID.randomUUID();
        var failed = grants.begin(other).orElseThrow();
        grants.finish(other, failed, Deposit.FAILED);

        assertEquals(TransactionState.INTENT, row(refused).state());
        assertEquals("deposit-refused", row(refused).holdReason());
        assertEquals("deposit-unknown", row(failed).holdReason());
        assertTrue(grants.begin(player).isEmpty(), "들어갔을 수 있으므로 다시 지급하지 않는다");
        assertTrue(grants.begin(other).isEmpty());
    }

    @Test
    void finishingTwiceIsRejected() throws Exception {
        var tx = grants.begin(player).orElseThrow();
        grants.finish(player, tx, Deposit.PAID);
        assertThrows(IllegalStateException.class, () -> grants.finish(player, tx, Deposit.PAID));
        assertNull(row(tx).holdReason());
    }

    @Test
    void rejectsInvalidAmountAndCurrency() {
        assertThrows(IllegalArgumentException.class, () -> new SettlementGrants(db, journal, Clock.systemUTC(),
                UUID::randomUUID, "money", BigDecimal.ONE.negate()));
        assertThrows(IllegalArgumentException.class, () -> new SettlementGrants(db, journal, Clock.systemUTC(),
                UUID::randomUUID, " ", BigDecimal.ONE));
    }

    private kr.shkworld.shktown.core.economy.EconomyTypes.TransactionRow row(SettlementGrants.Grant grant) throws Exception {
        try (var c = db.getConnection()) {
            return journal.find(c, grant.tx()).orElseThrow();
        }
    }

    private int count() throws Exception {
        try (var c = db.getConnection(); var s = c.createStatement();
             var rows = s.executeQuery("SELECT COUNT(*) FROM settlement_grants")) {
            rows.next();
            return rows.getInt(1);
        }
    }
}
