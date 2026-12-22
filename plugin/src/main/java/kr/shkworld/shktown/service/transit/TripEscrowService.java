package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.core.economy.EconomyTypes.ActorType;
import kr.shkworld.shktown.core.economy.EconomyTypes.Change;
import kr.shkworld.shktown.core.economy.EconomyTypes.Event;
import kr.shkworld.shktown.core.economy.EconomyTypes.NewTransaction;
import kr.shkworld.shktown.core.economy.EconomyTypes.Outcome;
import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionRow;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.core.economy.InFlightTransactions.Materials;
import kr.shkworld.shktown.core.economy.InFlightTransactions.Stage;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitResult;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptReference;
import kr.shkworld.shktown.core.transit.TripRecord;
import kr.shkworld.shktown.core.transit.TripRecord.Kind;
import kr.shkworld.shktown.core.transit.TripRecord.State;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository.BeginResult;
import kr.shkworld.shktown.persistence.transit.TripRecords;
import kr.shkworld.shktown.service.bank.LedgerHook;
import kr.shkworld.shktown.service.treasury.RevenueSink;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * 버스·택시 요금의 확보, 정산, 환불 (TRANSIT-REQ-083·089·090·096). 신청할 때 영수증 출금으로 요금을 확보하고, 내리거나 도착하면
 * 정산하며, 타기 전에 그만두거나 서버가 이동시키지 못하면 전액 돌려준다.
 *
 * <ul>
 *   <li>이용 기록({@link TripRecords})과 경제 거래는 같은 ID를 쓰고 같은 DB 트랜잭션에서 함께 닫힌다. 그래서 취소와 도착이 겹치거나
 *       같은 처리를 다시 해도 결과는 하나다.</li>
 *   <li>국고 귀속은 정산할 때만 한다. 돌려준 요금은 귀속한 적이 없으므로 되돌릴 귀속도 없다.</li>
 *   <li>한 사람은 동시에 하나만 이용한다. 보류된 이용은 관리자 해소를 기다리는 동안 새 이용을 막지 않는다.</li>
 *   <li>서버가 꺼지면 다음 기동 때 {@link #recover}가 정리한다: 타고 있던 버스는 정산, 나머지는 환불.</li>
 * </ul>
 */
public final class TripEscrowService {
    /** 거래 유형이자 국고 귀속 비율({@code treasury.revenue-percent})의 이름. */
    public static final String TX_TYPE = "TRANSIT_RIDE";
    public static final String HOLD_RECEIPT_UNKNOWN = "RECEIPT_UNKNOWN";
    public static final String HOLD_REFUND_FAILED = "REFUND_FAILED";
    public static final String HOLD_RECEIPT_MISSING = "RECEIPT_MISSING";
    /** 이용 기록에 남기는 사유. */
    public static final String REASON_NO_MONEY = "no-money";
    public static final String REASON_RESTART = "server-restart";
    private static final String DEBITED = "DEBIT_RESULT";
    private static final String SCOPE = "trip";
    private static final int MAX_HELD_SKIPS = 8;

    public sealed interface Reserved {
        record Paid() implements Reserved {
        }

        /** 돈이 부족하거나 출금되지 않았다. */
        record Insufficient() implements Reserved {
        }

        /** 끝나지 않은 이용이 이미 있다. */
        record Busy() implements Reserved {
        }

        /** 출금 여부를 모른다. 거래를 보류했다. */
        record Unknown() implements Reserved {
        }
    }

    public enum Result {
        SETTLED, REFUNDED,
        /** 출금된 적이 없어 취소로 닫았다 (복구만). */
        CANCELLED,
        /** 환불을 확인하지 못해 관리자 확인을 기다린다. */
        HELD,
        /** 이미 끝난 이용이다. 아무것도 바꾸지 않았다. */
        NOT_OPEN,
        /** 영수증을 조회할 수 없어 건드리지 않았다 (복구만). */
        SKIPPED
    }

    /** 기동 복구 결과. ran이 false면 결제 Provider를 쓸 수 없어 보지 않았다. */
    public record Recovery(boolean ran, int settled, int refunded, int cancelled, int held, int skipped, int failed) {
        static final Recovery NOT_RUN = new Recovery(false, 0, 0, 0, 0, 0, 0);

        public int examined() {
            return settled + refunded + cancelled + held + skipped + failed;
        }
    }

    private final EconomyTransactionRepository journal;
    private final TripRecords trips;
    private final ReceiptPayments payments;
    private final InFlightTransactions inFlight;
    private final RevenueSink revenue;
    private final LedgerHook ledger;
    private final Clock clock;
    private final String currency;

    public TripEscrowService(EconomyTransactionRepository journal, TripRecords trips, ReceiptPayments payments,
                             InFlightTransactions inFlight, RevenueSink revenue, LedgerHook ledger, Clock clock, String currency) {
        this.journal = journal;
        this.trips = trips;
        this.payments = payments;
        this.inFlight = inFlight;
        this.revenue = revenue;
        this.ledger = ledger;
        this.clock = clock;
        this.currency = currency;
    }

    public boolean available() {
        return payments.available();
    }

    /** [비동기] 요금을 확보하고 이용 기록을 연다. 거래 ID는 {@code trip.id()}다. */
    public Reserved reserve(Connection connection, TripRecord trip) throws SQLException {
        var fare = BigDecimal.valueOf(trip.fare());
        if (fare.signum() <= 0 || trip.state() != State.REQUESTED) {
            throw new IllegalArgumentException("요금을 확보할 수 없는 이용입니다: " + trip);
        }
        if (payments.balance(trip.playerId(), currency).map(balance -> balance.compareTo(fare) < 0).orElse(true)) {
            return new Reserved.Insufficient();
        }
        inFlight.register(trip.id());
        try {
            if (!begin(connection, trip, fare)) {
                return new Reserved.Busy();
            }
            inFlight.advance(trip.id(), Stage.DEBITING, Materials.UNTOUCHED, null);
            var debit = payments.debit(trip.playerId(), currency, fare, ReceiptReference.of(trip.id()));
            inFlight.advance(trip.id(), Stage.RECORDING_RESULT, Materials.UNTOUCHED, debit.outcome().name());
            return JdbcTransaction.run(connection, c -> recordDebit(c, trip, fare, debit));
        } finally {
            inFlight.release(trip.id());
        }
    }

    /** 거래와 이용 기록을 함께 연다. 보류된 이용은 건너뛴다 (119 선결제와 같은 이유: 해소될 때까지 교통을 못 쓰면 안 된다). */
    private boolean begin(Connection connection, TripRecord trip, BigDecimal fare) throws SQLException {
        var intent = new Event("INTENT", ActorType.PLAYER, trip.playerId(), Outcome.OK, null, null, null, null);
        var params = "{\"kind\":\"" + trip.kind() + "\"}";
        var scope = SCOPE;
        for (int attempt = 0; attempt < MAX_HELD_SKIPS; attempt++) {
            var transaction = new NewTransaction(trip.id(), TX_TYPE, trip.playerId(), scope, currency, fare, params);
            var result = JdbcTransaction.run(connection, c -> {
                var begun = journal.begin(c, transaction, intent, clock.instant());
                if (begun instanceof BeginResult.Started) {
                    trips.insert(c, trip);
                }
                return begun;
            });
            if (result instanceof BeginResult.Started) {
                return true;
            }
            var existing = ((BeginResult.Duplicate) result).existing();
            var row = existing.isEmpty() ? null : journal.find(connection, existing.get()).orElse(null);
            if (row == null || row.holdReason() == null) {
                return false;
            }
            scope = SCOPE + "#" + existing.get().toString().replace("-", "").substring(0, 16);
        }
        return false;
    }

    private Reserved recordDebit(Connection c, TripRecord trip, BigDecimal fare, DebitResult debit) throws SQLException {
        var now = clock.instant();
        var event = new Event(DEBITED, ActorType.SYSTEM, null,
                debit.outcome() == DebitOutcome.DEBITED ? Outcome.OK
                        : debit.outcome() == DebitOutcome.UNKNOWN ? Outcome.UNKNOWN : Outcome.FAILED,
                debit.observed(), null, null, truncate(debit.outcome() + " " + Objects.toString(debit.detail(), "")));
        switch (debit.outcome()) {
            case DEBITED -> {
                require(journal.transition(c, trip.id(), 1, new Change.Append(), event, now), trip.id());
                ledger.append(c, trip.playerId(), LedgerKind.TRANSIT_FARE, fare.negate(), trip.kind().label(),
                        "transit:" + trip.id() + ":fare", null);
                return new Reserved.Paid();
            }
            case NOT_DEBITED, NOT_ATTEMPTED -> {
                require(journal.transition(c, trip.id(), 1, new Change.Close(TransactionState.CANCELLED), event, now), trip.id());
                trips.refuse(c, trip.id(), REASON_NO_MONEY, now.toEpochMilli());
                return new Reserved.Insufficient();
            }
            default -> {
                require(journal.transition(c, trip.id(), 1, new Change.Append(), event, now), trip.id());
                hold(c, trip.id(), 2, HOLD_RECEIPT_UNKNOWN, null, "출금 결과 모름", now);
                return new Reserved.Unknown();
            }
        }
    }

    /** [비동기] 내부 공간에 탔다. */
    public void boarded(Connection connection, UUID trip, long boardedAt) throws SQLException {
        JdbcTransaction.run(connection, c -> trips.boarded(c, trip, boardedAt));
    }

    /**
     * [비동기] 정산: 요금을 확정하고 국고 몫을 귀속한다.
     *
     * @param destination 실제로 내린 곳
     * @param reason      빈 값이면 정상 도착
     */
    public Result settle(Connection connection, UUID trip, String destination, String reason) throws SQLException {
        return closing(connection, trip, row -> settle(connection, row, destination, reason));
    }

    private Result settle(Connection connection, TransactionRow row, String destination, String reason) throws SQLException {
        return JdbcTransaction.run(connection, c -> {
            var now = clock.instant();
            require(journal.transition(c, row.txId(), row.lastSeq(), new Change.Close(TransactionState.CONFIRMED),
                    Event.system("SETTLED", Outcome.OK, null, truncate(reason)), now), row.txId());
            long treasury = revenue.credit(c, row.txId(), TX_TYPE, row.amount(), now);
            if (!destination.isEmpty()) {
                trips.destination(c, row.txId(), destination);
            }
            require(trips.close(c, row.txId(), State.COMPLETED, reason, 0, treasury, now.toEpochMilli()), row.txId());
            return Result.SETTLED;
        });
    }

    /**
     * [비동기] 전액 환불.
     *
     * @param state 이용자가 그만뒀으면 {@link State#CANCELLED}, 서버가 이동시키지 못했으면 {@link State#FAILED}
     */
    public Result refund(Connection connection, UUID trip, State state, String reason) throws SQLException {
        return closing(connection, trip, row -> {
            inFlight.advance(trip, Stage.SETTLING, Materials.UNTOUCHED, "refund");
            var receipt = refundAndLookup(row);
            inFlight.advance(trip, Stage.RECORDING_RESULT, Materials.UNTOUCHED, receipt.name());
            return closeRefund(connection, row, receipt, state, reason);
        });
    }

    private Result closeRefund(Connection connection, TransactionRow row, ReceiptState receipt, State state, String reason)
            throws SQLException {
        return JdbcTransaction.run(connection, c -> {
            var now = clock.instant();
            if (receipt != ReceiptState.REFUNDED) {
                hold(c, row.txId(), row.lastSeq(), HOLD_REFUND_FAILED, receipt, "환불 확인 안 됨: " + reason, now);
                return Result.HELD;
            }
            require(journal.transition(c, row.txId(), row.lastSeq(), new Change.Close(TransactionState.CANCELLED),
                    Event.system("REFUNDED", Outcome.OK, receipt, truncate(reason)), now), row.txId());
            // 출금 줄은 출금 결과와 같은 트랜잭션에서 썼다. 그 결과를 남기지 못하고 꺼졌으면 환불 줄도 쓰지 않는다.
            if (journal.events(c, row.txId()).stream().anyMatch(event -> event.eventType().equals(DEBITED))) {
                ledger.append(c, row.playerId(), LedgerKind.TRANSIT_FARE, row.amount(), "교통 요금 환불",
                        "transit:" + row.txId() + ":refund", null);
            }
            trips.close(c, row.txId(), state, reason, row.amount().longValueExact(), 0, now.toEpochMilli());
            return Result.REFUNDED;
        });
    }

    /**
     * [비동기] 기동 복구: {@code startedAt} 전에 만든 끝나지 않은 이용을 닫는다. 타고 있던 버스는 접속 종료와 같이 정산하고
     * (TRANSIT-REQ-085), 기다리던 이용과 타고 있던 택시는 서버가 이동시키지 못한 것이므로 돌려준다. 행별로 격리한다.
     */
    public Recovery recover(Connection connection, Instant startedAt, BiConsumer<UUID, Exception> failures) throws SQLException {
        if (!payments.available()) {
            return Recovery.NOT_RUN;
        }
        int settled = 0, refunded = 0, cancelled = 0, held = 0, skipped = 0, failed = 0;
        for (var row : journal.findOpen(connection, TX_TYPE, startedAt, 500)) {
            try {
                switch (resolve(connection, row.txId(), REASON_RESTART)) {
                    case SETTLED -> settled++;
                    case REFUNDED -> refunded++;
                    case CANCELLED -> cancelled++;
                    case HELD -> held++;
                    default -> skipped++;
                }
            } catch (SQLException | RuntimeException e) {
                failures.accept(row.txId(), e);
                failed++;
            }
        }
        return new Recovery(true, settled, refunded, cancelled, held, skipped, failed);
    }

    /** [비동기] 어디까지 진행됐는지 모르는 이용 하나를 영수증에 따라 닫는다. */
    public Result resolve(Connection connection, UUID trip, String reason) throws SQLException {
        return closing(connection, trip, row -> resolve(connection, row, reason));
    }

    private Result resolve(Connection connection, TransactionRow row, String reason) throws SQLException {
        var trip = trips.find(connection, row.txId());
        boolean onBus = trip.filter(found -> found.kind() == Kind.BUS && found.state() == State.BOARDED).isPresent();
        var state = trip.filter(found -> found.state() == State.BOARDED).isPresent() ? State.FAILED : State.CANCELLED;
        return switch (lookup(row)) {
            case UNAVAILABLE -> Result.SKIPPED;
            case DEBITED -> onBus ? settle(connection, row, "", reason)
                    : closeRefund(connection, row, refundAndLookup(row), state, reason);
            case REFUNDED -> closeRefund(connection, row, ReceiptState.REFUNDED, state, reason);
            case MISSING -> JdbcTransaction.run(connection, c -> closeMissing(c, row, reason));
        };
    }

    /** 영수증이 없다. 출금했다고 기록한 이용이면 Provider 저장소 이상일 수 있어 자동으로 닫지 않는다. */
    private Result closeMissing(Connection c, TransactionRow row, String reason) throws SQLException {
        var now = clock.instant();
        if (journal.events(c, row.txId()).stream().anyMatch(event -> event.eventType().equals(DEBITED))) {
            hold(c, row.txId(), row.lastSeq(), HOLD_RECEIPT_MISSING, ReceiptState.MISSING, "영수증 없음: " + reason, now);
            return Result.HELD;
        }
        require(journal.transition(c, row.txId(), row.lastSeq(), new Change.Close(TransactionState.CANCELLED),
                Event.system("AUTO_CANCEL", Outcome.OK, ReceiptState.MISSING, "출금 없음: " + reason), now), row.txId());
        trips.refuse(c, row.txId(), reason, now.toEpochMilli());
        return Result.CANCELLED;
    }

    private void hold(Connection c, UUID tx, int seq, String hold, ReceiptState receipt, String note, Instant now)
            throws SQLException {
        require(journal.transition(c, tx, seq, new Change.Hold(hold), Event.system("HELD", Outcome.UNKNOWN, receipt, truncate(note)),
                now), tx);
        trips.close(c, tx, State.HELD, hold, 0, 0, now.toEpochMilli());
    }

    @FunctionalInterface
    private interface Closing {
        Result close(TransactionRow row) throws SQLException;
    }

    /** 아직 열려 있고 보류되지 않은 거래만 닫는다. 같은 거래를 처리하는 다른 작업이 있으면 건드리지 않는다. */
    private Result closing(Connection connection, UUID trip, Closing work) throws SQLException {
        try {
            inFlight.register(trip);
        } catch (IllegalStateException alreadyActive) {
            return Result.NOT_OPEN;
        }
        try {
            var row = journal.find(connection, trip);
            return row.isEmpty() || row.get().state() != TransactionState.INTENT || row.get().holdReason() != null
                    ? Result.NOT_OPEN : work.close(row.get());
        } finally {
            inFlight.release(trip);
        }
    }

    private ReceiptState refundAndLookup(TransactionRow row) {
        try {
            payments.refund(row.playerId(), row.currency(), ReceiptReference.of(row.txId()));
            return lookup(row);
        } catch (RuntimeException e) {
            return ReceiptState.UNAVAILABLE;
        }
    }

    private ReceiptState lookup(TransactionRow row) {
        try {
            return payments.lookup(row.playerId(), row.currency(), ReceiptReference.of(row.txId())).state();
        } catch (RuntimeException e) {
            return ReceiptState.UNAVAILABLE;
        }
    }

    private static void require(boolean ok, UUID tx) {
        if (!ok) {
            throw new IllegalStateException("이용 상태가 예상과 다릅니다: tx=" + tx);
        }
    }

    private static String truncate(String text) {
        return text == null || text.length() <= 200 ? text : text.substring(0, 200);
    }
}
