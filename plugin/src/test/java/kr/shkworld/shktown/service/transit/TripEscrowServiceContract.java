package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.core.transit.TripRecord;
import kr.shkworld.shktown.core.transit.TripRecord.Kind;
import kr.shkworld.shktown.core.transit.TripRecord.State;
import kr.shkworld.shktown.core.treasury.RevenueShare;
import kr.shkworld.shktown.core.treasury.TreasuryTypes;
import kr.shkworld.shktown.persistence.economy.EconomySchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.persistence.transit.TripRecords;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.service.bank.LedgerHook;
import kr.shkworld.shktown.service.transit.TripEscrowService.Reserved;
import kr.shkworld.shktown.service.transit.TripEscrowService.Result;
import kr.shkworld.shktown.service.treasury.TreasuryRevenueSink;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 버스·택시 요금의 돈 약속 (TRANSIT-REQ-083·090·096): 확보한 요금은 한 번만 정산하거나 한 번만 돌려준다. 정산한 요금의 절반만 국고로
 * 가고, 돌려준 요금은 국고에 남지 않는다. 서버가 꺼진 뒤에도 같다.
 */
abstract class TripEscrowServiceContract {
    abstract DataSource newDatabase() throws Exception;

    private static final Instant NOW = Instant.parse("2026-12-23T05:00:00Z");

