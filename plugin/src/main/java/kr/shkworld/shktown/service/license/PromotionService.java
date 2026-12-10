package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.core.license.PromotionInventory;

import com.google.gson.Gson;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository.BeginResult;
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
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.JdbcTransaction;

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
    /** NPC 라이센스 구매 (도축 기획 §3.가, ECONOMY-DEC-002 확장). 승급과 같은 세 단계로 처리한다. */
    public static final String PURCHASE_TX_TYPE = "LICENSE_PURCHASE";

    /** 보류 사유 (hold_reason). */
    public static final String RECEIPT_UNKNOWN = "RECEIPT_UNKNOWN";
    public static final String PLAYER_OFFLINE_AFTER_DEBIT = "PLAYER_OFFLINE_AFTER_DEBIT";
    public static final String MATERIALS_MISSING = "MATERIALS_MISSING";
    public static final String MATERIALS_TAKE_FAILED = "MATERIALS_TAKE_FAILED";
    public static final String SAVE_FAILED = "SAVE_FAILED";
    public static final String PROMOTION_NOT_APPLIED = "PROMOTION_NOT_APPLIED";
    /** 구매 기록 시점에 이미 라이센스가 있다 (다른 경로로 받음). 돈·재료는 이미 받았으므로 관리자 확인. */
    public static final String PURCHASE_NOT_APPLIED = "PURCHASE_NOT_APPLIED";

    private static final Gson GSON = new Gson();

    /**
     * PROMOTE: grade급 → grade−1급. PURCHASE: 라이센스가 없을 때 grade급(9급)으로 발급, requiredExperience는 0.
     * 전문 라이선스는 grade에 {@link kr.shkworld.shktown.core.license.ProfessionalGrade#number()}를 쓴다 (구매는 3급=5).
     */
    public enum Kind {
        PROMOTE(TX_TYPE), PURCHASE(PURCHASE_TX_TYPE);

        private final String txType;

        Kind(String txType) {
            this.txType = txType;
        }

        public String txType() {
            return txType;
        }
    }

    /** materials는 비어 있을 수 있다 (돈만 받는 도축 승급). */
    public record Request(UUID playerId, LicenseType license, int grade, int requiredExperience,
                          BigDecimal price, String currency, Map<String, Integer> materials, Kind kind) {
        public Request(UUID playerId, LicenseType license, int grade, int requiredExperience, BigDecimal price,
                       String currency, Map<String, Integer> materials) {
            this(playerId, license, grade, requiredExperience, price, currency, materials, Kind.PROMOTE);
        }

        public Request {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(license, "license");
            Objects.requireNonNull(price, "price");
            Objects.requireNonNull(currency, "currency");
            materials = Map.copyOf(materials);
            if (grade < 1 || requiredExperience < 0 || price.signum() <= 0) {
                throw new IllegalArgumentException("승급 요청 값이 올바르지 않습니다.");
            }
        }

        String scopeKey() {
            return kind == Kind.PURCHASE ? license.getId() + ":purchase" : license.getId() + ":" + grade;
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

    public enum Result { PROMOTED, PURCHASED, CANCELLED, HELD }

    private final EconomyTransactionRepository journal;
    private final ReceiptPayments payments;
    private final kr.shkworld.shktown.persistence.license.LicenseProgressStore licenses;
    private final InFlightTransactions inFlight;
    private final Clock clock;
    private final Supplier<UUID> ids;
    private final kr.shkworld.shktown.service.treasury.RevenueSink revenue;

    public PromotionService(EconomyTransactionRepository journal, ReceiptPayments payments,
                            LifeLicenseRepository licenses, InFlightTransactions inFlight, Clock clock,
                            Supplier<UUID> ids) {
        this(journal, payments, licenses, inFlight, clock, ids, kr.shkworld.shktown.service.treasury.RevenueSink.NONE);
    }

    public PromotionService(EconomyTransactionRepository journal, ReceiptPayments payments,
                            LifeLicenseRepository licenses, InFlightTransactions inFlight, Clock clock,
                            Supplier<UUID> ids, kr.shkworld.shktown.service.treasury.RevenueSink revenue) {
        this.revenue = revenue;
        this.journal = journal;
        this.payments = payments;
        this.licenses = new kr.shkworld.shktown.persistence.license.LicenseProgressStore(licenses,
                new kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository());
        this.inFlight = inFlight;
        this.clock = clock;
        this.ids = ids;
    }

    /** 사전 검사용. Provider DB 쓰기 정상을 보장하지 않는다 ({@link ReceiptPayments#available()}). */
    public boolean paymentsAvailable() {
        return payments.available();
    }

    /**
     * ① [비동기] T1 커밋 후 출금. T1이 실패하면 예외이며 출금하지 않는다 (fail-closed).
     *
     * <p>거래 ID는 T1 <b>전에</b> 진행 중으로 등록하고, {@code Started}를 돌려준 경우 {@link #record}가 끝날 때
     * 해제된다. 그 사이 자동 점검·관리자 해소는 이 거래를 건드리지 않는다. 출금 호출이 끝나지 않은 채로 이
     * 메서드를 벗어나는 경로는 없다 (출금은 동기 호출).
     */
    public Start start(Connection connection, Request request) throws SQLException {
        var txId = ids.get();
        inFlight.register(txId);
        try {
            var transaction = new NewTransaction(txId, request.kind().txType(), request.playerId(), request.scopeKey(),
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
            // 여기까지 왔다면 출금 호출은 일어나지 않았거나 이미 반환됐다. 이후는 점검·관리자가 영수증으로 판단한다.
            inFlight.release(txId);
            throw e;
        }
    }

    /**
     * ② [메인] 출금 결과에 따라 재료를 처리한다. 출금이 확인된 경우에만 재료를 차감하며, 출금 전 단계로 돌아가는
     * 환불은 하지 않는다. NOT_DEBITED / NOT_ATTEMPTED의 취소는 S4 결정(economy.md 8.6)의 조건에 따른다: 출금이
     * 재료보다 먼저이므로 재료는 아직 그대로이고, ③의 조건부 전이와 dedupe_key가 동시 처리·중복 요청을 막는다.
     */
    public Settlement settle(Start.Started started, PromotionInventory inventory) {
        var settlement = settleOnce(started, inventory);
        inFlight.advance(started.txId(), Stage.SETTLED, materialsOf(settlement),
                started.debit().outcome() + " " + settlement);
        return settlement;
    }

    private Settlement settleOnce(Start.Started started, PromotionInventory inventory) {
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
        // 차감을 시작하면 끝날 때까지 재료 상태는 불확실하다 (도중 예외·종료 대비).
        inFlight.advance(started.txId(), Stage.SETTLING, Materials.UNCERTAIN, started.debit().outcome().name());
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
     * 성공·실패와 관계없이 끝나면 진행 중 등록을 해제한다 (이후 점검·관리자 판단 대상).
     */
    public Result record(Connection connection, Start.Started started, Settlement settlement) throws SQLException {
        try {
            inFlight.advance(started.txId(), Stage.RECORDING_RESULT, materialsOf(settlement),
                    started.debit().outcome() + " " + settlement);
            return recordOnce(connection, started, settlement);
        } finally {
            inFlight.release(started.txId());
        }
    }

    private Result recordOnce(Connection connection, Start.Started started, Settlement settlement)
            throws SQLException {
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
                    if (request.kind() == Kind.PURCHASE) {
                        // 같은 트랜잭션에서 미보유를 확인하고 발급한다. 이미 있으면 돈·재료를 받은 채로 보류 (관리자 보정).
                        if (!licenses.owns(c, request.playerId(), request.license())) {
                            licenses.grant(c, request.playerId(), request.license(), request.grade());
                            require(journal.transition(c, tx, 3, new Change.Close(TransactionState.CONFIRMED),
                                    system("LICENSE_GRANTED", Outcome.OK, null), now), tx);
                            revenue.credit(c, tx, PURCHASE_TX_TYPE, request.price(), now);
                            return Result.PURCHASED;
                        }
                        require(journal.transition(c, tx, 3, new Change.Hold(PURCHASE_NOT_APPLIED),
                                system("HELD", Outcome.UNKNOWN, "이미 라이센스 보유"), now), tx);
                        return Result.HELD;
                    }
                    boolean promoted = licenses.promote(c, request.playerId(), request.license(), request.grade(),
                            request.requiredExperience());
                    if (promoted) {
                        require(journal.transition(c, tx, 3, new Change.Close(TransactionState.CONFIRMED),
                                system("PROMOTED", Outcome.OK, null), now), tx);
                        revenue.credit(c, tx, TX_TYPE, request.price(), now);
                        return Result.PROMOTED;
                    }
                    require(journal.transition(c, tx, 3, new Change.Hold(PROMOTION_NOT_APPLIED),
                            system("HELD", Outcome.UNKNOWN, "승급 조건부 UPDATE 0행"), now), tx);
                    return Result.HELD;
                }
            }
        });
    }

    /** 정산 종류에서 재료 상태: 차감을 시도하지 않은 정산만 UNTOUCHED, 시도 후 실패는 UNCERTAIN. */
    static Materials materialsOf(Settlement settlement) {
        return switch (settlement) {
            case Settlement.Cancel ignored -> Materials.UNTOUCHED;
            case Settlement.HoldBeforeMaterials ignored -> Materials.UNTOUCHED;
            case Settlement.HoldAfterMaterials ignored -> Materials.UNCERTAIN;
            case Settlement.MaterialsTaken ignored -> Materials.TAKEN;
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
        if (request.kind() == Kind.PURCHASE) {
            // 승급 params 형식은 그대로 둔다 (기존 거래·관리자 확정 호환). 구매만 종류를 남긴다.
            params.put("kind", request.kind().name());
        }
        params.put("license", request.license().getId());
        params.put("grade", request.grade());
        params.put("requiredExperience", request.requiredExperience());
        params.put("price", request.price().toPlainString());
        params.put("currency", request.currency());
        params.put("materials", new TreeMap<>(request.materials()));
        return GSON.toJson(params);
    }

    /** 거래에 고정된 승급 대상 (params). 관리자 승급 확정(T7)이 정상 경로와 같은 조건으로 승급하기 위해 쓴다. */
    public record Target(LicenseType license, int grade, int requiredExperience) {}

    static Target target(String paramsJson) {
        try {
            var json = com.google.gson.JsonParser.parseString(paramsJson).getAsJsonObject();
            var id = json.get("license").getAsString();
            var license = java.util.Arrays.stream(LicenseType.values())
                    .filter(type -> type.getId().equals(id)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("알 수 없는 라이선스: " + id));
            return new Target(license, json.get("grade").getAsInt(), json.get("requiredExperience").getAsInt());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("승급 거래의 params를 해석할 수 없습니다: " + e.getMessage(), e);
        }
    }

    private static String truncate(String value) {
        return value == null || value.length() <= 500 ? value : value.substring(0, 500);
    }

    private static String summary(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }
}
