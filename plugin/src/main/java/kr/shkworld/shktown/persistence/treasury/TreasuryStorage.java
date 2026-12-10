package kr.shkworld.shktown.persistence.treasury;

import kr.shkworld.shktown.core.treasury.TreasuryTypes;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Account;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Entry;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Kind;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Outcome;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Result;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 국고·기관 예산 장부 (S14). 모든 변경은 호출자가 연 DB 트랜잭션 안에서 한다 ({@code JdbcTransaction}):
 * 이 클래스는 commit/rollback을 하지 않으므로 거래 Journal 확정과 같은 트랜잭션에 묶을 수 있다.
 *
 * <p>동시성: 변경은 계정 행을 {@code SELECT ... FOR UPDATE}로 잠근 뒤 잔액·참조를 확인한다. 같은 계정의 변경은 직렬화되어
 * 갱신이 유실되거나 같은 참조가 두 번 반영되지 않는다.
 * 국고와 기관 계정은 적자(음수)를 제한 없이 허용한다. 계정 두 개를 잠글 때는 ID 순서로 잠가 교착을 피한다.
 * 같은 {@code refKey}는 계정마다 한 번만 반영된다 (멱등: 재시도·중복 호출이 안전).
 */
public final class TreasuryStorage {
    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/treasury_accounts.sql", "/db/treasury_entries.sql"));
        try (var connection = source.getConnection()) {
            allowDeficit(connection);
            ensureAccount(connection, TreasuryTypes.STATE, "국고", System.currentTimeMillis());
        }
    }

    /** S14 스키마의 {@code balance >= 0} 제약을 없앤다 (적자 허용). 제약이 없으면 아무것도 하지 않는다. */
    private static void allowDeficit(Connection c) throws SQLException {
        try (var statement = c.createStatement()) {
            boolean constrained;
            try (var rows = statement.executeQuery("""
                    SELECT 1 FROM information_schema.table_constraints
                    WHERE UPPER(constraint_schema) = UPPER(SCHEMA())
                      AND UPPER(constraint_name) = 'CHK_TREASURY_BALANCE'""")) {
                constrained = rows.next();
            }
            if (constrained) {
                statement.execute("ALTER TABLE treasury_accounts DROP CONSTRAINT chk_treasury_balance");
            }
        }
    }

    /** 계정이 없으면 만든다 (이름은 처음 만들 때만 정해진다). 새로 만들었으면 true. */
    public boolean ensureAccount(Connection c, String id, String name, long now) throws SQLException {
        TreasuryTypes.requireAccountId(id);
        try (var statement = c.prepareStatement(
                "INSERT IGNORE INTO treasury_accounts (account_id, display_name, balance, created_at) VALUES (?, ?, 0, ?)")) {
            statement.setString(1, id);
            statement.setString(2, name);
            statement.setLong(3, now);
            return statement.executeUpdate() == 1;
        }
    }

    public Optional<Account> find(Connection c, String id) throws SQLException {
        try (var statement = c.prepareStatement(
                "SELECT account_id, display_name, balance FROM treasury_accounts WHERE account_id = ?")) {
            statement.setString(1, id);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(new Account(rows.getString(1), rows.getString(2), rows.getLong(3)))
                        : Optional.empty();
            }
        }
    }

    public List<Account> list(Connection c) throws SQLException {
        var accounts = new ArrayList<Account>();
        try (var statement = c.prepareStatement(
                "SELECT account_id, display_name, balance FROM treasury_accounts ORDER BY account_id");
             var rows = statement.executeQuery()) {
            while (rows.next()) {
                accounts.add(new Account(rows.getString(1), rows.getString(2), rows.getLong(3)));
            }
        }
        return accounts;
    }

    /** 수입. {@code refKey}가 있으면 같은 참조는 한 번만 반영한다 (예: 거래 ID). */
    public Result deposit(Connection c, String account, long amount, Kind kind, String refKey, String actor, String note,
                          long now) throws SQLException {
        requireAmount(amount);
        return apply(c, account, amount, kind, refKey, actor, note, now);
    }

    /** 지출. 잔액이 모자라도 지출하고 적자로 남긴다. */
    public Result withdraw(Connection c, String account, long amount, Kind kind, String refKey, String actor, String note,
                           long now) throws SQLException {
        requireAmount(amount);
        return apply(c, account, -amount, kind, refKey, actor, note, now);
    }

    /**
     * 계정 간 이체. 보내는 쪽은 적자가 될 수 있다. 한쪽만 반영되는 일이 없도록 호출자는 하나의
     * 트랜잭션 안에서 부른다. {@code refKey}는 양쪽 항목에 "-out"/"-in"을 붙여 기록한다.
     */
    public Result transfer(Connection c, String from, String to, long amount, String refKey, String actor, String note,
                           long now) throws SQLException {
        requireAmount(amount);
        if (from.equals(to)) {
            throw new IllegalArgumentException("같은 계정으로 이체할 수 없습니다.");
        }
        requireTransaction(c);
        // 교착 방지: 항상 ID 순서로 잠근다.
        var first = from.compareTo(to) < 0 ? from : to;
        var second = first.equals(from) ? to : from;
        if (lock(c, first).isEmpty() || lock(c, second).isEmpty()) {
            return new Result(Outcome.NO_ACCOUNT, 0);
        }
        var out = apply(c, from, -amount, Kind.TRANSFER_OUT, refKey == null ? null : refKey + "-out", actor, note, now);
        if (!out.applied()) {
            return out;
        }
        apply(c, to, amount, Kind.TRANSFER_IN, refKey == null ? null : refKey + "-in", actor, note, now);
        return out;
    }

    public List<Entry> recent(Connection c, String account, int limit) throws SQLException {
        var entries = new ArrayList<Entry>();
        try (var statement = c.prepareStatement("""
                SELECT entry_id, account_id, delta, balance_after, kind, ref_key, actor, note, created_at
                FROM treasury_entries WHERE account_id = ? ORDER BY entry_id DESC LIMIT ?""")) {
            statement.setString(1, account);
            statement.setInt(2, limit);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    entries.add(new Entry(rows.getLong(1), rows.getString(2), rows.getLong(3), rows.getLong(4),
                            Kind.valueOf(rows.getString(5)), rows.getString(6), rows.getString(7), rows.getString(8),
                            rows.getLong(9)));
                }
            }
        }
        return entries;
    }

    private Result apply(Connection c, String account, long delta, Kind kind, String refKey, String actor, String note,
                         long now) throws SQLException {
        requireTransaction(c);
        var balance = lock(c, account);
        if (balance.isEmpty()) {
            return new Result(Outcome.NO_ACCOUNT, 0);
        }
        long current = balance.get();
        if (refKey != null && refExists(c, account, refKey)) {
            return new Result(Outcome.DUPLICATE, current);
        }
        long next;
        try {
            next = Math.addExact(current, delta);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("잔액 범위를 넘습니다.");
        }
        try (var statement = c.prepareStatement("UPDATE treasury_accounts SET balance = ? WHERE account_id = ?")) {
            statement.setLong(1, next);
            statement.setString(2, account);
            statement.executeUpdate();
        }
        try (var statement = c.prepareStatement("""
                INSERT INTO treasury_entries (account_id, delta, balance_after, kind, ref_key, actor, note, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")) {
            statement.setString(1, account);
            statement.setLong(2, delta);
            statement.setLong(3, next);
            statement.setString(4, kind.name());
            statement.setString(5, refKey);
            statement.setString(6, actor);
            statement.setString(7, note == null || note.length() <= 200 ? note : note.substring(0, 200));
            statement.setLong(8, now);
            statement.executeUpdate();
        }
        return new Result(Outcome.APPLIED, next);
    }

    /** 계정 행을 잠그고 잔액을 읽는다. 계정이 없으면 비어 있다. */
    private Optional<Long> lock(Connection c, String account) throws SQLException {
        try (var statement = c.prepareStatement("SELECT balance FROM treasury_accounts WHERE account_id = ? FOR UPDATE")) {
            statement.setString(1, account);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(rows.getLong(1)) : Optional.empty();
            }
        }
    }

    private boolean refExists(Connection c, String account, String refKey) throws SQLException {
        try (var statement = c.prepareStatement(
                "SELECT 1 FROM treasury_entries WHERE account_id = ? AND ref_key = ?")) {
            statement.setString(1, account);
            statement.setString(2, refKey);
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    /** FOR UPDATE 잠금과 이체의 원자성은 트랜잭션 안에서만 성립한다. */
    private static void requireTransaction(Connection c) throws SQLException {
        if (c.getAutoCommit()) {
            throw new IllegalStateException("국고 장부 변경에는 트랜잭션이 필요합니다.");
        }
    }

    private static void requireAmount(long amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("금액은 1 이상이어야 합니다: " + amount);
        }
    }
}
