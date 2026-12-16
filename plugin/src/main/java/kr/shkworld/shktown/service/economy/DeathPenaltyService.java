package kr.shkworld.shktown.service.economy;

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
import kr.shkworld.shktown.service.health.DeathInsurance;
import kr.shkworld.shktown.service.health.DeathPenalty;
import kr.shkworld.shktown.task.PlayerTasks;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/**
 * 사망 페널티: 보유 돈의 일부를 잃는다 (POLICIES-POL-048 개발자 결정 2026-12-16 ④, 비율은 health.yml [임시] 5%).
 *
 * <p>경제 거래 기록을 쓴다: INTENT(T1) 커밋 → 영수증 출금 → 결과 기록. 출금 확인이면 CONFIRMED, 출금 안 됨이면
 * CANCELLED, 알 수 없으면 보류(관리자 확인). 금액은 사망 시점 잔액의 비율(원 단위 내림)이라 잔액을 넘지 않는다
 * ("부족하면 있는 만큼"). 잔액이 0 이하면 거래를 만들지 않는다. 같은 플레이어의 페널티가 진행 중이면(미완료 거래 중복 키)
 * 두 번째는 건너뛴다. 생명보험 가입자는 면제한다({@link DeathInsurance}, 보험 기능은 아직 없음).
 *
 * <p>잔액은 Vault 기본 통화로 읽는다(economy.currency와 같아야 한다, MeowEco 기본 통화).
 */
public final class DeathPenaltyService implements DeathPenalty {
    public static final String TX_TYPE = "DEATH_PENALTY";
    public static final String SCOPE = "death";
    public static final String RECEIPT_UNKNOWN = "receipt-unknown";

    public enum Result { CHARGED, NOT_CHARGED, HELD, DUPLICATE }

    private final JavaPlugin plugin;
    private final EconomyTransactionRepository journal;
    private final ReceiptPayments payments;
    private final InFlightTransactions inFlight;
    private final PlayerTasks tasks;
    private final Messages messages;
    private final String currency;
    private final BigDecimal percent;
    private final DeathInsurance insurance;
    private final Clock clock;

    public DeathPenaltyService(JavaPlugin plugin, EconomyTransactionRepository journal, ReceiptPayments payments,
                               InFlightTransactions inFlight, PlayerTasks tasks, Messages messages, String currency,
                               BigDecimal percent, DeathInsurance insurance, Clock clock) {
        if (percent.signum() < 0 || percent.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("사망 페널티 비율은 0~100: " + percent);
        }
        this.plugin = plugin;
        this.journal = journal;
        this.payments = payments;
        this.inFlight = inFlight;
        this.tasks = tasks;
        this.messages = messages;
        this.currency = currency;
        this.percent = percent;
        this.insurance = Objects.requireNonNull(insurance);
        this.clock = clock;
    }

    /** 잃는 금액: 잔액 × 비율, 원 단위 내림. 잔액이 0 이하면 0. */
    public static BigDecimal amount(BigDecimal balance, BigDecimal percent) {
        if (balance.signum() <= 0 || percent.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        return balance.multiply(percent).divide(BigDecimal.valueOf(100), 0, RoundingMode.FLOOR);
    }

    @Override
    public void apply(Player player, String cause) {
        var id = player.getUniqueId();
        if (percent.signum() == 0) {
            return;
        }
        if (insurance.covers(id)) {
            plugin.getLogger().info("[사망 페널티] 보험 면제: " + player.getName() + " (" + cause + ")");
            notify(id, "health.penalty-insured", null);
            return;
        }
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            plugin.getLogger().warning("[사망 페널티] 경제 플러그인이 없어 적용하지 못했습니다: " + player.getName());
            return;
        }
        var balance = BigDecimal.valueOf(registration.getProvider().getBalance(player));
        var amount = amount(balance, percent);
        if (amount.signum() <= 0) {
            return;
        }
        var tx = UUID.randomUUID();
        plugin.getLogger().info("[사망 페널티] 시작: " + player.getName() + " tx=" + tx + " 잔액 " + balance.toPlainString()
                + " × " + percent.toPlainString() + "% = " + amount.toPlainString() + " (" + cause + ")");
        tasks.run(id, connection -> charge(connection, id, tx, amount, balance, cause), result -> {
            plugin.getLogger().info("[사망 페널티] 결과: " + player.getName() + " tx=" + tx + " " + result);
            if (result == Result.CHARGED) {
                notify(id, "health.penalty", amount);
            }
        }, () -> plugin.getLogger().severe("[사망 페널티] 처리 실패(영수증으로 확인 필요): " + player.getName() + " tx=" + tx));
    }

    /** [비동기] 거래 시작 → 출금 → 결과 기록. */
    Result charge(Connection connection, UUID player, UUID tx, BigDecimal amount, BigDecimal balance, String cause)
            throws SQLException {
        inFlight.register(tx);
        try {
            var params = "{\"percent\":\"" + percent.toPlainString() + "\",\"balance\":\"" + balance.toPlainString()
                    + "\",\"cause\":\"" + cause.replaceAll("[^a-z-]", "") + "\"}";
            var transaction = new NewTransaction(tx, TX_TYPE, player, SCOPE, currency, amount, params);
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
            player.sendMessage(amount == null ? messages.get(key)
                    : messages.get(key, "amount", String.format("%,d", amount.longValue())));
        }
    }
}
