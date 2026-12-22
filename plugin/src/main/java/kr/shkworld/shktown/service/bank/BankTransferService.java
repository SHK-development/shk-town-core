package kr.shkworld.shktown.service.bank;

import com.google.gson.Gson;
import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.core.bank.TransferRules;
import kr.shkworld.shktown.core.economy.EconomyTypes.ActorType;
import kr.shkworld.shktown.core.economy.EconomyTypes.Change;
import kr.shkworld.shktown.core.economy.EconomyTypes.Event;
import kr.shkworld.shktown.core.economy.EconomyTypes.NewTransaction;
import kr.shkworld.shktown.core.economy.EconomyTypes.Outcome;
import kr.shkworld.shktown.core.economy.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.core.economy.InFlightTransactions;
import kr.shkworld.shktown.core.economy.InFlightTransactions.Materials;
import kr.shkworld.shktown.core.economy.InFlightTransactions.Stage;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.core.economy.ReceiptPayments.DebitResult;
import kr.shkworld.shktown.core.economy.ReceiptPayments.ReceiptReference;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.bank.BankStorage;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository.BeginResult;
import kr.shkworld.shktown.service.treasury.RevenueSink;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 플레이어 간 송금 (bank.md BANK-REQ-005~008). 아이템 구매·승급과 같은 3단계다.
 * <ol>
 *   <li>{@link #start} [비동기]: 거래 행(INTENT)과 송금 행을 한 트랜잭션에 쓰고(1일 한도 확인 포함) 커밋한 뒤,
 *       같은 스레드에서 보낸 사람의 영수증 출금(금액 + 수수료, 송금할 수 없는 자금 제외).</li>
 *   <li>{@link #settle} [메인]: 출금이 확인된 경우에만 받는 사람에게 입금한다.</li>
 *   <li>{@link #record} [비동기]: 결과 기록. 확정이면 같은 트랜잭션에서 수수료 국고 귀속과 장부 두 줄을 쓴다.
 *       입금이 확실히 실패했으면 영수증을 환불하고 취소, 환불도 확인되지 않으면 보류.</li>
 * </ol>
 *
 * <p>이중 지급 방지가 최우선이다: 출금 뒤 입금 결과를 기록하기 전에 서버가 꺼지면 입금 여부를 알 수 없으므로 자동 점검이
 * 보류로 둔다 (영수증 DEBITED). 자동으로 다시 입금하지 않는다. 운영진이 MeowEco 기록을 보고 {@link #resolveDeposited}
 * 또는 {@link #resolveRefund}로 닫는다.
 *
 * <p>보내는 사람마다 끝나지 않은 송금은 하나뿐이다 (거래 기록의 미완료 중복 키). 보류된 송금이 있으면 해소될 때까지
 * 새로 보낼 수 없다.
 */
public final class BankTransferService {
    public static final String TX_TYPE = "TRANSFER";
    /** 국고 귀속 출처 이름 (treasury.revenue-percent의 키). */
    public static final String FEE_SOURCE = "TRANSFER_FEE";
    private static final String SCOPE = "active";

    /** 보류 사유 (hold_reason). */
    public static final String RECEIPT_UNKNOWN = "RECEIPT_UNKNOWN";
    public static final String DEPOSIT_UNKNOWN = "DEPOSIT_UNKNOWN";
    public static final String REFUND_FAILED = "REFUND_FAILED";

    private static final Gson GSON = new Gson();

    public record Request(UUID sender, String senderName, UUID receiver, String receiverName, long amount, long fee,
                          String currency) {
        public Request {
            Objects.requireNonNull(sender, "sender");
            Objects.requireNonNull(receiver, "receiver");
            Objects.requireNonNull(senderName, "senderName");
            Objects.requireNonNull(receiverName, "receiverName");
            Objects.requireNonNull(currency, "currency");
            if (sender.equals(receiver) || amount <= 0 || fee < 0 || amount > Long.MAX_VALUE - fee) {
                throw new IllegalArgumentException("송금 요청 값이 올바르지 않습니다.");
            }
        }

        long debit() {
            return amount + fee;
        }
    }

    public sealed interface Start {
        /** 끝나지 않은 송금이 이미 있다. 아무것도 기록·출금하지 않았다. */
        record Duplicate() implements Start {}

        /** 한도 초과. 아무것도 기록·출금하지 않았다. sentToday는 오늘 이미 보낸 합계. */
        record Refused(TransferRules.Refusal refusal, long sentToday) implements Start {}

        record Started(UUID txId, Request request, DebitResult debit) implements Start {}
    }

    /** 받는 사람 입금 (메인 스레드). false는 입금되지 않았음이 확실한 실패, 예외는 결과를 모름. */
    @FunctionalInterface
    public interface Deposit {
        boolean deposit(UUID receiver, long amount);
    }

    public sealed interface Settlement {
        /** 출금되지 않았음이 관측됨 (잔액 부족 포함). 입금하지 않았다. */
        record NotDebited() implements Settlement {}

        /** 출금이나 입금 결과를 알 수 없다. */
        record Hold(String reason, String note) implements Settlement {}

        /** 입금이 확실히 실패했다. 환불 대상. */
        record DepositFailed() implements Settlement {}

        /** 입금했다. receiverOnline이면 바로 알린다. */
        record Deposited(boolean receiverOnline) implements Settlement {}
    }

    public enum Result { CONFIRMED, CANCELLED, REFUNDED, HELD }

    private static final class Refusal extends RuntimeException {
        private final TransferRules.Refusal refusal;
        private final long sent;

        Refusal(TransferRules.Refusal refusal, long sent) {
            super(null, null, false, false);
            this.refusal = refusal;
            this.sent = sent;
        }
    }

    private final EconomyTransactionRepository journal;
    private final ReceiptPayments payments;
    private final InFlightTransactions inFlight;
    private final BankStorage storage;
    private final MoneyLedger ledger;
    private final RevenueSink revenue;
    private volatile TransferRules rules;
    private final ZoneId zone;
    private final Clock clock;
    private final Supplier<UUID> ids;

    public BankTransferService(EconomyTransactionRepository journal, ReceiptPayments payments,
                               InFlightTransactions inFlight, BankStorage storage, MoneyLedger ledger,
                               RevenueSink revenue, TransferRules rules, ZoneId zone, Clock clock, Supplier<UUID> ids) {
        this.journal = journal;
        this.payments = payments;
        this.inFlight = inFlight;
        this.storage = storage;
        this.ledger = ledger;
        this.revenue = revenue;
        this.rules = rules;
        this.zone = zone;
        this.clock = clock;
        this.ids = ids;
    }

    public TransferRules rules() {
        return rules;
    }

    /** 한도·수수료를 바꾼다 (설정 다시 읽기). 이미 접수한 송금은 접수 때 값을 쓴다. */
    public void rules(TransferRules rules) {
        this.rules = Objects.requireNonNull(rules);
    }

    public boolean available() {
        return payments.available();
    }

    /** 오늘(설정 시간대) 날짜 번호. 1일 한도 기준. */
    public long today() {
        return LocalDate.ofInstant(clock.instant(), zone).toEpochDay();
    }

    /** ① [비동기] 기록 커밋 후 출금. 기록이 실패하면 예외이며 출금하지 않는다. */
    public Start start(Connection connection, Request request) throws SQLException {
        var txId = ids.get();
        inFlight.register(txId);
        try {
            var now = clock.instant();
            var day = today();
            var transaction = new NewTransaction(txId, TX_TYPE, request.sender(), SCOPE, request.currency(),
                    BigDecimal.valueOf(request.debit()), params(request));
            var intent = new Event("INTENT", ActorType.PLAYER, request.sender(), Outcome.OK, null, null, null, null);
            Start refused;
            try {
                refused = JdbcTransaction.run(connection, c -> {
                    if (journal.begin(c, transaction, intent, now) instanceof BeginResult.Duplicate) {
                        return new Start.Duplicate();
                    }
                    // 미완료 송금은 보낸 사람마다 하나라서, 시작한 뒤에 센 합계에는 다른 진행 중 송금이 끼어들 수 없다.
                    long sent = storage.sentOn(c, request.sender(), day);
                    var refusal = rules.check(request.amount(), sent);
                    if (refusal.isPresent()) {
                        throw new Refusal(refusal.get(), sent); // 거래 행까지 되돌린다
                    }
                    storage.insertTransfer(c, new BankStorage.Transfer(txId, request.sender(), request.receiver(),
                            request.receiverName(), request.amount(), request.fee(), day, now.toEpochMilli()));
                    return null;
                });
            } catch (Refusal refusal) {
                refused = new Start.Refused(refusal.refusal, refusal.sent);
            }
            if (refused != null) {
                inFlight.release(txId);
                return refused;
            }
            inFlight.advance(txId, Stage.DEBITING, Materials.UNTOUCHED, null);
            var debit = payments.debitTransfer(request.sender(), request.currency(),
                    BigDecimal.valueOf(request.debit()), ReceiptReference.of(txId));
            inFlight.advance(txId, Stage.DEBIT_RETURNED, Materials.UNTOUCHED, debit.outcome().name());
            return new Start.Started(txId, request, debit);
        } catch (SQLException | RuntimeException | Error e) {
            inFlight.release(txId);
            throw e;
        }
    }

    /** ② [메인] 출금이 확인된 경우에만 입금한다. */
    public Settlement settle(Start.Started started, Deposit deposit, boolean receiverOnline) {
        var settlement = settleOnce(started, deposit, receiverOnline);
        inFlight.advance(started.txId(), Stage.SETTLED, materialsOf(settlement), started.debit().outcome() + " " + settlement);
        return settlement;
    }

    private Settlement settleOnce(Start.Started started, Deposit deposit, boolean receiverOnline) {
        var outcome = started.debit().outcome();
        if (outcome == DebitOutcome.NOT_DEBITED || outcome == DebitOutcome.NOT_ATTEMPTED) {
            return new Settlement.NotDebited();
        }
        if (outcome != DebitOutcome.DEBITED) {
            return new Settlement.Hold(RECEIPT_UNKNOWN, null);
        }
        inFlight.advance(started.txId(), Stage.SETTLING, Materials.UNCERTAIN, outcome.name());
        var request = started.request();
        boolean deposited;
        try {
            deposited = deposit.deposit(request.receiver(), request.amount());
        } catch (RuntimeException e) {
            return new Settlement.Hold(DEPOSIT_UNKNOWN, summary(e));
        }
        return deposited ? new Settlement.Deposited(receiverOnline) : new Settlement.DepositFailed();
    }

    /** ③ [비동기] 결과 기록 (입금 실패면 먼저 환불). 끝나면 진행 중 등록을 해제한다. */
    public Result record(Connection connection, Start.Started started, Settlement settlement) throws SQLException {
        try {
            inFlight.advance(started.txId(), Stage.RECORDING_RESULT, materialsOf(settlement),
                    started.debit().outcome() + " " + settlement);
            return recordOnce(connection, started, settlement);
        } finally {
            inFlight.release(started.txId());
        }
    }

    private Result recordOnce(Connection connection, Start.Started started, Settlement settlement) throws SQLException {
        var tx = started.txId();
        var request = started.request();
        // 환불은 Provider I/O라 DB 트랜잭션 밖에서 한다. 같은 영수증은 한 번만 환불된다.
        ReceiptState refundState = null;
        if (settlement instanceof Settlement.DepositFailed) {
            refundState = refund(request.sender(), request.currency(), tx);
        }
        var refunded = refundState;
        return JdbcTransaction.run(connection, c -> {
            var now = clock.instant();
            var debitEvent = debitEvent(started.debit());
            switch (settlement) {
                case Settlement.NotDebited ignored -> {
                    require(journal.transition(c, tx, 1, new Change.Close(TransactionState.CANCELLED), debitEvent, now), tx);
                    return Result.CANCELLED;
                }
                case Settlement.Hold hold -> {
                    require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now), tx);
                    require(journal.transition(c, tx, 2, new Change.Hold(hold.reason()),
                            system("HELD", Outcome.UNKNOWN, null, hold.note() == null ? hold.reason() : hold.note()), now), tx);
                    return Result.HELD;
                }
                case Settlement.DepositFailed ignored -> {
                    require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now), tx);
                    if (refunded == ReceiptState.REFUNDED) {
                        require(journal.transition(c, tx, 2, new Change.Close(TransactionState.CANCELLED),
                                system("REFUNDED", Outcome.OK, refunded, "입금 실패, 영수증 환불"), now), tx);
                        return Result.REFUNDED;
                    }
                    require(journal.transition(c, tx, 2, new Change.Hold(REFUND_FAILED),
                            system("HELD", Outcome.UNKNOWN, refunded, "입금 실패, 환불 확인 안 됨"), now), tx);
                    return Result.HELD;
                }
                case Settlement.Deposited deposited -> {
                    require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now), tx);
                    require(journal.transition(c, tx, 2, new Change.Close(TransactionState.CONFIRMED),
                            system("DEPOSITED", Outcome.OK, null, null), now), tx);
                    confirmEffects(c, tx, request);
                    if (deposited.receiverOnline()) {
                        storage.markNotified(c, tx);
                    }
                    return Result.CONFIRMED;
                }
            }
        });
    }

    /** 확정과 같은 트랜잭션: 수수료 국고 귀속과 장부 두 줄. */
    private void confirmEffects(Connection c, UUID tx, Request request) throws SQLException {
        if (request.fee() > 0) {
            revenue.credit(c, tx, FEE_SOURCE, BigDecimal.valueOf(request.fee()), clock.instant());
        }
        var memo = request.fee() > 0 ? "fee:" + request.fee() : null;
        ledger.append(c, request.sender(), LedgerKind.TRANSFER_OUT, BigDecimal.valueOf(-request.debit()),
                request.receiverName(), "transfer:" + tx + ":out", memo);
        ledger.append(c, request.receiver(), LedgerKind.TRANSFER_IN, BigDecimal.valueOf(request.amount()),
                request.senderName(), "transfer:" + tx + ":in", null);
    }

    /** 운영진 해소 결과. */
    public enum Resolution { DONE, NOT_FOUND, NOT_PENDING, IN_FLIGHT, RACED, REFUND_UNCONFIRMED }

    /**
     * [비동기] 운영진 해소: MeowEco 기록으로 받는 사람 입금을 확인했다 → 확정 (수수료·장부 포함, 입금은 하지 않는다).
     *
     * @param admin 운영진 UUID, 콘솔이면 null
     */
    public Resolution resolveDeposited(Connection connection, UUID tx, UUID admin, String reason) throws SQLException {
        if (!claim(tx)) {
            return Resolution.IN_FLIGHT;
        }
        try {
            return confirmByAdmin(connection, tx, admin, reason);
        } finally {
            inFlight.release(tx);
        }
    }

    /**
     * 해소하는 동안 거래를 진행 중으로 표시한다. 같은 거래의 다른 해소(입금 확인·환불)와 시작 점검이 함께 들어오지 못한다
     * (QA 2026-12-17: 환불과 확정이 겹치면 돈이 두 번 나간다).
     */
    private boolean claim(UUID tx) {
        try {
            inFlight.register(tx);
            return true;
        } catch (IllegalStateException alreadyActive) {
            return false;
        }
    }

    private Resolution confirmByAdmin(Connection connection, UUID tx, UUID admin, String reason) throws SQLException {
        return JdbcTransaction.run(connection, c -> {
            var row = journal.find(c, tx);
            var transfer = storage.transfer(c, tx);
            if (row.isEmpty() || transfer.isEmpty() || !row.get().txType().equals(TX_TYPE)) {
                return Resolution.NOT_FOUND;
            }
            if (row.get().state() != TransactionState.INTENT) {
                return Resolution.NOT_PENDING;
            }
            var event = adminEvent("ADMIN_DEPOSITED", admin, null, reason);
            if (!journal.transition(c, tx, row.get().lastSeq(), new Change.Close(TransactionState.CONFIRMED), event,
                    clock.instant())) {
                return Resolution.RACED;
            }
            confirmEffects(c, tx, requestOf(transfer.get(), row.get().currency(), names(row.get().params())));
            return Resolution.DONE;
        });
    }

    /** [비동기] 운영진 해소: 입금되지 않았음을 확인했다 → 영수증 환불 후 취소. 환불이 확인되지 않으면 바꾸지 않는다. */
    public Resolution resolveRefund(Connection connection, UUID tx, UUID admin, String reason) throws SQLException {
        if (!claim(tx)) {
            return Resolution.IN_FLIGHT;
        }
        try {
            return refundByAdmin(connection, tx, admin, reason);
        } finally {
            inFlight.release(tx);
        }
    }

    private Resolution refundByAdmin(Connection connection, UUID tx, UUID admin, String reason) throws SQLException {
        var row = journal.find(connection, tx);
        if (row.isEmpty() || !row.get().txType().equals(TX_TYPE)) {
            return Resolution.NOT_FOUND;
        }
        if (row.get().state() != TransactionState.INTENT) {
            return Resolution.NOT_PENDING;
        }
        var state = refund(row.get().playerId(), row.get().currency(), tx);
        if (state != ReceiptState.REFUNDED) {
            return Resolution.REFUND_UNCONFIRMED;
        }
        var expected = row.get().lastSeq();
        return JdbcTransaction.run(connection, c -> journal.transition(c, tx, expected,
                new Change.Close(TransactionState.CANCELLED), adminEvent("ADMIN_REFUNDED", admin, state, reason),
                clock.instant()) ? Resolution.DONE : Resolution.RACED);
    }

    /** 환불을 요청하고 영수증 상태를 다시 읽는다. */
    private ReceiptState refund(UUID sender, String currency, UUID tx) {
        var reference = ReceiptReference.of(tx);
        payments.refund(sender, currency, reference);
        return payments.lookup(sender, currency, reference).state();
    }

    static Materials materialsOf(Settlement settlement) {
        return switch (settlement) {
            case Settlement.NotDebited ignored -> Materials.UNTOUCHED;
            case Settlement.Hold hold -> hold.reason().equals(DEPOSIT_UNKNOWN) ? Materials.UNCERTAIN : Materials.UNTOUCHED;
            case Settlement.DepositFailed ignored -> Materials.UNTOUCHED;
            case Settlement.Deposited ignored -> Materials.TAKEN;
        };
    }

    static String params(Request request) {
        var params = new LinkedHashMap<String, Object>();
        params.put("sender_name", request.senderName());
        params.put("receiver", request.receiver().toString());
        params.put("receiver_name", request.receiverName());
        params.put("amount", request.amount());
        params.put("fee", request.fee());
        return GSON.toJson(params);
    }

    /** 거래 params에서 보낸 사람 이름. 없으면 빈 문자열. */
    private static String names(String params) {
        try {
            var map = GSON.fromJson(params, java.util.Map.class);
            var name = map == null ? null : map.get("sender_name");
            return name == null ? "" : name.toString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static Request requestOf(BankStorage.Transfer transfer, String currency, String senderName) {
        return new Request(transfer.sender(), senderName, transfer.receiver(), transfer.receiverName(),
                transfer.amount(), transfer.fee(), Optional.ofNullable(currency).orElse(""));
    }

    private static Event debitEvent(DebitResult debit) {
        var outcome = switch (debit.outcome()) {
            case DEBITED -> Outcome.OK;
            case NOT_DEBITED, NOT_ATTEMPTED -> Outcome.FAILED;
            case UNKNOWN -> Outcome.UNKNOWN;
        };
        return new Event("DEBIT_RESULT", ActorType.SYSTEM, null, outcome, debit.observed(), null, null,
                truncate(debit.outcome() + " " + Objects.toString(debit.detail(), "")));
    }

    private static Event adminEvent(String type, UUID admin, ReceiptState receipt, String reason) {
        return new Event(type, admin == null ? ActorType.CONSOLE : ActorType.ADMIN, admin, Outcome.OK, receipt,
                null, null, truncate(reason));
    }

    private static Event system(String type, Outcome outcome, ReceiptState receipt, String note) {
        return Event.system(type, outcome, receipt, truncate(note));
    }

    private static void require(boolean transitioned, UUID tx) {
        if (!transitioned) {
            throw new IllegalStateException("거래 상태가 예상과 달라 결과를 기록하지 않았습니다: " + tx);
        }
    }

    private static String truncate(String value) {
        return value == null || value.length() <= 500 ? value : value.substring(0, 500);
    }

    private static String summary(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }
}
