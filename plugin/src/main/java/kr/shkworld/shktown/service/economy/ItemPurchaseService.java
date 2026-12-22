package kr.shkworld.shktown.service.economy;

import com.google.gson.Gson;
import kr.shkworld.shktown.core.economy.EconomyTypes.ActorType;
import kr.shkworld.shktown.core.economy.EconomyTypes.Change;
import kr.shkworld.shktown.core.economy.EconomyTypes.Event;
import kr.shkworld.shktown.core.economy.EconomyTypes.NewTransaction;
import kr.shkworld.shktown.core.economy.EconomyTypes.Outcome;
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
 * 아이템 구매(도구·농지 서류·도축 입장권)의 영수증 결제와 작업 기록 (S13-5, 승급 {@code PromotionService}와 같은 3단계).
 * <ol>
 *   <li>{@link #start} [비동기]: 의도 기록(INTENT) 커밋 후 같은 스레드에서 영수증 출금.</li>
 *   <li>{@link #settle} [메인]: 출금이 확인된 경우에만 아이템을 지급한다. 지급 도중 공간이 부족해졌다면
 *       초과분만 드롭한다 (확정 정책, 시스템 드롭 허용).</li>
 *   <li>{@link #record} [비동기]: 결과 기록 (CONFIRMED / CANCELLED / 보류).</li>
 * </ol>
 *
 * <p>복제 방지가 최우선이다: 출금을 지급보다 먼저 하므로 비정상 종료는 "돈만 빠지는" 방향이고 아이템이 두 번
 * 나오지는 않는다. 출금 뒤 기록 전에 종료되면 거래는 INTENT로 남아 점검·관리자 확인 대상이 된다 (영수증 DEBITED).
 * 정상 구매자 복구는 운영진이 확인 후 아이템을 직접 지급하거나, 환불 후 {@code cancel compensated}로 닫는다.
 * 자동 환불·재지급·재시도는 하지 않는다.
 */
public final class ItemPurchaseService {
    public static final String TX_TYPE = "ITEM_PURCHASE";

    /** 보류 사유 (hold_reason). */
    public static final String RECEIPT_UNKNOWN = "RECEIPT_UNKNOWN";
    public static final String PLAYER_OFFLINE_AFTER_DEBIT = "PLAYER_OFFLINE_AFTER_DEBIT";
    public static final String GIVE_FAILED = "GIVE_FAILED";

    private static final Gson GSON = new Gson();

    /** scopeKey: 같은 구매의 중복 요청을 막는 키 (예: tool:shktown:logging_axe, 진행 중인 INTENT 하나만 허용). */
    public record Request(UUID playerId, String scopeKey, String itemId, int amount, BigDecimal price, String currency) {
        public Request {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(scopeKey, "scopeKey");
            Objects.requireNonNull(itemId, "itemId");
            Objects.requireNonNull(price, "price");
            Objects.requireNonNull(currency, "currency");
            if (amount < 1 || price.signum() <= 0) {
                throw new IllegalArgumentException("구매 요청 값이 올바르지 않습니다.");
            }
        }
    }

    public sealed interface Start {
        /** 같은 구매의 미완료 거래가 이미 있다. 아무것도 기록·출금하지 않았다. */
        record Duplicate(Optional<UUID> existing) implements Start {}

        record Started(UUID txId, Request request, DebitResult debit) implements Start {}
    }

    /** 지급을 수행하는 쪽(메인 스레드). */
    public interface Delivery {
        boolean online();

        /** 아이템을 지급하고 저장한다. 공간이 부족해졌다면 초과분은 드롭한다. 실패하면 예외. */
        void give();
    }

    public sealed interface Settlement {
        /** 출금이 일어나지 않았음이 관측됨 → 취소. 아이템은 지급하지 않았다. */
        record Cancel() implements Settlement {}

        /** 출금은 됐을 수 있으나 지급하지 못함 → 보류. */
        record Hold(String reason, String note) implements Settlement {}

        record Delivered() implements Settlement {}
    }

    public enum Result { CONFIRMED, CANCELLED, HELD }

    private final EconomyTransactionRepository journal;
    private final ReceiptPayments payments;
    private final InFlightTransactions inFlight;
    private final Clock clock;
    private final Supplier<UUID> ids;

    private final kr.shkworld.shktown.service.treasury.RevenueSink revenue;
    /** 거래 유형 (거래 기록·국고 수입 출처). 기본 {@value #TX_TYPE}, 전당포 돋보기는 PAWN_MAGNIFIER. */
    private final String txType;

    public ItemPurchaseService(EconomyTransactionRepository journal, ReceiptPayments payments,
                               InFlightTransactions inFlight, Clock clock, Supplier<UUID> ids) {
        this(journal, payments, inFlight, clock, ids, kr.shkworld.shktown.service.treasury.RevenueSink.NONE);
    }

    public ItemPurchaseService(EconomyTransactionRepository journal, ReceiptPayments payments,
                               InFlightTransactions inFlight, Clock clock, Supplier<UUID> ids,
                               kr.shkworld.shktown.service.treasury.RevenueSink revenue) {
        this(TX_TYPE, journal, payments, inFlight, clock, ids, revenue);
    }

    public ItemPurchaseService(String txType, EconomyTransactionRepository journal, ReceiptPayments payments,
                               InFlightTransactions inFlight, Clock clock, Supplier<UUID> ids,
                               kr.shkworld.shktown.service.treasury.RevenueSink revenue) {
        this.txType = java.util.Objects.requireNonNull(txType, "txType");
        this.revenue = revenue;
        this.journal = journal;
        this.payments = payments;
        this.inFlight = inFlight;
        this.clock = clock;
        this.ids = ids;
    }

    public boolean paymentsAvailable() {
        return payments.available();
    }

    /** ① [비동기] T1 커밋 후 출금. T1이 실패하면 예외이며 출금하지 않는다 (fail-closed). */
    public Start start(Connection connection, Request request) throws SQLException {
        var txId = ids.get();
        inFlight.register(txId);
        try {
            var transaction = new NewTransaction(txId, txType, request.playerId(), request.scopeKey(),
                    request.currency(), request.price(), params(request));
            var intent = new Event("INTENT", ActorType.PLAYER, request.playerId(), Outcome.OK, null, null, null, null);
            var begun = JdbcTransaction.run(connection, c -> journal.begin(c, transaction, intent, clock.instant()));
            if (begun instanceof BeginResult.Duplicate duplicate) {
                inFlight.release(txId);
                return new Start.Duplicate(duplicate.existing());
            }
            inFlight.advance(txId, Stage.DEBITING, Materials.UNTOUCHED, null);
            var debit = payments.debit(request.playerId(), request.currency(), request.price(),
                    ReceiptReference.of(txId));
            inFlight.advance(txId, Stage.DEBIT_RETURNED, Materials.UNTOUCHED, debit.outcome().name());
            return new Start.Started(txId, request, debit);
        } catch (SQLException | RuntimeException | Error e) {
            inFlight.release(txId);
            throw e;
        }
    }

    /** ② [메인] 출금이 확인된 경우에만 지급한다. */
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
            return new Settlement.Hold(PLAYER_OFFLINE_AFTER_DEBIT, null);
        }
        // 지급을 시작하면 끝날 때까지 아이템 상태는 불확실하다 (도중 예외·종료 대비).
        inFlight.advance(started.txId(), Stage.SETTLING, Materials.UNCERTAIN, started.debit().outcome().name());
        try {
            delivery.give();
        } catch (RuntimeException e) {
            return new Settlement.Hold(GIVE_FAILED, summary(e));
        }
        return new Settlement.Delivered();
    }

    /** 상품이 DB에 있는 구매(창고 해금 등): 확정과 같은 트랜잭션에서 지급한다. 실패하면 확정도 롤백된다. */
    @FunctionalInterface
    public interface Grant {
        void grant(Connection connection) throws SQLException;

        Grant NONE = connection -> {};

        /** 거래 ID와 국고에 귀속한 금액을 함께 남겨야 하는 상품은 이것을 구현한다. */
        default void grant(Connection connection, UUID txId, long treasury) throws SQLException {
            grant(connection);
        }
    }

    /** ③ [비동기] 결과를 한 DB 트랜잭션으로 기록한다. 끝나면 진행 중 등록을 해제한다. */
    public Result record(Connection connection, Start.Started started, Settlement settlement) throws SQLException {
        return record(connection, started, settlement, Grant.NONE);
    }

    public Result record(Connection connection, Start.Started started, Settlement settlement, Grant grant)
            throws SQLException {
        try {
            inFlight.advance(started.txId(), Stage.RECORDING_RESULT, materialsOf(settlement),
                    started.debit().outcome() + " " + settlement);
            return recordOnce(connection, started, settlement, grant);
        } finally {
            inFlight.release(started.txId());
        }
    }

    private Result recordOnce(Connection connection, Start.Started started, Settlement settlement, Grant grant)
            throws SQLException {
        var tx = started.txId();
        return JdbcTransaction.run(connection, c -> {
            var now = clock.instant();
            var debitEvent = debitEvent(started.debit());
            switch (settlement) {
                case Settlement.Cancel ignored -> {
                    require(journal.transition(c, tx, 1, new Change.Close(TransactionState.CANCELLED), debitEvent, now), tx);
                    return Result.CANCELLED;
                }
                case Settlement.Hold hold -> {
                    require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now), tx);
                    require(journal.transition(c, tx, 2, new Change.Hold(hold.reason()),
                            system("HELD", Outcome.UNKNOWN, hold.note() == null ? hold.reason() : hold.note()), now), tx);
                    return Result.HELD;
                }
                case Settlement.Delivered ignored -> {
                    require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now), tx);
                    require(journal.transition(c, tx, 2, new Change.Close(TransactionState.CONFIRMED),
                            system("ITEM_GRANTED", Outcome.OK, null), now), tx);
                    long treasury = revenue.credit(c, tx, txType, started.request().price(), now);
                    grant.grant(c, tx, treasury);
                    return Result.CONFIRMED;
                }
            }
        });
    }

    /** 지급을 시도한 정산만 UNCERTAIN/TAKEN, 나머지는 UNTOUCHED (진행 중 거래 표시용). */
    static Materials materialsOf(Settlement settlement) {
        return switch (settlement) {
            case Settlement.Cancel ignored -> Materials.UNTOUCHED;
            case Settlement.Hold hold -> hold.reason().equals(GIVE_FAILED) ? Materials.UNCERTAIN : Materials.UNTOUCHED;
            case Settlement.Delivered ignored -> Materials.TAKEN;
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

    private static Event system(String type, Outcome outcome, String note) {
        return Event.system(type, outcome, null, truncate(note));
    }

    private static void require(boolean transitioned, UUID tx) {
        if (!transitioned) {
            throw new IllegalStateException("거래 상태가 예상과 달라 결과를 기록하지 않았습니다: " + tx);
        }
    }

    static String params(Request request) {
        var params = new LinkedHashMap<String, Object>();
        params.put("item", request.itemId());
        params.put("amount", request.amount());
        params.put("price", request.price().toPlainString());
        params.put("currency", request.currency());
        return GSON.toJson(params);
    }

    private static String truncate(String value) {
        return value == null || value.length() <= 500 ? value : value.substring(0, 500);
    }

    private static String summary(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }
}
