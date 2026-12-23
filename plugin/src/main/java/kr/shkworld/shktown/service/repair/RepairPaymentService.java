package kr.shkworld.shktown.service.repair;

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
 * 수리비의 영수증 결제와 작업 기록 (REPAIR-REQ-012/022/035). {@link kr.shkworld.shktown.service.economy.ItemPurchaseService}와
 * 같은 3단계이고 "지급" 자리에서 장비에 결과를 반영한다:
 * <ol>
 *   <li>{@link #start} [비동기]: 의도 기록(INTENT) 커밋 후 같은 스레드에서 영수증 출금.</li>
 *   <li>{@link #settle} [메인]: 출금이 확인된 경우에만 {@link Delivery#apply}로 난수를 한 번 굴려 결과를 반영한다.</li>
 *   <li>{@link #record} [비동기]: 결과 기록 (CONFIRMED / CANCELLED / 보류). 확정할 때 수리비가 싱크로 장부에 남는다.</li>
 * </ol>
 *
 * <p>출금이 반영보다 먼저이므로 비정상 종료는 "돈만 빠지는" 방향이고 장비가 복제되거나 공짜로 고쳐지는 경로는 없다.
 * 출금이 확인됐지만 장비를 바꾸기 <b>전에</b> 어긋남이 드러나면(장비 이동·내구도 변화, 플레이어 퇴장) 수리비를 환불하고 취소한다
 * ({@link Settlement.Refund}, TripFareService와 같은 방식: 환불 요청 → 영수증 REFUNDED 확인 → 닫기, 확인하지 못하면 보류).
 * 장비를 바꾼 <b>뒤</b>의 실패는 환불하면 수리가 공짜가 되므로 {@link #APPLY_FAILED}로 보류한다.
 * 같은 플레이어의 진행 중인 수리는 하나뿐이다 (scopeKey). 수리비는 성공·보존·파괴 모두 차감한다. 도구
 * 수리비는 귀속 비율 {@code treasury.revenue-percent.REPAIR_FEE}를 정하기 전까지 국고로 가지 않고, 의류·악세사리 수리비는 정해진
 * 금액({@link Request#treasury})이 간다. 자동 환불·재시도는 하지 않는다 (운영진 확인).
 */
public final class RepairPaymentService {
    public static final String TX_TYPE = "REPAIR_FEE";

    /** 보류 사유 (hold_reason). */
    public static final String RECEIPT_UNKNOWN = "RECEIPT_UNKNOWN";
    /**
     * 장비를 바꾸기 시작한 뒤 반영이 실패했다. 돈은 빠졌고 장비는 이미 바뀌었을 수 있다. <b>운영진이 장비 상태를 확인하기 전에
     * 환불하면 안 된다</b> (공짜 수리가 된다).
     */
    public static final String APPLY_FAILED = "APPLY_FAILED";
    /** 장비는 바뀌지 않았고 수리비를 돌려주려 했으나 환불을 확인하지 못했다. 운영진이 수리비를 돌려주면 된다. */
    public static final String REFUND_FAILED = "REFUND_FAILED";

    private static final Gson GSON = new Gson();

    /** 한 플레이어의 진행 중 수리를 하나로 제한하는 키. */
    public static String scopeKey(UUID playerId) {
        return "repair:" + playerId;
    }

    /** @param facility 시설 ID (station, merchant), @param itemId 장비 CraftEngine ID(바닐라면 빈 문자열), @param count 수리 전 누적 성공(의류·악세사리는 수리 전 내구도),
     *  @param treasury 국고 귀속액. 0이면 전부 소멸한다 */
    public record Request(UUID playerId, String facility, String itemId, long count, BigDecimal fee, String currency, long treasury) {
        /** 도구 수리: 국고로 가는 몫이 없다. */
        public Request(UUID playerId, String facility, String itemId, long count, BigDecimal fee, String currency) {
            this(playerId, facility, itemId, count, fee, currency, 0);
        }

        public Request {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(facility, "facility");
            Objects.requireNonNull(itemId, "itemId");
            Objects.requireNonNull(fee, "fee");
            Objects.requireNonNull(currency, "currency");
            if (fee.signum() <= 0) {
                throw new IllegalArgumentException("수리비는 0보다 커야 합니다.");
            }
            if (treasury < 0 || BigDecimal.valueOf(treasury).compareTo(fee) > 0) {
                throw new IllegalArgumentException("국고 귀속액은 0 이상, 수리비 이하여야 합니다.");
            }
        }
    }

    public sealed interface Start {
        /** 같은 플레이어의 미완료 수리가 이미 있다. 아무것도 기록·출금하지 않았다. */
        record Duplicate(Optional<UUID> existing) implements Start {}

        record Started(UUID txId, Request request, DebitResult debit) implements Start {}
    }

    /** 결과를 반영하는 쪽(메인 스레드). */
    public interface Delivery {
        boolean online();

        /**
         * 장비를 다시 확인하고 난수를 한 번 굴려 결과를 반영한다. 장비가 달라졌으면(옮김·교체·내구도 변화) 아무것도
         * 바꾸지 않고 {@link ItemUntouchedException}을 던진다. 장비를 바꾼 뒤의 실패는 다른 예외로 던져야 한다.
         * @return 기록용 결과 요약
         */
        String apply();
    }

    /** 장비를 바꾸기 전에 반영을 포기했음을 나타낸다. 수리비를 환불해도 안전하다. */
    public static final class ItemUntouchedException extends RuntimeException {
        public ItemUntouchedException(String message) {
            super(message);
        }
    }

    public sealed interface Settlement {
        /** 출금이 일어나지 않았음이 관측됨 → 취소. 장비는 그대로다. */
        record Cancel() implements Settlement {}

        /** 출금 여부를 알 수 없거나 장비를 바꾼 뒤 실패함 → 보류. */
        record Hold(String reason, String note) implements Settlement {}

        /** 출금은 확인됐으나 장비는 바뀌지 않음(장비 변경·퇴장 등) → 환불 후 취소. */
        record Refund(String reason) implements Settlement {}

        record Applied(String summary) implements Settlement {}
    }

    public enum Result {
        CONFIRMED,
        CANCELLED,
        /** 장비를 바꾸지 못해 수리비를 돌려주고 닫았다 (영수증 REFUNDED 확인). */
        REFUNDED,
        HELD
    }

    private final EconomyTransactionRepository journal;
    private final ReceiptPayments payments;
    private final InFlightTransactions inFlight;
    private final Clock clock;
    private final Supplier<UUID> ids;
    private final RevenueSink revenue;

    public RepairPaymentService(EconomyTransactionRepository journal, ReceiptPayments payments,
                                InFlightTransactions inFlight, Clock clock, Supplier<UUID> ids, RevenueSink revenue) {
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

    /** ① [비동기] T1 커밋 후 출금. T1이 실패하면 예외이며 출금하지 않는다 (fail-closed). */
    public Start start(Connection connection, Request request) throws SQLException {
        var txId = ids.get();
        inFlight.register(txId);
        try {
            var transaction = new NewTransaction(txId, TX_TYPE, request.playerId(), scopeKey(request.playerId()),
                    request.currency(), request.fee(), params(request));
            var intent = new Event("INTENT", ActorType.PLAYER, request.playerId(), Outcome.OK, null, null, null, null);
            var begun = JdbcTransaction.run(connection, c -> journal.begin(c, transaction, intent, clock.instant()));
            if (begun instanceof BeginResult.Duplicate duplicate) {
                inFlight.release(txId);
                return new Start.Duplicate(duplicate.existing());
            }
            inFlight.advance(txId, Stage.DEBITING, Materials.UNTOUCHED, null);
            var debit = payments.debit(request.playerId(), request.currency(), request.fee(), ReceiptReference.of(txId));
            inFlight.advance(txId, Stage.DEBIT_RETURNED, Materials.UNTOUCHED, debit.outcome().name());
            return new Start.Started(txId, request, debit);
        } catch (SQLException | RuntimeException | Error e) {
            inFlight.release(txId);
            throw e;
        }
    }

    /** ② [메인] 출금이 확인된 경우에만 결과를 반영한다. */
    public Settlement settle(Start.Started started, Delivery delivery) {
        var settlement = settleOnce(started, delivery);
        inFlight.advance(started.txId(), Stage.SETTLED, materialsOf(settlement),
                started.debit().outcome() + " " + settlement);
        return settlement;
    }

    private Settlement settleOnce(Start.Started started, Delivery delivery) {
        var outcome = started.debit().outcome();
        if (outcome == DebitOutcome.NOT_DEBITED || outcome == DebitOutcome.NOT_ATTEMPTED) {
            return new Settlement.Cancel();
        }
        if (outcome != DebitOutcome.DEBITED) {
            return new Settlement.Hold(RECEIPT_UNKNOWN, null);
        }
        if (!delivery.online()) {
            return new Settlement.Refund("플레이어가 나갔습니다");
        }
        // 반영을 시작하면 끝날 때까지 장비 상태는 불확실하다 (도중 예외·종료 대비).
        inFlight.advance(started.txId(), Stage.SETTLING, Materials.UNCERTAIN, started.debit().outcome().name());
        try {
            return new Settlement.Applied(delivery.apply());
        } catch (ItemUntouchedException e) {
            return new Settlement.Refund(summary(e));
        } catch (RuntimeException e) {
            return new Settlement.Hold(APPLY_FAILED, summary(e));
        }
    }

    /** ③ [비동기] 결과를 한 DB 트랜잭션으로 기록한다. 끝나면 진행 중 등록을 해제한다. */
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
        var debitEvent = debitEvent(started.debit());
        if (settlement instanceof Settlement.Refund refund) {
            return refund(connection, started, debitEvent, refund.reason());
        }
        return JdbcTransaction.run(connection, c -> {
            var now = clock.instant();
            switch (settlement) {
                case Settlement.Cancel ignored -> {
                    require(journal.transition(c, tx, 1, new Change.Close(TransactionState.CANCELLED), debitEvent, now), tx);
                    return Result.CANCELLED;
                }
                case Settlement.Hold hold -> {
                    require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now), tx);
                    require(journal.transition(c, tx, 2, new Change.Hold(hold.reason()),
                            Event.system("HELD", Outcome.UNKNOWN, null,
                                    truncate(hold.note() == null ? hold.reason() : hold.note())), now), tx);
                    return Result.HELD;
                }
                case Settlement.Applied applied -> {
                    require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now), tx);
                    require(journal.transition(c, tx, 2, new Change.Close(TransactionState.CONFIRMED),
                            Event.system("REPAIR_APPLIED", Outcome.OK, null, truncate(applied.summary())), now), tx);
                    var request = started.request();
                    if (request.treasury() > 0) {
                        revenue.creditFixed(c, tx, TX_TYPE, request.fee(), request.treasury(), now);
                    } else {
                        revenue.credit(c, tx, TX_TYPE, request.fee(), now);
                    }
                    return Result.CONFIRMED;
                }
                case Settlement.Refund ignored -> throw new IllegalStateException("환불은 따로 처리합니다");
            }
        });
    }

    /**
     * 반영하지 못함 기록 → 환불·영수증 확인 → 닫기. 환불을 확인하기 전에는 닫지 않는다: 기록 뒤 환불 전에 멈추면 INTENT에
     * 결과 이벤트가 남아 점검이 보류한다. 환불을 확인하지 못하면 REFUND_FAILED로 보류한다 (장비는 그대로이므로 운영진 환불이 안전).
     */
    private Result refund(Connection connection, Start.Started started, Event debitEvent, String reason)
            throws SQLException {
        var tx = started.txId();
        JdbcTransaction.run(connection, c -> {
            require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, clock.instant()), tx);
            require(journal.transition(c, tx, 2, new Change.Append(),
                    Event.system("NOT_APPLIED", Outcome.FAILED, null, truncate(reason)), clock.instant()), tx);
            return null;
        });
        var state = refundAndLookup(started);
        return JdbcTransaction.run(connection, c -> {
            if (state == ReceiptState.REFUNDED) {
                require(journal.transition(c, tx, 3, new Change.Close(TransactionState.CANCELLED),
                        Event.system("REFUNDED", Outcome.OK, state, truncate(reason)), clock.instant()), tx);
                return Result.REFUNDED;
            }
            require(journal.transition(c, tx, 3, new Change.Hold(REFUND_FAILED),
                    Event.system("HELD", Outcome.UNKNOWN, state, truncate("환불 확인 안 됨: " + reason)), clock.instant()), tx);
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

    /** 반영을 시도한 정산만 UNCERTAIN/TAKEN, 나머지는 UNTOUCHED (진행 중 거래 표시용). */
    static Materials materialsOf(Settlement settlement) {
        return switch (settlement) {
            case Settlement.Cancel ignored -> Materials.UNTOUCHED;
            case Settlement.Refund ignored -> Materials.UNTOUCHED;
            case Settlement.Hold hold -> hold.reason().equals(APPLY_FAILED) ? Materials.UNCERTAIN : Materials.UNTOUCHED;
            case Settlement.Applied ignored -> Materials.TAKEN;
        };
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

    private static void require(boolean transitioned, UUID tx) {
        if (!transitioned) {
            throw new IllegalStateException("거래 상태가 예상과 달라 결과를 기록하지 않았습니다: " + tx);
        }
    }

    static String params(Request request) {
        var params = new LinkedHashMap<String, Object>();
        params.put("facility", request.facility());
        params.put("item", request.itemId());
        params.put("count", request.count());
        params.put("fee", request.fee().toPlainString());
        params.put("currency", request.currency());
        if (request.treasury() > 0) {
            params.put("treasury", request.treasury());
        }
        return GSON.toJson(params);
    }

    private static String truncate(String value) {
        return value == null || value.length() <= 500 ? value : value.substring(0, 500);
    }

    private static String summary(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }
}
