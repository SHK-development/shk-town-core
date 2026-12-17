package kr.shkworld.shktown.service.transit;

import com.google.gson.Gson;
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
import kr.shkworld.shktown.core.transit.TransitMode;
import kr.shkworld.shktown.core.transit.TripPolicy;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository.BeginResult;
import kr.shkworld.shktown.service.treasury.RevenueSink;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 교통 요금의 영수증 결제와 작업 기록 (TRANSIT-REQ-040·041). 아이템 구매({@link kr.shkworld.shktown.service.economy.ItemPurchaseService})와
 * 같은 3단계이며 "지급" 자리에 "이동"이 들어간다.
 * <ol>
 *   <li>{@link #start} [비동기]: 잔액을 본 뒤(부족하면 기록·출금 없이 거절) 의도 기록(INTENT) 커밋, 같은 스레드에서 영수증 출금.</li>
 *   <li>{@link #beforeMove} / {@link #afterMove} [메인]: 출금이 확인된 경우에만 이동한다. 이동 자체는 호출자가 한다.</li>
 *   <li>{@link #record} [비동기]: 결과 기록. 이동했으면 확정, 출금이 없었으면 취소, 이동하지 못했으면 <b>환불</b> 후 취소.</li>
 * </ol>
 *
 * <p>요금이 정확히 한 번만 빠지도록 출금 영수증 reference는 거래 id이고, 같은 구간의 미완료 거래가 있으면 새 요청을 받지 않는다
 * (scopeKey). 요금은 이동이 끝난 뒤에만 확정(CONFIRMED)되며 그때 수입 훅({@link RevenueSink})이 불린다. 환불·취소 건은 수입도
 * 장부도 남지 않는다.
 *
 * <p>경찰 이동 이용료({@code POLICE_TELEPORT_FEE})도 {@link #TripFareService(String, EconomyTransactionRepository, ReceiptPayments,
 * InFlightTransactions, Clock, Supplier, RevenueSink)}로 같은 절차를 쓴다: 거래 유형과 수입 훅만 다르다.
 *
 * <p>출금 뒤 기록 전에 서버가 멈추면 거래는 INTENT로 남는다 (REQ-041의 복구 기록). 원래 점검({@code TransactionRecoveryService})이
 * 보류하고, 운영진이 params의 구간과 영수증을 보고 환불 또는 보정 후 닫는다. 이동 여부를 자동으로 알 수 없어 자동 환불하지 않는다.
 */
public final class TripFareService {
    public static final String TX_TYPE = "TRANSIT_FARE";

    /** 보류 사유 (hold_reason). */
    public static final String RECEIPT_UNKNOWN = "RECEIPT_UNKNOWN";
    public static final String REFUND_FAILED = "REFUND_FAILED";

    private static final Gson GSON = new Gson();
    /** economy_transactions.scope_key 열 길이. */
    static final int SCOPE_KEY_MAX = 64;

    /**
     * scopeKey는 같은 구간({@code kind}, from, to)을 가리켜 같은 구간의 진행 중 거래 하나만 허용한다.
     * {@code kind}는 이동 수단의 키(교통은 {@link TransitMode#key}, 경찰 이동은 {@code police-tp})다.
     */
    public record Request(UUID playerId, String kind, String from, String to, long fare, String currency) {
        public Request(UUID playerId, TransitMode mode, String from, String to, long fare, String currency) {
            this(playerId, mode.key(), from, to, fare, currency);
        }

        public Request {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(currency, "currency");
            if (fare < 1) {
                throw new IllegalArgumentException("요금은 1 이상이어야 합니다.");
            }
        }

        /**
         * 짧으면 읽기 좋은 {@code kind:from:to}. economy_transactions.scope_key가 64자라 넘으면
         * {@code kind#해시}로 줄인다 ('#'은 레지스트리 id에 쓸 수 없어 두 형태가 겹치지 않는다).
         * 읽을 수 있는 구간 정보는 INTENT params에 그대로 남는다.
         */
        String scopeKey() {
            var readable = kind + ":" + from + ":" + to;
            if (readable.length() <= SCOPE_KEY_MAX) {
                return readable;
            }
            try {
                var digest = java.security.MessageDigest.getInstance("SHA-256")
                        .digest((from + ":" + to).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                return kind + "#" + java.util.HexFormat.of().formatHex(digest, 0, 20);
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    public sealed interface Start {
        /** 잔액이 요금보다 적다. 아무것도 기록·출금하지 않았다. */
        record Insufficient() implements Start {}

        /** 같은 구간의 미완료 거래가 이미 있다. 아무것도 기록·출금하지 않았다. */
        record Duplicate(Optional<UUID> existing) implements Start {}

        record Started(UUID txId, Request request, DebitResult debit) implements Start {}
    }

    /** 이동 시도의 결과 (메인 스레드에서 호출자가 만든다). */
    public sealed interface Move {
        record Moved() implements Move {}

        /** 이동하지 못했다. 플레이어는 출발 위치에 있다. */
        record Failed(String reason) implements Move {}
    }

    public sealed interface Settlement {
        /** 출금이 일어나지 않았음이 관측됨. 이동하지 않았다. */
        record Cancel() implements Settlement {}

        /** 출금 여부를 알 수 없음. 이동하지 않았다. */
        record Hold(String reason, String note) implements Settlement {}

        record Moved() implements Settlement {}

        /** 출금은 확인됐으나 이동하지 못했다 → 환불. */
        record MoveFailed(String reason) implements Settlement {}
    }

    public enum Result {
        /** 이동 완료, 요금 확정. */
        CONFIRMED,
        /** 출금이 없었다. 돈 변화 없음. */
        CANCELLED,
        /** 이동하지 못해 요금을 돌려주고 닫았다 (영수증 REFUNDED 확인). */
        REFUNDED,
        /** 출금 여부 또는 환불을 확인하지 못해 보류. 운영진이 확인한다. */
        HELD
    }

    private final String txType;
    private final EconomyTransactionRepository journal;
    private final ReceiptPayments payments;
    private final InFlightTransactions inFlight;
    private final Clock clock;
    private final Supplier<UUID> ids;
    private final RevenueSink revenue;

    public TripFareService(EconomyTransactionRepository journal, ReceiptPayments payments, InFlightTransactions inFlight,
                           Clock clock, Supplier<UUID> ids, RevenueSink revenue) {
        this(TX_TYPE, journal, payments, inFlight, clock, ids, revenue);
    }

    /**
     * 같은 결제 절차를 다른 이동 요금에 쓴다 (경찰 이동 등). {@code txType}은 economy_transactions의 거래 유형이자
     * 확정할 때 수입 훅({@link RevenueSink})에 넘기는 수입원 이름이다.
     */
    public TripFareService(String txType, EconomyTransactionRepository journal, ReceiptPayments payments,
                           InFlightTransactions inFlight, Clock clock, Supplier<UUID> ids, RevenueSink revenue) {
        this.txType = Objects.requireNonNull(txType, "txType");
        this.journal = journal;
        this.payments = payments;
        this.inFlight = inFlight;
        this.clock = clock;
        this.ids = ids;
        this.revenue = revenue;
    }

    public boolean paymentsAvailable() {
        return payments.available();
    }

    /** 지금 쓸 수 있는 잔액. 읽지 못하면 비어 있다 (메인 스레드에서 안내용으로 읽을 수 있다). */
    public Optional<BigDecimal> balance(UUID playerId, String currency) {
        return payments.balance(playerId, currency);
    }

    /** ① [비동기] 잔액 확인 → T1 커밋 → 출금. T1이 실패하면 예외이며 출금하지 않는다 (fail-closed). */
    public Start start(Connection connection, Request request) throws SQLException {
        var balance = payments.balance(request.playerId(), request.currency());
        if (TripPolicy.fundsCheck(request.fare(), balance).isPresent()) {
            return new Start.Insufficient();
        }
        var txId = ids.get();
        inFlight.register(txId);
        try {
            var price = BigDecimal.valueOf(request.fare());
            var transaction = new NewTransaction(txId, txType, request.playerId(), request.scopeKey(),
                    request.currency(), price, params(request));
            var intent = new Event("INTENT", ActorType.PLAYER, request.playerId(), Outcome.OK, null, null, null, null);
            var begun = JdbcTransaction.run(connection, c -> journal.begin(c, transaction, intent, clock.instant()));
            if (begun instanceof BeginResult.Duplicate duplicate) {
                inFlight.release(txId);
                return new Start.Duplicate(duplicate.existing());
            }
            inFlight.advance(txId, Stage.DEBITING, Materials.UNTOUCHED, null);
            var debit = payments.debit(request.playerId(), request.currency(), price, ReceiptReference.of(txId));
            inFlight.advance(txId, Stage.DEBIT_RETURNED, Materials.UNTOUCHED, debit.outcome().name());
            return new Start.Started(txId, request, debit);
        } catch (SQLException | RuntimeException | Error e) {
            inFlight.release(txId);
            throw e;
        }
    }

    /**
     * ② [메인] 출금 결과로 이동해도 되는지 정한다. 비어 있으면 이동해도 된다 (출금 확인됨). 값이 있으면 이동하지 않고
     * 그 정산으로 {@link #record}한다.
     */
    public Optional<Settlement> beforeMove(Start.Started started) {
        var outcome = started.debit().outcome();
        if (outcome == DebitOutcome.NOT_DEBITED || outcome == DebitOutcome.NOT_ATTEMPTED) {
            return settled(started, new Settlement.Cancel());
        }
        if (outcome != DebitOutcome.DEBITED) {
            return settled(started, new Settlement.Hold(RECEIPT_UNKNOWN, null));
        }
        inFlight.advance(started.txId(), Stage.SETTLING, Materials.UNTOUCHED, outcome.name());
        return Optional.empty();
    }

    /** ② [메인] 이동 결과를 정산으로 바꾼다. {@link #beforeMove}가 비어 있던 거래에만 부른다. */
    public Settlement afterMove(Start.Started started, Move move) {
        var settlement = switch (move) {
            case Move.Moved ignored -> (Settlement) new Settlement.Moved();
            case Move.Failed failed -> new Settlement.MoveFailed(failed.reason());
        };
        settled(started, settlement);
        return settlement;
    }

    private Optional<Settlement> settled(Start.Started started, Settlement settlement) {
        inFlight.advance(started.txId(), Stage.SETTLED, Materials.UNTOUCHED, started.debit().outcome() + " " + settlement);
        return Optional.of(settlement);
    }

    /** ③ [비동기] 결과를 기록한다. 이동 실패면 환불한다. 끝나면 진행 중 등록을 해제한다. */
    public Result record(Connection connection, Start.Started started, Settlement settlement) throws SQLException {
        try {
            inFlight.advance(started.txId(), Stage.RECORDING_RESULT, Materials.UNTOUCHED,
                    started.debit().outcome() + " " + settlement);
            return recordOnce(connection, started, settlement);
        } finally {
            inFlight.release(started.txId());
        }
    }

    private Result recordOnce(Connection connection, Start.Started started, Settlement settlement) throws SQLException {
        var tx = started.txId();
        var debitEvent = debitEvent(started.debit());
        return switch (settlement) {
            case Settlement.Cancel ignored -> JdbcTransaction.run(connection, c -> {
                require(journal.transition(c, tx, 1, new Change.Close(TransactionState.CANCELLED), debitEvent, now()), tx);
                return Result.CANCELLED;
            });
            case Settlement.Hold hold -> JdbcTransaction.run(connection, c -> {
                require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now()), tx);
                require(journal.transition(c, tx, 2, new Change.Hold(hold.reason()),
                        system("HELD", Outcome.UNKNOWN, null, hold.note() == null ? hold.reason() : hold.note()), now()), tx);
                return Result.HELD;
            });
            case Settlement.Moved ignored -> JdbcTransaction.run(connection, c -> {
                require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now()), tx);
                require(journal.transition(c, tx, 2, new Change.Close(TransactionState.CONFIRMED),
                        system("MOVED", Outcome.OK, null, null), now()), tx);
                revenue.credit(c, tx, txType, BigDecimal.valueOf(started.request().fare()), now());
                return Result.CONFIRMED;
            });
            case Settlement.MoveFailed failed -> refund(connection, started, debitEvent, failed.reason());
        };
    }

    /**
     * 이동 실패 기록 → 환불·영수증 확인 → 닫기. 환불을 확인하기 전에는 닫지 않는다: 기록 뒤 환불 전에 멈추면 INTENT에
     * 결과 이벤트가 남아 점검이 보류한다 (STALE_WITH_RESULTS).
     */
    private Result refund(Connection connection, Start.Started started, Event debitEvent, String reason)
            throws SQLException {
        var tx = started.txId();
        JdbcTransaction.run(connection, c -> {
            require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now()), tx);
            require(journal.transition(c, tx, 2, new Change.Append(),
                    system("MOVE_FAILED", Outcome.FAILED, null, reason), now()), tx);
            return null;
        });
        var state = refundAndLookup(started);
        return JdbcTransaction.run(connection, c -> {
            if (state == ReceiptState.REFUNDED) {
                require(journal.transition(c, tx, 3, new Change.Close(TransactionState.CANCELLED),
                        system("REFUNDED", Outcome.OK, state, reason), now()), tx);
                return Result.REFUNDED;
            }
            require(journal.transition(c, tx, 3, new Change.Hold(REFUND_FAILED),
                    system("HELD", Outcome.UNKNOWN, state, "환불 확인 안 됨: " + reason), now()), tx);
            return Result.HELD;
        });
    }

    private ReceiptState refundAndLookup(Start.Started started) {
        var request = started.request();
        var reference = ReceiptReference.of(started.txId());
        try {
            payments.refund(request.playerId(), request.currency(), reference);
            return payments.lookup(request.playerId(), request.currency(), reference).state();
        } catch (RuntimeException e) {
            return ReceiptState.UNAVAILABLE;
        }
    }

    private java.time.Instant now() {
        return clock.instant();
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

    private static Event system(String type, Outcome outcome, ReceiptState receipt, String note) {
        return Event.system(type, outcome, receipt, truncate(note));
    }

    private static void require(boolean transitioned, UUID tx) {
        if (!transitioned) {
            throw new IllegalStateException("거래 상태가 예상과 달라 결과를 기록하지 않았습니다: " + tx);
        }
    }

    static String params(Request request) {
        var params = new LinkedHashMap<String, Object>();
        params.put("mode", request.kind());
        params.put("from", request.from());
        params.put("to", request.to());
        params.put("fare", request.fare());
        params.put("currency", request.currency());
        return GSON.toJson(params);
    }

    private static String truncate(String value) {
        return value == null || value.length() <= 500 ? value : value.substring(0, 500);
    }
}
