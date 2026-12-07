package kr.shkworld.shktown.license.promotion;

import com.google.gson.Gson;
import kr.shkworld.shktown.economy.journal.EconomyTransactionRepository;
import kr.shkworld.shktown.economy.journal.EconomyTransactionRepository.BeginResult;
import kr.shkworld.shktown.economy.journal.EconomyTypes.ActorType;
import kr.shkworld.shktown.economy.journal.EconomyTypes.Change;
import kr.shkworld.shktown.economy.journal.EconomyTypes.Event;
import kr.shkworld.shktown.economy.journal.EconomyTypes.NewTransaction;
import kr.shkworld.shktown.economy.journal.EconomyTypes.Outcome;
import kr.shkworld.shktown.economy.journal.EconomyTypes.TransactionState;
import kr.shkworld.shktown.economy.payment.ReceiptPayments;
import kr.shkworld.shktown.economy.payment.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.economy.payment.ReceiptPayments.DebitResult;
import kr.shkworld.shktown.economy.payment.ReceiptPayments.ReceiptReference;
import kr.shkworld.shktown.license.LicenseType;
import kr.shkworld.shktown.license.life.LifeLicenseRepository;
import kr.shkworld.shktown.platform.db.JdbcTransaction;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 생활 라이선스 승급 (economy.md 7.7.3, DEC-006~011). 세 단계로 나뉘며 호출자가 스레드를 정한다.
 * <ol>
 *   <li>{@link #start} [비동기]: ① 의도 기록(T1) 커밋 후 같은 스레드에서 영수증 출금. 메인 스레드를 막지 않는다.</li>
 *   <li>{@link #settle} [메인]: ② 출금 결과에 따라 재료 확인·차감·저장. 재료를 확인한 뒤 비동기 대기 없이 바로 차감한다.</li>
 *   <li>{@link #record} [비동기]: ③ 결과를 한 DB 트랜잭션으로 기록 (T2 확정 / T3 취소 / T4 보류).</li>
 * </ol>
 * 자동 환불·재차감·재시도는 하지 않는다. 판단할 수 없는 경우는 보류하고 관리자가 처리한다.
 */
public final class PromotionService {
    public static final String TX_TYPE = "LICENSE_PROMOTION";

    /** 보류 사유 (hold_reason). */
    public static final String RECEIPT_UNKNOWN = "RECEIPT_UNKNOWN";
    public static final String PLAYER_OFFLINE_AFTER_DEBIT = "PLAYER_OFFLINE_AFTER_DEBIT";
    public static final String MATERIALS_MISSING = "MATERIALS_MISSING";
    public static final String MATERIALS_TAKE_FAILED = "MATERIALS_TAKE_FAILED";
    public static final String SAVE_FAILED = "SAVE_FAILED";
    public static final String PROMOTION_NOT_APPLIED = "PROMOTION_NOT_APPLIED";

    private static final Gson GSON = new Gson();

    public record Request(UUID playerId, LicenseType license, int grade, int requiredExperience,
                          BigDecimal price, String currency, Map<String, Integer> materials) {
        public Request {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(license, "license");
            Objects.requireNonNull(price, "price");
            Objects.requireNonNull(currency, "currency");
            materials = Map.copyOf(materials);
            if (grade < 1 || requiredExperience < 0 || price.signum() <= 0 || materials.isEmpty()) {
                throw new IllegalArgumentException("승급 요청 값이 올바르지 않습니다.");
            }
        }

        String scopeKey() {
            return license.getId() + ":" + grade;
        }
    }

    public sealed interface Start {
        /** 같은 승급의 미완료 거래가 이미 있다. 아무것도 기록·출금하지 않았다. */
        record Duplicate(Optional<UUID> existing) implements Start {}

        /** 거래를 시작했고 출금을 시도했다. */
        record Started(UUID txId, Request request, DebitResult debit) implements Start {}
    }

    /** ② 메인 스레드에서 정한 처리 방향. */
    public sealed interface Settlement {
        /** 돈·재료 변화 없음이 관측됨 → 취소. */
        record Cancel() implements Settlement {}

        /** 출금은 확인됐을 수 있으나 재료 단계로 가지 못함 → 보류 (재료는 건드리지 않음). */
        record HoldBeforeMaterials(String reason) implements Settlement {}

        /** 재료 차감을 시도했으나 차감 또는 저장 결과가 불확실 → 보류. */
        record HoldAfterMaterials(String reason, String note) implements Settlement {}

        /** 재료 차감과 저장 완료 → 승급 확정 시도. */
        record MaterialsTaken() implements Settlement {}
    }

    public enum Result { PROMOTED, CANCELLED, HELD }

    private final EconomyTransactionRepository journal;
    private final ReceiptPayments payments;
    private final LifeLicenseRepository licenses;
    private final Clock clock;
    private final Supplier<UUID> ids;

    public PromotionService(EconomyTransactionRepository journal, ReceiptPayments payments,
                            LifeLicenseRepository licenses, Clock clock, Supplier<UUID> ids) {
        this.journal = journal;
        this.payments = payments;
        this.licenses = licenses;
        this.clock = clock;
        this.ids = ids;
    }

    /** 사전 검사용. Provider DB 쓰기 정상을 보장하지 않는다 ({@link ReceiptPayments#available()}). */
    public boolean paymentsAvailable() {
        return payments.available();
    }

    /** ① [비동기] T1 커밋 후 출금. T1이 실패하면 예외이며 출금하지 않는다 (fail-closed). */
    public Start start(Connection connection, Request request) throws SQLException {
        var txId = ids.get();
        var transaction = new NewTransaction(txId, TX_TYPE, request.playerId(), request.scopeKey(),
                request.currency(), request.price(), params(request));
        var intent = new Event("INTENT", ActorType.PLAYER, request.playerId(), Outcome.OK, null, null, null, null);
        var begun = JdbcTransaction.run(connection, c -> journal.begin(c, transaction, intent, clock.instant()));
        if (begun instanceof BeginResult.Duplicate duplicate) {
            return new Start.Duplicate(duplicate.existing());
        }
        var debit = payments.debit(request.playerId(), request.currency(), request.price(), ReceiptReference.of(txId));
        return new Start.Started(txId, request, debit);
    }

    /**
     * ② [메인] 출금 결과에 따라 재료를 처리한다. 출금이 확인된 경우에만 재료를 차감하며, 출금 전 단계로 돌아가는
     * 환불은 하지 않는다. NOT_DEBITED / NOT_ATTEMPTED의 취소는 S4 결정(economy.md 8.6)의 조건에 따른다: 출금이
     * 재료보다 먼저이므로 재료는 아직 그대로이고, ③의 조건부 전이와 dedupe_key가 동시 처리·중복 요청을 막는다.
     */
    public Settlement settle(Start.Started started, PromotionInventory inventory) {
        var outcome = started.debit().outcome();
        if (outcome == DebitOutcome.NOT_DEBITED || outcome == DebitOutcome.NOT_ATTEMPTED) {
            return new Settlement.Cancel();
        }
        if (outcome != DebitOutcome.DEBITED) {
            return new Settlement.HoldBeforeMaterials(RECEIPT_UNKNOWN);
        }
        if (!inventory.online()) {
            return new Settlement.HoldBeforeMaterials(PLAYER_OFFLINE_AFTER_DEBIT);
        }
        var materials = started.request().materials();
        try {
            if (!inventory.has(materials)) {
                return new Settlement.HoldBeforeMaterials(MATERIALS_MISSING);
            }
        } catch (RuntimeException e) {
            return new Settlement.HoldBeforeMaterials(MATERIALS_MISSING);
        }
        try {
            inventory.take(materials);
        } catch (RuntimeException e) {
            return new Settlement.HoldAfterMaterials(MATERIALS_TAKE_FAILED, summary(e));
        }
        try {
            inventory.save();
        } catch (RuntimeException e) {
            return new Settlement.HoldAfterMaterials(SAVE_FAILED, summary(e));
        }
        return new Settlement.MaterialsTaken();
    }

    /**
     * ③ [비동기] 결과를 한 DB 트랜잭션으로 기록한다. 어느 전이든 0행이면(다른 처리가 먼저 바꿈) 예외로 전체를
     * 롤백하며 거래는 INTENT로 남는다 (DEC-007: 호출자가 SEVERE 로그). 승급 UPDATE도 같은 트랜잭션이다.
     */
    public Result record(Connection connection, Start.Started started, Settlement settlement) throws SQLException {
        var tx = started.txId();
        var request = started.request();
        return JdbcTransaction.run(connection, c -> {
            var now = clock.instant();
            var debitEvent = debitEvent(started.debit());
            switch (settlement) {
                case Settlement.Cancel ignored -> {
                    require(journal.transition(c, tx, 1, new Change.Close(TransactionState.CANCELLED), debitEvent, now), tx);
                    return Result.CANCELLED;
                }
                case Settlement.HoldBeforeMaterials hold -> {
                    require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now), tx);
                    require(journal.transition(c, tx, 2, new Change.Hold(hold.reason()),
                            system("HELD", Outcome.UNKNOWN, hold.reason()), now), tx);
                    return Result.HELD;
                }
                case Settlement.HoldAfterMaterials hold -> {
                    require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now), tx);
                    require(journal.transition(c, tx, 2, new Change.Append(),
                            system("MATERIALS_TAKEN", Outcome.UNKNOWN, hold.note()), now), tx);
                    require(journal.transition(c, tx, 3, new Change.Hold(hold.reason()),
                            system("HELD", Outcome.UNKNOWN, hold.reason()), now), tx);
                    return Result.HELD;
                }
                case Settlement.MaterialsTaken ignored -> {
                    require(journal.transition(c, tx, 1, new Change.Append(), debitEvent, now), tx);
                    require(journal.transition(c, tx, 2, new Change.Append(),
                            system("MATERIALS_TAKEN", Outcome.OK, null), now), tx);
                    boolean promoted = licenses.promote(c, request.playerId(), request.license(), request.grade(),
                            request.requiredExperience());
                    if (promoted) {
                        require(journal.transition(c, tx, 3, new Change.Close(TransactionState.CONFIRMED),
                                system("PROMOTED", Outcome.OK, null), now), tx);
                        return Result.PROMOTED;
                    }
                    require(journal.transition(c, tx, 3, new Change.Hold(PROMOTION_NOT_APPLIED),
                            system("HELD", Outcome.UNKNOWN, "승급 조건부 UPDATE 0행"), now), tx);
                    return Result.HELD;
                }
            }
        });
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
        params.put("license", request.license().getId());
        params.put("grade", request.grade());
        params.put("requiredExperience", request.requiredExperience());
        params.put("price", request.price().toPlainString());
        params.put("currency", request.currency());
        params.put("materials", new TreeMap<>(request.materials()));
        return GSON.toJson(params);
    }

    private static String truncate(String value) {
        return value == null || value.length() <= 500 ? value : value.substring(0, 500);
    }

    private static String summary(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }
}
