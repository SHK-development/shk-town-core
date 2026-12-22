package kr.shkworld.shktown.service.economy;

import kr.shkworld.shktown.core.economy.EconomyTypes.Change;
import kr.shkworld.shktown.core.economy.EconomyTypes.Event;
import kr.shkworld.shktown.core.economy.EconomyTypes.NewTransaction;
import kr.shkworld.shktown.core.economy.EconomyTypes.Outcome;
import kr.shkworld.shktown.core.economy.EconomyTypes.TransactionState;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.SqlSchema;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository;
import kr.shkworld.shktown.persistence.economy.EconomyTransactionRepository.BeginResult;

import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 정착 지원금 (POLICIES-POL-090 OPEN-005, T-CORE-026): 튜토리얼을 마치면 플레이어마다 한 번, 새로 발행(Vault 입금)한다.
 * 재원 발행은 확정(개발자 2026-12-16), 금액은 설정 임시값.
 *
 * <p>흐름: {@link #begin}(DB: 수령 표 행 + 거래 INTENT, 한 트랜잭션) → 호출자가 메인 스레드에서 입금 → {@link #finish}.
 * 입금에는 영수증이 없어 결과를 나중에 확인할 수 없다 (economy.md 4장). 그래서
 * <ul>
 *   <li>입금 성공: 거래 CONFIRMED.</li>
 *   <li>입금 호출을 하지 못함(경제 Provider 없음): 거래 CANCELLED, 수령 표 행을 지워 다음 완료 때 다시 받을 수 있다.</li>
 *   <li>입금이 false거나 예외: 들어갔는지 알 수 없으므로 보류(INTENT + hold). 자동 재시도하지 않는다. 운영진이
 *       MeowEco 감사 기록(DEPOSIT)으로 확인해 처리한다.</li>
 * </ul>
 * 수령 표 행이 남아 있는 한(확정·보류·기록 실패) 다시 지급하지 않는다. Bukkit을 부르지 않는다: 스레드는 호출자가 정한다.
 */
public final class SettlementGrants {
    public static final String TX_TYPE = "SETTLEMENT_GRANT";
    static final String SCOPE = "once";

    /** 입금 결과. */
    public enum Deposit {
        PAID,
        /** 입금을 부르지 않았다 (Provider 없음). 들어가지 않은 것이 확실하다. */
        NOT_ATTEMPTED,
        /** 입금이 false를 돌려줬다. 영수증이 없어 실제로 안 들어갔는지 확인할 수 없다. */
        REFUSED,
        /** 입금 중 예외. */
        FAILED
    }

    private final DataSource database;
    private final EconomyTransactionRepository journal;
    private final Clock clock;
    private final Supplier<UUID> ids;
    private final String currency;
    private volatile BigDecimal amount;
    private volatile kr.shkworld.shktown.service.bank.LedgerHook ledger = kr.shkworld.shktown.service.bank.LedgerHook.NONE;

    public SettlementGrants(DataSource database, EconomyTransactionRepository journal, Clock clock, Supplier<UUID> ids,
                            String currency, BigDecimal amount) {
        this.database = Objects.requireNonNull(database);
        this.journal = Objects.requireNonNull(journal);
        this.clock = Objects.requireNonNull(clock);
        this.ids = Objects.requireNonNull(ids);
        this.currency = Objects.requireNonNull(currency);
        if (currency.isBlank()) {
            throw new IllegalArgumentException("economy.currency가 비어 있습니다.");
        }
        this.amount = checked(amount);
    }

    /** 이번에 시작한 거래. 금액은 시작한 순간의 설정값이고, 도중에 설정을 다시 읽어도 입금·장부가 이 값을 쓴다. */
    public record Grant(UUID tx, BigDecimal amount) {}

    /** 금액 검사. 0이면 지급하지 않는다. */
    public static BigDecimal checked(BigDecimal amount) {
        if (Objects.requireNonNull(amount).signum() < 0) {
            throw new IllegalArgumentException("정착 지원금은 0 이상이어야 합니다: " + amount);
        }
        return amount;
    }

    /** 다시 읽기(/shktown reload config). 이미 시작한 지급은 그때 금액으로 끝난다. */
    public void reload(BigDecimal amount) {
        this.amount = checked(amount);
    }

    public static void initialize(DataSource database) throws IOException, SQLException {
        SqlSchema.run(database, List.of("/db/settlement_grants.sql"));
    }

    /** 지급 확정과 같은 트랜잭션에서 장부를 쓴다 (BANK-REQ-011). */
    public void useLedger(kr.shkworld.shktown.service.bank.LedgerHook ledger) {
        this.ledger = Objects.requireNonNull(ledger);
    }

    /** @return 이번에 시작한 거래. 금액이 0이거나 이미 받았거나 받는 중이면 빈 값 */
    public Optional<Grant> begin(UUID player) throws SQLException {
        Objects.requireNonNull(player);
        var amount = this.amount;
        if (amount.signum() == 0) {
            return Optional.empty();
        }
        var txId = ids.get();
        var now = clock.instant();
        return JdbcTransaction.run(database, c -> {
            if (!claim(c, player, txId, now)) {
                return Optional.empty();
            }
            var request = new NewTransaction(txId, TX_TYPE, player, SCOPE, currency, amount, "{}");
            if (journal.begin(c, request, Event.system("INTENT", Outcome.OK, null, null), now)
                    instanceof BeginResult.Duplicate) {
                // 수령 표 행을 방금 만들었으므로 같은 업무 키의 미완료 거래가 있을 수 없다. 있으면 기록이 어긋난 것이다.
                throw new IllegalStateException("정착 지원금 수령 표와 거래 기록이 어긋났습니다: " + player);
            }
            return Optional.of(new Grant(txId, amount));
        });
    }

    /** 입금 결과를 기록한다. {@link #begin}이 돌려준 거래에 한 번만 부른다. */
    public void finish(UUID player, Grant grant, Deposit result) throws SQLException {
        Objects.requireNonNull(result);
        var txId = grant.tx();
        var now = clock.instant();
        JdbcTransaction.run(database, c -> {
            boolean changed = switch (result) {
                case PAID -> journal.transition(c, txId, 1, new Change.Close(TransactionState.CONFIRMED),
                        Event.system("DEPOSITED", Outcome.OK, null, null), now);
                case NOT_ATTEMPTED -> journal.transition(c, txId, 1, new Change.Close(TransactionState.CANCELLED),
                        Event.system("NOT_ATTEMPTED", Outcome.FAILED, null, "경제 Provider 없음"), now)
                        && release(c, player, txId);
                case REFUSED -> journal.transition(c, txId, 1, new Change.Hold("deposit-refused"),
                        Event.system("DEPOSIT_REFUSED", Outcome.UNKNOWN, null, "입금 false, 영수증 없음"), now);
                case FAILED -> journal.transition(c, txId, 1, new Change.Hold("deposit-unknown"),
                        Event.system("DEPOSIT_FAILED", Outcome.UNKNOWN, null, "입금 중 예외"), now);
            };
            if (!changed) {
                throw new IllegalStateException("정착 지원금 거래가 예상 상태(INTENT, 순번 1)가 아닙니다: " + txId);
            }
            if (result == Deposit.PAID) {
                ledger.append(c, player, kr.shkworld.shktown.core.bank.LedgerKind.SETTLEMENT_GRANT, grant.amount(), null,
                        "tx:" + txId, null);
            }
            return null;
        });
    }

    /** 수령 표에 이미 있는 플레이어인가 (안내·운영 확인용). */
    public boolean claimed(UUID player) throws SQLException {
        try (var c = database.getConnection();
             var statement = c.prepareStatement("SELECT 1 FROM settlement_grants WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private boolean claim(Connection c, UUID player, UUID txId, Instant now) throws SQLException {
        try (var statement = c.prepareStatement(
                "INSERT INTO settlement_grants (player_uuid, tx_id, amount, created_at) VALUES (?, ?, ?, ?)")) {
            statement.setString(1, player.toString());
            statement.setString(2, txId.toString());
            statement.setBigDecimal(3, amount);
            statement.setLong(4, now.toEpochMilli());
            statement.executeUpdate();
            return true;
        } catch (SQLException e) {
            // 23xxx: 기본 키 충돌 = 이미 받았거나 받는 중. 실패한 문장만 취소되고 트랜잭션은 계속 쓸 수 있다.
            if (e.getSQLState() != null && e.getSQLState().startsWith("23")) {
                return false;
            }
            throw e;
        }
    }

    private static boolean release(Connection c, UUID player, UUID txId) throws SQLException {
        try (var statement = c.prepareStatement("DELETE FROM settlement_grants WHERE player_uuid = ? AND tx_id = ?")) {
            statement.setString(1, player.toString());
            statement.setString(2, txId.toString());
            return statement.executeUpdate() == 1;
        }
    }
}
