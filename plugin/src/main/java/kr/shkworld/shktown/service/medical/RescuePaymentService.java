package kr.shkworld.shktown.service.medical;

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
import kr.shkworld.shktown.core.medical.MedicalFees.Split;
import kr.shkworld.shktown.core.medical.RescueRecovery;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository.BeginResult;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * 119 응급구조 선결제·일반 치료비의 돈 처리 (medical.md MEDICAL-REQ-001·002·006~008·010·011, 개발자 결정 2026-12-17
 * A안, 치료는 {@link Service#TREATMENT}로 같은 방식). Bukkit에
 * 의존하지 않으며, 입금({@link Payout})을 뺀 모든 메서드는 DB·Provider I/O를 하므로 <b>비동기 스레드</b>에서 부른다.
 *
 * <p>거래 하나({@link Service#txType()})가 신고(치료) 하나다. 상태는 송금과 같은 영수증 방식이다.
 * <ol>
 *   <li>{@link #prepay}: 낼 사람(대상 → 부족하면 신고자)을 고르고, 거래 행(INTENT)을 커밋한 뒤 영수증 출금. 출금되면
 *       {@value RescueRecovery#DEBIT_RESULT} 이벤트를 더하고 INTENT로 둔다(= 보관 중).</li>
 *   <li>구조 실패 종료: {@link #refund} — 영수증 환불 후 다시 조회해 REFUNDED면 취소로 닫고, 아니면 보류.</li>
 *   <li>구조 성공: {@link #beginPayout}으로 {@value RescueRecovery#PAYOUT_START}를 먼저 커밋한 뒤(D-005 F: 되돌릴 수
 *       없는 입금 전에 기록) 메인 스레드에서 구급대원 몫을 입금하고, {@link #finishPayout}이 확정과 같은 트랜잭션에서
 *       중앙 국고 몫·장부를 쓴다. 입금 결과를 모르면 보류한다.</li>
 *   <li>서버가 꺼진 뒤: {@link #recover} — {@link RescueRecovery} 판정대로 환불·취소·보류.</li>
 * </ol>
 *
 * <p>보관 중인 거래는 진행 중 등록({@link InFlightTransactions})에 두지 않는다(안전 종료가 신고가 끝날 때까지 기다리게
 * 되므로). 대신 자동 점검은 이 유형을 건너뛰고, 관리자 해소는 보류된 것만 받는다
 * ({@code TransactionRecoveryService.SELF_RECOVERED_TYPES}). I/O를 하는 동안만 진행 중으로 등록한다.
 */
public final class RescuePaymentService {
    public static final String TX_TYPE = "MEDICAL_RESCUE";
    public static final String TREATMENT_TX_TYPE = "MEDICAL_TREATMENT";

    /**
     * 같은 보관·정산·환불 방식을 쓰는 의료 서비스 종류. txType은 거래 유형이자 중앙 국고 입금 출처, counterpart는 장부 상대,
     * ref는 장부 참조 접두어다.
     */
    public record Service(String txType, String counterpart, String ref) {
        /** 119 응급구조 (MEDICAL-REQ-001·002·006~008). */
        public static final Service RESCUE = new Service(TX_TYPE, "119", "rescue");
        /** 일반 치료 (MEDICAL-REQ-010·011). 낼 사람은 치료받는 사람뿐이다(target == reporter). */
        public static final Service TREATMENT = new Service(TREATMENT_TX_TYPE, "의료청 치료", "treatment");

        public Service {
            Objects.requireNonNull(txType, "txType");
            Objects.requireNonNull(counterpart, "counterpart");
            Objects.requireNonNull(ref, "ref");
        }
    }

    public static final String HOLD_RECEIPT_UNKNOWN = "RECEIPT_UNKNOWN";
    public static final String HOLD_REFUND_FAILED = "REFUND_FAILED";
    public static final String HOLD_PAYOUT_FAILED = "PAYOUT_FAILED";
    public static final String HOLD_PAYOUT_UNKNOWN = RescueRecovery.HOLD_PAYOUT_UNKNOWN;
    /** 선결제 시작 시도 횟수. 연속 보류 행은 이보다 하나 적게(7개) 건너뛰고, 8번째 보류를 만나면 Busy(관리자 해소가 밀린 상태). */
    static final int MAX_HELD_SKIPS = 8;

    /** 보관 중인 선결제. seq는 마지막으로 쓴 이벤트 순번(다음 전이의 기대값). */
    public record Escrow(UUID txId, UUID payer, UUID target, UUID reporter, long fee, String currency, int seq) {
        public Escrow {
            Objects.requireNonNull(txId, "txId");
            Objects.requireNonNull(payer, "payer");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(currency, "currency");
        }

        Escrow next() {
            return new Escrow(txId, payer, target, reporter, fee, currency, seq + 1);
        }
    }

    public sealed interface Prepay {
        record Paid(Escrow escrow) implements Prepay {}

        /** 대상·신고자 모두 돈이 부족하다(또는 출금되지 않음이 확인됨). 거래는 취소로 닫혔다. */
        record Insufficient() implements Prepay {}

        /** 같은 낸 사람·대상의 미종료 선결제가 이미 있다. 아무것도 쓰지 않았다. */
        record Busy() implements Prepay {}

        /** 출금 여부를 모른다. 거래를 보류했고 신고는 열지 않는다. */
        record Unknown(UUID txId) implements Prepay {}
    }

    public enum Result {
        REFUNDED, CANCELLED, CONFIRMED, HELD,
        /** 거래가 이미 다른 처리로 닫히거나 보류됐다. 돈을 움직이지 않았다. */
        NOT_OPEN,
        /** 영수증을 조회할 수 없어 건드리지 않았다 (복구만). */
        SKIPPED
    }

    /** 구급대원 몫 입금 (메인 스레드, Vault). true 입금됨, false 입금되지 않음이 확실함, 예외는 결과 모름. */
    @FunctionalInterface
    public interface Payout {
        boolean deposit(UUID medic, long amount);
    }

    public sealed interface PayoutResult {
        record Deposited() implements PayoutResult {}

        record Failed() implements PayoutResult {}

        record Unknown(String note) implements PayoutResult {}
    }

    /** 중앙 국고 입금 (확정 트랜잭션 안). 같은 거래는 한 번만 들어가야 한다. */
    @FunctionalInterface
    public interface Treasury {
        void deposit(Connection c, UUID txId, long amount, Instant now) throws SQLException;
    }

    /** 장부 한 줄 (bank.md 거래 내역). 없으면 쓰지 않는다. */
    @FunctionalInterface
    public interface Ledger {
        void append(Connection c, UUID player, LedgerKind kind, BigDecimal amount, String counterpart, String ref)
                throws SQLException;

        Ledger NONE = (c, player, kind, amount, counterpart, ref) -> {};
    }

    /**
     * 기동 복구 결과. ran이 false면 Provider를 쓸 수 없어 아무것도 보지 않았다(나중에 다시 해야 한다). failed는 행별 오류로
     * 건너뛴 수(그대로 미종료로 남아 다음 복구 때 다시 본다).
     */
    public record RecoveryReport(boolean ran, int examined, int refunded, int cancelled, int held, int skipped,
                                 int failed) {
        static final RecoveryReport NOT_RUN = new RecoveryReport(false, 0, 0, 0, 0, 0, 0);
    }

    private final Service service;
    private final EconomyTransactionRepository journal;
    private final ReceiptPayments payments;
    private final InFlightTransactions inFlight;
    private final Treasury treasury;
    private final Ledger ledger;
    private final Clock clock;
    private final Supplier<UUID> ids;
    private volatile BiConsumer<UUID, Exception> failures = (tx, e) -> {};

    public RescuePaymentService(EconomyTransactionRepository journal, ReceiptPayments payments,
                                InFlightTransactions inFlight, Treasury treasury, Ledger ledger, Clock clock,
                                Supplier<UUID> ids) {
        this(Service.RESCUE, journal, payments, inFlight, treasury, ledger, clock, ids);
    }

    public RescuePaymentService(Service service, EconomyTransactionRepository journal, ReceiptPayments payments,
                                InFlightTransactions inFlight, Treasury treasury, Ledger ledger, Clock clock,
                                Supplier<UUID> ids) {
        this.service = Objects.requireNonNull(service, "service");
        this.journal = journal;
        this.payments = payments;
        this.inFlight = inFlight;
        this.treasury = treasury;
        this.ledger = ledger;
        this.clock = clock;
        this.ids = ids;
    }

    /** 기동 복구에서 행별로 실패한 것을 알릴 곳 (로그). */
    public void onRecoveryFailure(BiConsumer<UUID, Exception> failures) {
        this.failures = Objects.requireNonNull(failures, "failures");
    }

    public Service service() {
        return service;
    }

    public boolean available() {
        return payments.available();
    }

    /** ① [비동기] 낼 사람을 고르고 선결제. 대상 본인 신고면 target == reporter. */
    public Prepay prepay(Connection connection, UUID target, UUID reporter, long fee, String currency)
            throws SQLException {
        if (fee <= 0) {
            throw new IllegalArgumentException("의료 비용은 0보다 커야 합니다: " + fee);
        }
        var payer = choosePayer(target, reporter, fee, currency);
        if (payer == null) {
            return new Prepay.Insufficient();
        }
        var txId = ids.get();
        inFlight.register(txId);
        try {
            if (!begin(connection, txId, payer, target, reporter, fee, currency)) {
                return new Prepay.Busy();
            }
            inFlight.advance(txId, Stage.DEBITING, Materials.UNTOUCHED, null);
            var debit = payments.debit(payer, currency, BigDecimal.valueOf(fee), ReceiptReference.of(txId));
            inFlight.advance(txId, Stage.RECORDING_RESULT, Materials.UNTOUCHED, debit.outcome().name());
            var escrow = new Escrow(txId, payer, target, reporter, fee, currency, 1);
            return JdbcTransaction.run(connection, c -> recordDebit(c, escrow, debit));
        } finally {
            inFlight.release(txId);
        }
    }

    /**
     * INTENT 행을 커밋한다. 같은 낸 사람·대상의 미종료 행이 있으면 false(Busy)다. 단 그 행이 <b>보류</b>됐으면 건너뛴다:
     * 보류는 관리자 해소를 기다리는 동안 계속 미종료(INTENT)라 중복 방지 키를 쥐고 있어, 그대로 두면 그 대상은 해소될 때까지
     * 119를 부를 수 없고 기절이 사망으로 이어진다 (QA F1 2026-12-17). 보류 행 ID로 이어 붙인 범위 키를 쓰므로, 보류되지 않은
     * 미종료 행에 대해서는 여전히 한 건만 허용된다. 연속 보류는 체인을 따라간다.
     */
    private boolean begin(Connection connection, UUID txId, UUID payer, UUID target, UUID reporter, long fee,
                          String currency) throws SQLException {
        var intent = new Event("INTENT", ActorType.PLAYER, payer, Outcome.OK, null, null, null, null);
        var scope = target.toString();
        for (int attempt = 0; attempt < MAX_HELD_SKIPS; attempt++) {
            var transaction = new NewTransaction(txId, service.txType(), payer, scope, currency, BigDecimal.valueOf(fee),
                    params(target, reporter));
            // 중복이면 MySQL이 트랜잭션을 되돌렸을 수 있어, 시도마다 따로 커밋하고 보류 여부는 새로 읽는다
            var result = JdbcTransaction.run(connection, c -> journal.begin(c, transaction, intent, clock.instant()));
            if (result instanceof BeginResult.Started) {
                return true;
            }
            var existing = ((BeginResult.Duplicate) result).existing();
            if (existing.isEmpty()) {
                return false;
            }
            var row = journal.find(connection, existing.get());
            if (row.isEmpty() || row.get().holdReason() == null) {
                return false;
            }
            scope = afterHeld(target, existing.get());
        }
        return false;
    }

    /** 보류 행 다음의 범위 키. scope_key(64자)에 맞게 보류 ID 앞 16자리만 쓴다. */
    static String afterHeld(UUID target, UUID held) {
        return target + "#" + held.toString().replace("-", "").substring(0, 16);
    }

    /** 대상이 먼저, 부족하면 신고자 (사.②). 잔액을 읽지 못하면 그 사람은 건너뛴다. */
    private UUID choosePayer(UUID target, UUID reporter, long fee, String currency) {
        var need = BigDecimal.valueOf(fee);
        if (payments.balance(target, currency).map(b -> b.compareTo(need) >= 0).orElse(false)) {
            return target;
        }
        if (!reporter.equals(target)
                && payments.balance(reporter, currency).map(b -> b.compareTo(need) >= 0).orElse(false)) {
            return reporter;
        }
        return null;
    }

    private Prepay recordDebit(Connection c, Escrow escrow, DebitResult debit) throws SQLException {
        var now = clock.instant();
        var event = debitEvent(debit);
        var tx = escrow.txId();
        if (debit.outcome() == DebitOutcome.DEBITED) {
            require(journal.transition(c, tx, escrow.seq(), new Change.Append(), event, now), tx);
            // 장부는 지갑과 같은 순간에 맞춘다: 보관 중인 동안 이 출금이 기타 입출금으로 잡히지 않게 (bank.md BANK-REQ-012)
            ledger.append(c, escrow.payer(), LedgerKind.MEDICAL_FEE, BigDecimal.valueOf(-escrow.fee()), service.counterpart(),
                    service.ref() + ":" + tx + ":fee");
            return new Prepay.Paid(escrow.next());
        }
        if (debit.outcome() == DebitOutcome.NOT_DEBITED || debit.outcome() == DebitOutcome.NOT_ATTEMPTED) {
            require(journal.transition(c, tx, escrow.seq(), new Change.Close(TransactionState.CANCELLED), event, now), tx);
            return new Prepay.Insufficient();
        }
        require(journal.transition(c, tx, escrow.seq(), new Change.Append(), event, now), tx);
        require(journal.transition(c, tx, escrow.seq() + 1, new Change.Hold(HOLD_RECEIPT_UNKNOWN),
                Event.system("HELD", Outcome.UNKNOWN, null, "선결제 출금 결과 모름"), now), tx);
        return new Prepay.Unknown(tx);
    }

    /** ② [비동기] 보관한 선결제를 낸 사람에게 돌려준다. why는 종료 사유(기록용). */
    public Result refund(Connection connection, Escrow escrow, String why) throws SQLException {
        var tx = escrow.txId();
        if (!claim(tx)) {
            return Result.NOT_OPEN;
        }
        try {
            // 환불 전에 아직 보관 중인지 확인한다. 이미 닫혔거나 보류됐으면 돈을 움직이지 않는다 (이중 환불 방지).
            if (!stillOpen(connection, escrow)) {
                return Result.NOT_OPEN;
            }
            inFlight.advance(tx, Stage.SETTLING, Materials.UNTOUCHED, "refund");
            var state = refundAndLookup(escrow.payer(), escrow.currency(), tx);
            inFlight.advance(tx, Stage.RECORDING_RESULT, Materials.UNTOUCHED, state.name());
            return JdbcTransaction.run(connection, c -> closeRefund(c, tx, escrow.payer(), escrow.fee(), true,
                    escrow.seq(), state, why));
        } finally {
            inFlight.release(tx);
        }
    }

    /** @param feeRecorded 출금 줄을 장부에 썼는가 (출금 결과 이벤트와 같은 트랜잭션). 썼으면 환불 줄도 쓴다. */
    private Result closeRefund(Connection c, UUID tx, UUID payer, long fee, boolean feeRecorded, int seq,
                               ReceiptState state, String why) throws SQLException {
        var now = clock.instant();
        if (state == ReceiptState.REFUNDED) {
            require(journal.transition(c, tx, seq, new Change.Close(TransactionState.CANCELLED),
                    Event.system("REFUNDED", Outcome.OK, state, truncate(why)), now), tx);
            if (feeRecorded) {
                ledger.append(c, payer, LedgerKind.MEDICAL_FEE, BigDecimal.valueOf(fee),
                        service.counterpart() + " 환불", service.ref() + ":" + tx + ":refund");
            }
            return Result.REFUNDED;
        }
        require(journal.transition(c, tx, seq, new Change.Hold(HOLD_REFUND_FAILED),
                Event.system("HELD", Outcome.UNKNOWN, state, truncate("환불 확인 안 됨: " + why)), now), tx);
        return Result.HELD;
    }

    /**
     * ③-1 [비동기] 구조 성공 정산 시작: 입금 전에 {@value RescueRecovery#PAYOUT_START}를 커밋한다. 이후 서버가 꺼지면
     * 복구는 환불하지 않고 보류한다. 이미 닫혔으면 빈 값(입금하지 않는다).
     */
    public java.util.Optional<Escrow> beginPayout(Connection connection, Escrow escrow, UUID medic) throws SQLException {
        var tx = escrow.txId();
        if (!claim(tx)) {
            return java.util.Optional.empty();
        }
        boolean started = false;
        try {
            started = JdbcTransaction.run(connection, c -> journal.transition(c, tx, escrow.seq(), new Change.Append(),
                    Event.system(RescueRecovery.PAYOUT_START, Outcome.OK, null, "medic=" + medic), clock.instant()));
            if (started) {
                inFlight.advance(tx, Stage.SETTLING, Materials.UNCERTAIN, "payout");
            }
            return started ? java.util.Optional.of(escrow.next()) : java.util.Optional.empty();
        } finally {
            if (!started) {
                inFlight.release(tx);
            }
        }
    }

    /** ③-2 [메인] 구급대원 몫 입금. {@link #beginPayout}이 값을 돌려준 경우에만 부른다. */
    public PayoutResult payout(Escrow escrow, UUID medic, Split split, Payout deposit) {
        if (split.medic() <= 0) {
            return new PayoutResult.Deposited();
        }
        try {
            return deposit.deposit(medic, split.medic()) ? new PayoutResult.Deposited() : new PayoutResult.Failed();
        } catch (RuntimeException e) {
            return new PayoutResult.Unknown(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** ③-3 [비동기] 결과 기록. 입금됐으면 확정 + 중앙 국고 + 장부를 한 트랜잭션에. 아니면 보류. */
    public Result finishPayout(Connection connection, Escrow escrow, UUID medic, Split split,
                               PayoutResult result) throws SQLException {
        var tx = escrow.txId();
        try {
            return JdbcTransaction.run(connection, c -> {
                var now = clock.instant();
                switch (result) {
                    case PayoutResult.Deposited ignored -> {
                        require(journal.transition(c, tx, escrow.seq(), new Change.Close(TransactionState.CONFIRMED),
                                Event.system("PAID", Outcome.OK, null, "medic=" + medic + " share=" + split.medic()
                                        + " treasury=" + split.treasury()), now), tx);
                        if (split.treasury() > 0) {
                            treasury.deposit(c, tx, split.treasury(), now);
                        }
                        if (split.medic() > 0) {
                            ledger.append(c, medic, LedgerKind.MEDICAL_SHARE, BigDecimal.valueOf(split.medic()),
                                    service.counterpart(), service.ref() + ":" + tx + ":medic");
                        }
                        return Result.CONFIRMED;
                    }
                    case PayoutResult.Failed ignored -> {
                        require(journal.transition(c, tx, escrow.seq(), new Change.Hold(HOLD_PAYOUT_FAILED),
                                Event.system("HELD", Outcome.FAILED, null, "구급대원 입금 실패 medic=" + medic), now), tx);
                        return Result.HELD;
                    }
                    case PayoutResult.Unknown unknown -> {
                        require(journal.transition(c, tx, escrow.seq(), new Change.Hold(HOLD_PAYOUT_UNKNOWN),
                                Event.system("HELD", Outcome.UNKNOWN, null, truncate("구급대원 입금 결과 모름: "
                                        + unknown.note())), now), tx);
                        return Result.HELD;
                    }
                }
            });
        } finally {
            inFlight.release(tx);
        }
    }

    /**
     * [비동기] 기동 복구: startedAt 이전에 만든 미종료·미보류 선결제를 {@link RescueRecovery} 판정대로 닫는다. 이 서버에서
     * 진행 중인 거래와 보류된 거래는 건드리지 않는다. Provider를 쓸 수 없으면 아무것도 하지 않는다({@code ran=false}).
     *
     * <p>행 하나의 오류가 나머지 복구를 멈추지 않게 행별로 격리한다 (QA F2 2026-12-17: 다른 처리가 복구 중인 행을 먼저
     * 보류하면 결과 기록의 상태 확인이 예외를 낸다). 돈은 seq 확인으로 두 번 움직이지 않는다. 실패한 행은 미종료로 남는다.
     */
    public RecoveryReport recover(Connection connection, Instant startedAt) throws SQLException {
        if (!payments.available()) {
            return RecoveryReport.NOT_RUN;
        }
        var rows = journal.findOpen(connection, service.txType(), startedAt, 500);
        int refunded = 0, cancelled = 0, held = 0, skipped = 0, failed = 0;
        for (var row : rows) {
            Result result;
            try {
                result = recoverOne(connection, row);
            } catch (SQLException | RuntimeException e) {
                failures.accept(row.txId(), e);
                failed++;
                continue;
            }
            switch (result) {
                case REFUNDED -> refunded++;
                case CANCELLED -> cancelled++;
                case HELD -> held++;
                default -> skipped++;
            }
        }
        return new RecoveryReport(true, rows.size(), refunded, cancelled, held, skipped, failed);
    }

    private Result recoverOne(Connection connection, TransactionRow row) throws SQLException {
        var tx = row.txId();
        if (row.holdReason() != null || !claim(tx)) {
            return Result.NOT_OPEN;
        }
        try {
            var events = new ArrayList<String>();
            for (var event : journal.events(connection, tx)) {
                events.add(event.eventType());
            }
            var receipt = lookup(row);
            var seq = row.lastSeq();
            long fee = row.amount().longValueExact();
            // 출금 결과 이벤트가 있으면 같은 트랜잭션에서 장부 출금 줄도 썼다 (recordDebit)
            boolean feeRecorded = events.contains(RescueRecovery.DEBIT_RESULT);
            var now = clock.instant();
            return switch (RescueRecovery.decide(events, receipt)) {
                case RescueRecovery.Action.Skip ignored -> Result.SKIPPED;
                case RescueRecovery.Action.Hold hold -> transition(connection, tx, seq, new Change.Hold(hold.reason()),
                        Event.system("HELD", Outcome.UNKNOWN, receipt, "기동 복구: " + hold.reason()), Result.HELD, now);
                case RescueRecovery.Action.Cancel ignored -> transition(connection, tx, seq,
                        new Change.Close(TransactionState.CANCELLED),
                        Event.system("AUTO_CANCEL", Outcome.OK, receipt, "기동 복구: 출금 없음"), Result.CANCELLED, now);
                case RescueRecovery.Action.AlreadyRefunded ignored -> JdbcTransaction.run(connection, c ->
                        closeRefund(c, tx, row.playerId(), fee, feeRecorded, seq, receipt, "기동 복구: 이미 환불됨"));
                case RescueRecovery.Action.Refund ignored -> {
                    var state = refundAndLookup(row.playerId(), row.currency(), tx);
                    yield JdbcTransaction.run(connection, c -> closeRefund(c, tx, row.playerId(), fee, feeRecorded, seq,
                            state, "기동 복구 (서버 정지·크래시)"));
                }
            };
        } finally {
            inFlight.release(tx);
        }
    }

    private Result transition(Connection connection, UUID tx, int seq, Change change, Event event, Result ok,
                              Instant now) throws SQLException {
        return JdbcTransaction.run(connection, c -> journal.transition(c, tx, seq, change, event, now) ? ok
                : Result.NOT_OPEN);
    }

    private boolean stillOpen(Connection connection, Escrow escrow) throws SQLException {
        var row = journal.find(connection, escrow.txId());
        return row.isPresent() && row.get().state() == TransactionState.INTENT && row.get().holdReason() == null
                && row.get().lastSeq() == escrow.seq();
    }

    /** 진행 중으로 등록한다. 이미 등록돼 있으면(같은 거래를 다른 작업이 처리 중) false. */
    private boolean claim(UUID tx) {
        try {
            inFlight.register(tx);
            return true;
        } catch (IllegalStateException alreadyActive) {
            return false;
        }
    }

    private ReceiptState refundAndLookup(UUID payer, String currency, UUID tx) {
        var reference = ReceiptReference.of(tx);
        try {
            payments.refund(payer, currency, reference);
            return payments.lookup(payer, currency, reference).state();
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

    private static String params(UUID target, UUID reporter) {
        return "{\"target\":\"" + target + "\",\"reporter\":\"" + reporter + "\"}";
    }

    private static Event debitEvent(DebitResult debit) {
        var outcome = switch (debit.outcome()) {
            case DEBITED -> Outcome.OK;
            case NOT_DEBITED, NOT_ATTEMPTED -> Outcome.FAILED;
            case UNKNOWN -> Outcome.UNKNOWN;
        };
        return new Event(RescueRecovery.DEBIT_RESULT, ActorType.SYSTEM, null, outcome, debit.observed(), null, null,
                truncate(debit.outcome() + " " + Objects.toString(debit.detail(), "")));
    }

    private static void require(boolean transitioned, UUID tx) {
        if (!transitioned) {
            throw new IllegalStateException("거래 상태가 예상과 달라 결과를 기록하지 않았습니다: " + tx);
        }
    }

    private static String truncate(String value) {
        return value == null || value.length() <= 500 ? value : value.substring(0, 500);
    }
}
