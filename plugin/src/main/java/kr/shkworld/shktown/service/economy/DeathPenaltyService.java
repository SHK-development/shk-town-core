package kr.shkworld.shktown.service.economy;

import kr.shkworld.shktown.core.bank.LedgerKind;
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
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository.BeginResult;
import kr.shkworld.shktown.service.bank.LedgerHook;
import kr.shkworld.shktown.service.health.DeathInsurance;
import kr.shkworld.shktown.service.health.DeathPenalty;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 사망 페널티: 보유 돈의 일부를 잃는다 (POLICIES-POL-048 개발자 결정 2026-12-16 ④, 비율은 health.yml [임시] 5%).
 *
 * <p>경제 거래 기록을 쓴다: INTENT(T1) 커밋 → 영수증 출금 → 결과 기록. 출금 확인이면 CONFIRMED, 출금 안 됨이면
 * CANCELLED, 알 수 없으면 보류(관리자 확인). 금액은 사망 시점 잔액의 비율(원 단위 내림)이라 잔액을 넘지 않는다
 * ("부족하면 있는 만큼"). 잔액이 0 이하면 거래를 만들지 않는다. 거래 범위는 사망마다 달라(scope = 거래 ID) 보류된
 * 거래가 있어도 다음 사망의 페널티는 그대로 적용된다(이중 차감은 거래별 영수증이 막는다, QA). 생명보험 가입자는 면제한다
 * ({@link DeathInsurance}, 보험 기능은 아직 없음).
 *
 * <p>잔액은 출금과 같은 경로·통화(MeowEco {@code economy.currency}, 동결 제외)로 비동기에서 읽는다 (QA: Vault 기본 통화와
 * 다를 수 있음). 읽지 못하면 페널티 없이 기록만 남긴다.
 */
public final class DeathPenaltyService implements DeathPenalty {
    public static final String TX_TYPE = "DEATH_PENALTY";
    public static final String RECEIPT_UNKNOWN = "receipt-unknown";

    public enum Result { CHARGED, NOT_CHARGED, HELD, DUPLICATE, NO_BALANCE, NOTHING }

    private final JavaPlugin plugin;
    private final EconomyTransactionRepository journal;
    private final ReceiptPayments payments;
    private final InFlightTransactions inFlight;
    private final PlayerTasks tasks;
    private final Messages messages;
    private final String currency;
    /** 사망할 때마다 읽는다 (health.yml, 다시 읽기로 바뀐다). 0이면 페널티가 없다. */
    private final Supplier<BigDecimal> percent;
    private final DeathInsurance insurance;
    private final LedgerHook ledger;
    private final Clock clock;

    public DeathPenaltyService(JavaPlugin plugin, EconomyTransactionRepository journal, ReceiptPayments payments,
                               InFlightTransactions inFlight, PlayerTasks tasks, Messages messages, String currency,
                               Supplier<BigDecimal> percent, DeathInsurance insurance, LedgerHook ledger, Clock clock) {
        this.plugin = plugin;
        this.journal = journal;
        this.payments = payments;
        this.inFlight = inFlight;
        this.tasks = tasks;
        this.messages = messages;
        this.currency = currency;
        this.percent = Objects.requireNonNull(percent);
        this.insurance = Objects.requireNonNull(insurance);
        this.ledger = Objects.requireNonNull(ledger);
        this.clock = clock;
    }

