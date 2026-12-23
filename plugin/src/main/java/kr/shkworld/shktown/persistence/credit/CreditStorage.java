package kr.shkworld.shktown.persistence.credit;

import kr.shkworld.shktown.core.credit.CreditTypes.Entry;
import kr.shkworld.shktown.core.credit.CreditTypes.Kind;
import kr.shkworld.shktown.core.credit.CreditTypes.Outcome;
import kr.shkworld.shktown.core.credit.CreditTypes.Result;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 크레딧 지갑 장부. 모든 변경은 호출자가 연 DB 트랜잭션 안에서 한다 ({@code JdbcTransaction}). 그래서 크레딧 차감과
 * 상품 지급(예: 창고 확장)을 한 트랜잭션으로 묶을 수 있다.
 *
 * <p>동시성: 지갑 행을 배타 잠금한 뒤 잔액·참조를 확인한다. 같은 {@code refKey}는 지갑마다 한 번만 반영된다 (멱등).
 */
public final class CreditStorage {
    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/credit_wallets.sql", "/db/credit_entries.sql"));
    }

    /** 지갑이 없으면 0. */
    public long balance(Connection c, UUID player) throws SQLException {
        return read(c, player, "SELECT balance FROM credit_wallets WHERE player_uuid = ?");
    }

    public Result grant(Connection c, UUID player, long amount, Kind kind, String refKey, String actor, String note,
                        long now) throws SQLException {
        requireAmount(amount);
        return apply(c, player, amount, kind, refKey, actor, note, now);
    }

    /** 잔액이 모자라면 아무것도 바꾸지 않고 INSUFFICIENT. */
    public Result spend(Connection c, UUID player, long amount, Kind kind, String refKey, String actor, String note,
                        long now) throws SQLException {
        requireAmount(amount);
        return apply(c, player, -amount, kind, refKey, actor, note, now);
    }

    /** 이 참조로 반영된 항목이 있는가 (예: 한 번 사면 계속 쓰는 상품을 이미 샀는지). */
    public boolean recorded(Connection c, UUID player, String refKey) throws SQLException {
        return refExists(c, player, refKey);
    }

    /** 최근 항목이 먼저. */
    public List<Entry> recent(Connection c, UUID player, int limit) throws SQLException {
        var entries = new ArrayList<Entry>();
        try (var statement = c.prepareStatement("""
                SELECT entry_id, delta, balance_after, kind, ref_key, actor, note, created_at
                FROM credit_entries WHERE player_uuid = ? ORDER BY entry_id DESC LIMIT ?""")) {
            statement.setString(1, player.toString());
            statement.setInt(2, limit);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    entries.add(new Entry(rows.getLong(1), rows.getLong(2), rows.getLong(3),
                            Kind.valueOf(rows.getString(4)), rows.getString(5), rows.getString(6), rows.getString(7),
                            rows.getLong(8)));
                }
            }
        }
        return entries;
    }

    private Result apply(Connection c, UUID player, long delta, Kind kind, String refKey, String actor, String note,
                         long now) throws SQLException {
        if (c.getAutoCommit()) {
            throw new IllegalStateException("크레딧 변경에는 트랜잭션이 필요합니다.");
        }
        long current = lock(c, player);
        if (refKey != null && refExists(c, player, refKey)) {
            return new Result(Outcome.DUPLICATE, current);
        }
        long next;
        try {
            next = Math.addExact(current, delta);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("잔액 범위를 넘습니다.");
        }
        if (next < 0) {
            return new Result(Outcome.INSUFFICIENT, current);
        }
        try (var statement = c.prepareStatement("UPDATE credit_wallets SET balance = ? WHERE player_uuid = ?")) {
            statement.setLong(1, next);
            statement.setString(2, player.toString());
            statement.executeUpdate();
        }
        try (var statement = c.prepareStatement("""
                INSERT INTO credit_entries (player_uuid, delta, balance_after, kind, ref_key, actor, note, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")) {
            statement.setString(1, player.toString());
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

    /**
     * 지갑 행을 만들면서(있으면 그대로) 배타 잠금하고 잔액을 읽는다. INSERT IGNORE는 중복 키에 공유 잠금을 걸어 동시
     * 요청끼리 교착될 수 있으므로 ON DUPLICATE KEY UPDATE를 쓴다.
     */
    private long lock(Connection c, UUID player) throws SQLException {
        try (var statement = c.prepareStatement("""
                INSERT INTO credit_wallets (player_uuid, balance) VALUES (?, 0)
                ON DUPLICATE KEY UPDATE balance = balance""")) {
            statement.setString(1, player.toString());
            statement.executeUpdate();
        }
        return read(c, player, "SELECT balance FROM credit_wallets WHERE player_uuid = ? FOR UPDATE");
    }

    private static long read(Connection c, UUID player, String sql) throws SQLException {
        try (var statement = c.prepareStatement(sql)) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0;
            }
        }
    }

    private boolean refExists(Connection c, UUID player, String refKey) throws SQLException {
        // 잠금 읽기를 쓰지 않는다: 없는 키의 FOR UPDATE는 InnoDB gap lock으로 다른 플레이어와 교착할 수 있다.
        // 지갑 행 잠금 뒤의 첫 조회라 최신 커밋이 보이고, 그렇지 않아도 UNIQUE(player_uuid, ref_key)가 중복을 막는다.
        try (var statement = c.prepareStatement(
                "SELECT 1 FROM credit_entries WHERE player_uuid = ? AND ref_key = ?")) {
            statement.setString(1, player.toString());
            statement.setString(2, refKey);
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static void requireAmount(long amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("금액은 1 이상이어야 합니다: " + amount);
        }
    }
}