    private final TripRecords trips = new TripRecords();
    private final TreasuryStorage treasury = new TreasuryStorage();
    private final Wallet wallet = new Wallet();
    private final UUID player = UUID.randomUUID();
    private DataSource db;
    private TripEscrowService service;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        EconomySchema.initialize(db);
        treasury.initialize(db);
        trips.initialize(db);
        with(c -> treasury.ensureAccount(c, TreasuryTypes.STATE, "국고", NOW.toEpochMilli()));
        service = new TripEscrowService(new EconomyTransactionRepository(), trips, wallet, new InFlightTransactions(),
                new TreasuryRevenueSink(treasury, new RevenueShare(Map.of(TripEscrowService.TX_TYPE, new BigDecimal("50")))),
                LedgerHook.NONE, Clock.fixed(NOW, java.time.ZoneOffset.UTC), "money");
        wallet.balances.put(player, 20_000L);
    }

    @FunctionalInterface
    private interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    private <T> T with(Work<T> work) throws SQLException {
        try (var c = db.getConnection()) {
            return work.run(c);
        }
    }

    private UUID reserved(Kind kind, long fare) throws SQLException {
        var trip = trip(kind, fare);
        assertInstanceOf(Reserved.Paid.class, with(c -> service.reserve(c, trip)));
        return trip.id();
    }

    private TripRecord trip(Kind kind, long fare) {
        return TripRecord.requested(UUID.randomUUID(), kind, player, "Tester", "", "from", "to", "", 650, fare, NOW.toEpochMilli());
    }

    private void board(UUID trip) throws SQLException {
        with(c -> {
            service.boarded(c, trip, NOW.toEpochMilli() + 3000);
            return null;
        });
    }

    private Result settle(UUID trip) throws SQLException {
        return with(c -> service.settle(c, trip, "", ""));
    }

    private Result refund(UUID trip, State state) throws SQLException {
        return with(c -> service.refund(c, trip, state, "test"));
    }

    private TripRecord record(UUID trip) throws SQLException {
        return with(c -> trips.find(c, trip)).orElseThrow();
    }

    private long treasuryBalance() throws SQLException {
        return with(c -> treasury.find(c, TreasuryTypes.STATE)).orElseThrow().balance();
    }

    private TripEscrowService.Recovery recover() throws SQLException {
        return with(c -> service.recover(c, NOW.plusSeconds(60), (tx, e) -> {
            throw new AssertionError(e);
        }));
    }

    /** 기획서 3장 파.d의 정산 표: 버스 500, 일반 11,000, VIP 13,000. */
    @Test
    void settledFaresGiveHalfToTheTreasury() throws Exception {
        wallet.balances.put(player, 100_000L);
        long[][] rows = {{500, 250}, {11_000, 5_500}, {13_000, 6_500}};
        var kinds = new Kind[]{Kind.BUS, Kind.TAXI, Kind.VIP_TAXI};
        for (int i = 0; i < rows.length; i++) {
            var trip = reserved(kinds[i], rows[i][0]);
            board(trip);
            assertEquals(Result.SETTLED, settle(trip));
            var record = record(trip);
            assertEquals(State.COMPLETED, record.state());
            assertEquals(rows[i][1], record.treasury());
            assertEquals(Optional.of(rows[i][0] - rows[i][1]), record.burned());
        }
        assertEquals(12_250, treasuryBalance());
        assertEquals(100_000 - 24_500, wallet.balances.get(player));
    }

    @Test
    void refundReturnsTheWholeFareAndNothingReachesTheTreasury() throws Exception {
        var trip = reserved(Kind.TAXI, 14_500);
        assertEquals(5_500, wallet.balances.get(player), "확보한 돈은 다른 결제에 쓸 수 없다");

        assertEquals(Result.REFUNDED, refund(trip, State.CANCELLED));

        assertEquals(20_000, wallet.balances.get(player));
        assertEquals(0, treasuryBalance());
        assertEquals(State.CANCELLED, record(trip).state());
        assertEquals(Optional.of(0L), record(trip).burned());
    }

    @Test
    void onlyTheFirstOutcomeCounts() throws Exception {
        var cancelled = reserved(Kind.TAXI, 5_000);
        refund(cancelled, State.CANCELLED);
        assertEquals(Result.NOT_OPEN, settle(cancelled));
        assertEquals(Result.NOT_OPEN, refund(cancelled, State.FAILED));

        var arrived = reserved(Kind.TAXI, 5_000);
        settle(arrived);
        assertEquals(Result.NOT_OPEN, refund(arrived, State.CANCELLED));
        assertEquals(Result.NOT_OPEN, settle(arrived));

        assertEquals(15_000, wallet.balances.get(player));
        assertEquals(2_500, treasuryBalance());
        assertEquals(State.CANCELLED, record(cancelled).state());
        assertEquals(State.COMPLETED, record(arrived).state());
    }

    @Test
    void withoutEnoughMoneyNothingIsTaken() throws Exception {
        assertInstanceOf(Reserved.Insufficient.class, with(c -> service.reserve(c, trip(Kind.TAXI, 20_001))));
        assertEquals(20_000, wallet.balances.get(player));
    }

    @Test
    void aRefusedDebitClosesTheTripWithoutAFare() throws Exception {
        wallet.next = ReceiptPayments.DebitOutcome.NOT_DEBITED;
        var trip = trip(Kind.TAXI, 5_000);

        assertInstanceOf(Reserved.Insufficient.class, with(c -> service.reserve(c, trip)));

        assertEquals(State.REFUSED, record(trip.id()).state());
        assertEquals(0, record(trip.id()).fare());
    }

    @Test
    void oneOpenTripPerPlayer() throws Exception {
        reserved(Kind.BUS, 500);

        assertInstanceOf(Reserved.Busy.class, with(c -> service.reserve(c, trip(Kind.TAXI, 5_000))));
        assertEquals(19_500, wallet.balances.get(player));
    }

    @Test
    void anUnconfirmedRefundIsHeldAndDoesNotBlockTheNextTrip() throws Exception {
        var trip = reserved(Kind.TAXI, 5_000);
        wallet.refundWorks = false;

        assertEquals(Result.HELD, refund(trip, State.FAILED));

        assertEquals(State.HELD, record(trip).state());
        assertEquals(TransactionState.INTENT, with(c -> new EconomyTransactionRepository().find(c, trip)).orElseThrow().state());
        reserved(Kind.BUS, 500);
    }

    @Test
    void restartSettlesRidersOnTheBusAndRefundsEveryoneElse() throws Exception {
        var others = new UUID[]{UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        var bus = reserved(Kind.BUS, 500);
        board(bus);
        var waiting = open(others[0], Kind.BUS);
        var called = open(others[1], Kind.TAXI);
        var riding = open(others[2], Kind.VIP_TAXI);
        board(riding);

        var report = recover();

        assertEquals(1, report.settled(), report.toString());
        assertEquals(3, report.refunded(), report.toString());
        assertEquals(State.COMPLETED, record(bus).state());
        assertEquals(State.CANCELLED, record(waiting).state());
        assertEquals(State.CANCELLED, record(called).state());
        assertEquals(State.FAILED, record(riding).state(), "서버 정지로 택시가 도착하지 못했다");
        for (var other : others) {
            assertEquals(1_000, wallet.balances.get(other));
        }
        assertEquals(250, treasuryBalance());
        assertEquals(0, recover().examined(), "다시 복구해도 할 일이 없다");
    }

    @Test
    void recoveryWaitsForTheWallet() throws Exception {
        reserved(Kind.BUS, 500);
        wallet.up = false;

        assertFalse(recover().ran());
        wallet.up = true;
        assertTrue(recover().ran());
        assertEquals(20_000, wallet.balances.get(player));
    }

    @Test
    void recentTripsAndTotalsReadBack() throws Exception {
        var trip = reserved(Kind.TAXI, 5_000);
        settle(trip);
        with(c -> {
            trips.insert(c, trip(Kind.VIP_TAXI, 9_000).refused("no-vacancy"));
            return null;
        });

        var recent = with(c -> trips.recent(c, player, 10, 0));
        assertEquals(2, recent.size());
        assertEquals("Tester", recent.getFirst().playerName());
        var totals = with(c -> trips.totals(c, NOW.toEpochMilli(), NOW.toEpochMilli() + 1));
        assertTrue(totals.contains(new TripRecords.Total(Kind.TAXI, State.COMPLETED, "", 1, 5_000, 0, 2_500)), totals.toString());
        assertTrue(totals.contains(new TripRecords.Total(Kind.VIP_TAXI, State.REFUSED, "no-vacancy", 1, 0, 0, 0)), totals.toString());
    }

    private UUID open(UUID other, Kind kind) throws SQLException {
        wallet.balances.put(other, 1_000L);
        var trip = TripRecord.requested(UUID.randomUUID(), kind, other, "Other", "", "from", "to", "", 0, 500, NOW.toEpochMilli());
        assertInstanceOf(Reserved.Paid.class, with(c -> service.reserve(c, trip)));
        return trip.id();
    }

    private static final class Wallet implements ReceiptPayments {
        final Map<UUID, Long> balances = new HashMap<>();
        final Map<ReceiptReference, ReceiptState> receipts = new HashMap<>();
        final Map<ReceiptReference, Long> amounts = new HashMap<>();
        DebitOutcome next = DebitOutcome.DEBITED;
        boolean refundWorks = true;
        boolean up = true;

        @Override
        public boolean available() {
            return up;
        }

        @Override
        public Optional<BigDecimal> balance(UUID player, String currency) {
            return Optional.ofNullable(balances.get(player)).map(BigDecimal::valueOf);
        }

        @Override
        public DebitResult debit(UUID player, String currency, BigDecimal amount, ReceiptReference reference) {
            if (next != DebitOutcome.DEBITED) {
                return new DebitResult(next, ReceiptState.MISSING, next.name());
            }
            balances.merge(player, -amount.longValueExact(), Long::sum);
            receipts.put(reference, ReceiptState.DEBITED);
            amounts.put(reference, amount.longValueExact());
            return new DebitResult(next, ReceiptState.DEBITED, "ok");
        }

        @Override
        public boolean refund(UUID player, String currency, ReceiptReference reference) {
            if (!refundWorks || receipts.get(reference) != ReceiptState.DEBITED) {
                return false;
            }
            receipts.put(reference, ReceiptState.REFUNDED);
            balances.merge(player, amounts.get(reference), Long::sum);
            return true;
        }

        @Override
        public ReceiptLookup lookup(UUID player, String currency, ReceiptReference reference) {
            return new ReceiptLookup(receipts.getOrDefault(reference, ReceiptState.MISSING), null);
        }
    }
}