    /** 잃는 금액: 잔액 × 비율, 원 단위 내림. 잔액이 0 이하면 0. */
    public static BigDecimal amount(BigDecimal balance, BigDecimal percent) {
        if (balance.signum() <= 0 || percent.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        return balance.multiply(percent).divide(BigDecimal.valueOf(100), 0, RoundingMode.FLOOR);
    }

    /** 사망 한 번의 처리 단계: 페널티 없음(비율 0, 보험도 쓰지 않음), 보험 면제(1개 소모됨), 출금 진행. */
    enum Step { NONE, INSURED, CHARGE }

    /** 비율이 0이면 보험을 묻지도 않는다(소모 없음). 보험이 면제하면 출금하지 않는다. 잔액은 보지 않는다(크레딧 §3.마 c.사). */
    static Step decide(BigDecimal percent, DeathInsurance insurance, UUID player) {
        if (percent.signum() == 0) {
            return Step.NONE;
        }
        return insurance.covers(player) ? Step.INSURED : Step.CHARGE;
    }

    @Override
    public void apply(Player player, String cause) {
        var id = player.getUniqueId();
        var percent = this.percent.get();
        var step = decide(percent, insurance, id);
        if (step == Step.NONE) {
            return;
        }
        if (step == Step.INSURED) {
            plugin.getLogger().info("[사망 페널티] 보험 면제: " + player.getName() + " (" + cause + ")");
            notify(id, "health.penalty-insured", null);
            return;
        }
        var tx = UUID.randomUUID();
        var name = player.getName();
        plugin.getLogger().info("[사망 페널티] 시작: " + name + " tx=" + tx + " " + percent.toPlainString() + "% (" + cause + ")");
        tasks.run(id, connection -> {
            var balance = payments.balance(id, currency);
            if (balance.isEmpty()) {
                return new Charged(Result.NO_BALANCE, BigDecimal.ZERO);
            }
            var amount = amount(balance.get(), percent);
            if (amount.signum() <= 0) {
                return new Charged(Result.NOTHING, BigDecimal.ZERO);
            }
            return new Charged(charge(connection, id, tx, percent, amount, balance.get(), cause), amount);
        }, charged -> {
            plugin.getLogger().info("[사망 페널티] 결과: " + name + " tx=" + tx + " " + charged.result() + " 금액 "
                    + charged.amount().toPlainString());
            if (charged.result() == Result.NO_BALANCE) {
                plugin.getLogger().warning("[사망 페널티] 잔액을 읽지 못해 적용하지 않았습니다: " + name + " (" + currency + ")");
            }
            if (charged.result() == Result.CHARGED) {
                notify(id, "health.penalty", charged.amount());
            }
        }, () -> plugin.getLogger().severe("[사망 페널티] 처리 실패(영수증으로 확인 필요): " + player.getName() + " tx=" + tx));
    }

    private record Charged(Result result, BigDecimal amount) {}

    /** [비동기] 거래 시작 → 출금 → 결과 기록. */
    Result charge(Connection connection, UUID player, UUID tx, BigDecimal percent, BigDecimal amount, BigDecimal balance,
                  String cause)
            throws SQLException {
        inFlight.register(tx);
        try {
            var params = "{\"percent\":\"" + percent.toPlainString() + "\",\"balance\":\"" + balance.toPlainString()
                    + "\",\"cause\":\"" + cause.replaceAll("[^a-z-]", "") + "\"}";
            var transaction = new NewTransaction(tx, TX_TYPE, player, tx.toString(), currency, amount, params);
            var intent = Event.system("INTENT", Outcome.OK, null, cause);
            var begun = JdbcTransaction.run(connection, c -> journal.begin(c, transaction, intent, clock.instant()));
            if (begun instanceof BeginResult.Duplicate) {
                return Result.DUPLICATE;
            }
            inFlight.advance(tx, Stage.DEBITING, Materials.UNTOUCHED, null);
            var debit = payments.debit(player, currency, amount, ReceiptReference.of(tx));
            inFlight.advance(tx, Stage.DEBIT_RETURNED, Materials.UNTOUCHED, debit.outcome().name());
            return JdbcTransaction.run(connection, c -> {
                var now = clock.instant();
                var event = debitEvent(debit);
                return switch (debit.outcome()) {
                    case DEBITED -> {
                        require(journal.transition(c, tx, 1, new Change.Close(TransactionState.CONFIRMED), event, now), tx);
                        ledger.append(c, player, LedgerKind.DEATH_PENALTY, amount.negate(), null, "tx:" + tx, null);
                        yield Result.CHARGED;
                    }
                    case NOT_DEBITED, NOT_ATTEMPTED -> {
                        require(journal.transition(c, tx, 1, new Change.Close(TransactionState.CANCELLED), event, now), tx);
                        yield Result.NOT_CHARGED;
                    }
                    case UNKNOWN -> {
                        require(journal.transition(c, tx, 1, new Change.Append(), event, now), tx);
                        require(journal.transition(c, tx, 2, new Change.Hold(RECEIPT_UNKNOWN),
                                Event.system("HELD", Outcome.UNKNOWN, null, RECEIPT_UNKNOWN), now), tx);
                        yield Result.HELD;
                    }
                };
            });
        } finally {
            inFlight.release(tx);
        }
    }

    private static Event debitEvent(DebitResult debit) {
        var outcome = switch (debit.outcome()) {
            case DEBITED -> Outcome.OK;
            case NOT_DEBITED, NOT_ATTEMPTED -> Outcome.FAILED;
            case UNKNOWN -> Outcome.UNKNOWN;
        };
        var note = debit.outcome() + " " + Objects.toString(debit.detail(), "");
        return new Event("DEBIT_RESULT", ActorType.SYSTEM, null, outcome, debit.observed(), null, null,
                note.length() > 200 ? note.substring(0, 200) : note);
    }

    private static void require(boolean transitioned, UUID tx) {
        if (!transitioned) {
            throw new IllegalStateException("거래 상태가 예상과 달라 결과를 기록하지 않았습니다: " + tx);
        }
    }

    private void notify(UUID id, String key, BigDecimal amount) {
        var player = plugin.getServer().getPlayer(id);
        if (player != null) {
            messages.tell(player, amount == null ? messages.get(key)
                    : messages.get(key, "amount", String.format("%,d", amount.longValue())));
        }
    }
}
