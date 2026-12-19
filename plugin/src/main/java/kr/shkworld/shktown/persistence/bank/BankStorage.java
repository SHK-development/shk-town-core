package kr.shkworld.shktown.persistence.bank;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 은행 저장소 (bank.md 2~3장): 돈 이동 장부({@code money_ledger}), 장부상 잔액({@code money_ledger_balance}),
 * 송금 행({@code bank_transfers}). 쓰기는 모두 호출자가 연 DB 트랜잭션 안에서 한다.
 *
 * <p>장부는 표시용이다. 돈의 진실은 Provider(MeowEco) 잔액과 거래 기록({@code economy_transactions})에 있다.
 * 장부상 잔액은 "기타 입출금" 감지(BANK-REQ-012)에만 쓴다.
 */
public final class BankStorage {
    /** 장부 한 줄. kind는 {@link kr.shkworld.shktown.core.bank.LedgerKind} 이름(모르는 값도 그대로 읽는다). */
    public record Entry(UUID player, String kind, BigDecimal amount, String counterpart, String ref, String memo,
                        long createdAt) {
        /** 열 길이 money_ledger.memo VARCHAR(200). 운영진 지급 메모 등 자유 입력은 자른다 (MySQL strict 모드 오류 방지). */
        public static final int MEMO_MAX = 200;

        public Entry {
            if (memo != null && memo.length() > MEMO_MAX) {
                memo = memo.substring(0, MEMO_MAX);
            }
        }
    }

    public record Transfer(UUID txId, UUID sender, UUID receiver, String receiverName, long amount, long fee,
                           long day, long createdAt) {}

    /** 끝나지 않은 송금 (운영진 목록). holdReason이 null이면 아직 진행 중이거나 점검 전이다. */
    public record Pending(Transfer transfer, String holdReason, int lastSeq) {}

    /** 접속 때 알릴 부재 중 받은 송금 합계. */
    public record Unnotified(int count, long total) {}

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/money_ledger.sql", "/db/money_ledger_balance.sql", "/db/bank_transfers.sql"));
    }

    /**
     * 장부에 한 줄을 쓴다. 장부상 잔액은 기준을 잡은 사람만 움직인다. 잔액 행을 먼저 갱신(잠금)해 차이 감지
     * ({@link #reconcile})와 같은 순서로 잠근다.
     */
    public void append(Connection c, Entry entry) throws SQLException {
        requireTransaction(c);
        try (var statement = c.prepareStatement(
                "UPDATE money_ledger_balance SET balance = balance + ?, updated_at = ? WHERE player_uuid = ?")) {
            statement.setBigDecimal(1, entry.amount());
            statement.setLong(2, entry.createdAt());
            statement.setString(3, entry.player().toString());
            statement.executeUpdate();
        }
        insert(c, entry);
    }

    /** 장부상 잔액 (잠금 없이 읽는다, GM 조회용). 한 번도 기준이 잡힌 적이 없으면 비어 있다. */
    public Optional<BigDecimal> ledgerBalance(Connection c, UUID player) throws SQLException {
        try (var statement = c.prepareStatement("SELECT balance FROM money_ledger_balance WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(rows.getBigDecimal(1)) : Optional.empty();
            }
        }
    }

    /** 최근 줄이 먼저. */
    public List<Entry> recent(Connection c, UUID player, int limit) throws SQLException {
        var entries = new ArrayList<Entry>();
        try (var statement = c.prepareStatement("""
                SELECT kind, amount, counterpart, ref_key, memo, created_at FROM money_ledger
                WHERE player_uuid = ? ORDER BY entry_id DESC LIMIT ?""")) {
            statement.setString(1, player.toString());
            statement.setInt(2, limit);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    entries.add(new Entry(player, rows.getString(1), rows.getBigDecimal(2), rows.getString(3),
                            rows.getString(4), rows.getString(5), rows.getLong(6)));
                }
            }
        }
        return entries;
    }

    /**
     * 기타 입출금 감지 (BANK-REQ-012). 처음 보는 사람은 기록 없이 실제 잔액으로 기준만 잡는다. 끝나지 않은 Core 거래
     * (보낸 사람이거나 받는 사람인 송금, 그 밖의 INTENT 거래)가 있거나 since 이후에 바뀐 거래가 있으면 건너뛴다:
     * 앞의 것은 그 돈이 장부에 아직 없고, 뒤의 것은 잔액을 읽은 뒤 확정되어 장부와 잔액의 시점이 다를 수 있다.
     *
     * @param since 실제 잔액을 읽기 직전 시각
     * @return 남긴 OTHER 금액. 건너뛰었으면 비어 있고, 차이가 없으면 0
     */
    public Optional<BigDecimal> reconcile(Connection c, UUID player, BigDecimal actual, java.time.Instant since,
                                          String ref, long now) throws SQLException {
        requireTransaction(c);
        if (unfinished(c, player, since)) {
            return Optional.empty();
        }
        if (!baseline(c, player)) {
            try (var statement = c.prepareStatement(
                    "INSERT INTO money_ledger_balance (player_uuid, balance, updated_at) VALUES (?, ?, ?)")) {
                statement.setString(1, player.toString());
                statement.setBigDecimal(2, actual);
                statement.setLong(3, now);
                statement.executeUpdate();
                return Optional.of(BigDecimal.ZERO);
            } catch (SQLException e) {
                if (!integrityViolation(e)) {
                    throw e;
                }
                // 동시에 다른 감지가 기준을 만들었다. 아래에서 그 기준과 비교한다.
            }
        }
        BigDecimal expected;
        try (var statement = c.prepareStatement(
                "SELECT balance FROM money_ledger_balance WHERE player_uuid = ? FOR UPDATE")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                expected = rows.getBigDecimal(1);
            }
        }
        var diff = actual.subtract(expected);
        if (diff.signum() == 0) {
            return Optional.of(BigDecimal.ZERO);
        }
        insert(c, new Entry(player, "OTHER", diff, null, ref, null, now));
        try (var statement = c.prepareStatement(
                "UPDATE money_ledger_balance SET balance = ?, updated_at = ? WHERE player_uuid = ?")) {
            statement.setBigDecimal(1, actual);
            statement.setLong(2, now);
            statement.setString(3, player.toString());
            statement.executeUpdate();
        }
        return Optional.of(diff);
    }

    public void insertTransfer(Connection c, Transfer transfer) throws SQLException {
        requireTransaction(c);
        try (var statement = c.prepareStatement("""
                INSERT INTO bank_transfers (tx_id, sender_uuid, receiver_uuid, receiver_name, amount, fee, day_number,
                created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")) {
            statement.setString(1, transfer.txId().toString());
            statement.setString(2, transfer.sender().toString());
            statement.setString(3, transfer.receiver().toString());
            statement.setString(4, transfer.receiverName());
            statement.setLong(5, transfer.amount());
            statement.setLong(6, transfer.fee());
            statement.setLong(7, transfer.day());
            statement.setLong(8, transfer.createdAt());
            statement.executeUpdate();
        }
    }

    /** 그날 보낸 합계 (수수료 제외). 취소된 송금만 뺀다: 진행 중·보류도 센다 (BANK-REQ-008). */
    public long sentOn(Connection c, UUID sender, long day) throws SQLException {
        try (var statement = c.prepareStatement("""
                SELECT COALESCE(SUM(b.amount), 0) FROM bank_transfers b
                JOIN economy_transactions t ON t.tx_id = b.tx_id
                WHERE b.sender_uuid = ? AND b.day_number = ? AND t.state <> 'CANCELLED'""")) {
            statement.setString(1, sender.toString());
            statement.setLong(2, day);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0;
            }
        }
    }

    public Optional<Transfer> transfer(Connection c, UUID txId) throws SQLException {
        try (var statement = c.prepareStatement("""
                SELECT sender_uuid, receiver_uuid, receiver_name, amount, fee, day_number, created_at
                FROM bank_transfers WHERE tx_id = ?""")) {
            statement.setString(1, txId.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Transfer(txId, UUID.fromString(rows.getString(1)),
                        UUID.fromString(rows.getString(2)), rows.getString(3), rows.getLong(4), rows.getLong(5),
                        rows.getLong(6), rows.getLong(7)));
            }
        }
    }

    /** 끝나지 않은 송금, 오래된 것부터. */
    public List<Pending> pending(Connection c, int limit) throws SQLException {
        var list = new ArrayList<Pending>();
        try (var statement = c.prepareStatement("""
                SELECT b.tx_id, b.sender_uuid, b.receiver_uuid, b.receiver_name, b.amount, b.fee, b.day_number,
                b.created_at, t.hold_reason, t.last_seq FROM bank_transfers b
                JOIN economy_transactions t ON t.tx_id = b.tx_id
                WHERE t.state = 'INTENT' ORDER BY b.created_at LIMIT ?""")) {
            statement.setInt(1, limit);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    var transfer = new Transfer(UUID.fromString(rows.getString(1)), UUID.fromString(rows.getString(2)),
                            UUID.fromString(rows.getString(3)), rows.getString(4), rows.getLong(5), rows.getLong(6),
                            rows.getLong(7), rows.getLong(8));
                    list.add(new Pending(transfer, rows.getString(9), rows.getInt(10)));
                }
            }
        }
        return list;
    }

    /** 보류된 송금 수 (시작 경고·운영진 접속 알림). */
    public int countHeld(Connection c) throws SQLException {
        try (var statement = c.prepareStatement("""
                SELECT COUNT(*) FROM bank_transfers b JOIN economy_transactions t ON t.tx_id = b.tx_id
                WHERE t.state = 'INTENT' AND t.hold_reason IS NOT NULL""");
             var rows = statement.executeQuery()) {
            return rows.next() ? rows.getInt(1) : 0;
        }
    }

    /** 최근 송금을 받은 사람 이름 (확정된 것만, 사람마다 한 번, 최근순). */
    public List<String> recentReceivers(Connection c, UUID sender, int limit) throws SQLException {
        var names = new ArrayList<String>();
        try (var statement = c.prepareStatement("""
                SELECT b.receiver_uuid, MAX(b.receiver_name), MAX(b.created_at) AS last_at FROM bank_transfers b
                JOIN economy_transactions t ON t.tx_id = b.tx_id
                WHERE b.sender_uuid = ? AND t.state = 'CONFIRMED'
                GROUP BY b.receiver_uuid ORDER BY last_at DESC LIMIT ?""")) {
            statement.setString(1, sender.toString());
            statement.setInt(2, limit);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    names.add(rows.getString(2));
                }
            }
        }
        return names;
    }

    /** 받은 사람이 접속해 있어 바로 알렸거나, 접속 때 알렸음을 기록한다. */
    public void markNotified(Connection c, UUID txId) throws SQLException {
        try (var statement = c.prepareStatement("UPDATE bank_transfers SET notified = TRUE WHERE tx_id = ?")) {
            statement.setString(1, txId.toString());
            statement.executeUpdate();
        }
    }

    /** 부재 중 받은 확정 송금을 세고 알림 완료로 바꾼다 (접속 때 한 번). */
    public Unnotified takeUnnotified(Connection c, UUID receiver) throws SQLException {
        requireTransaction(c);
        var ids = new ArrayList<String>();
        long total = 0;
        try (var statement = c.prepareStatement("""
                SELECT b.tx_id, b.amount FROM bank_transfers b JOIN economy_transactions t ON t.tx_id = b.tx_id
                WHERE b.receiver_uuid = ? AND b.notified = FALSE AND t.state = 'CONFIRMED'""")) {
            statement.setString(1, receiver.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    ids.add(rows.getString(1));
                    total += rows.getLong(2);
                }
            }
        }
        for (var id : ids) {
            markNotified(c, UUID.fromString(id));
        }
        return new Unnotified(ids.size(), total);
    }

    private static void insert(Connection c, Entry entry) throws SQLException {
        try (var statement = c.prepareStatement("""
                INSERT INTO money_ledger (player_uuid, kind, amount, counterpart, ref_key, memo, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)""")) {
            statement.setString(1, entry.player().toString());
            statement.setString(2, entry.kind());
            statement.setBigDecimal(3, entry.amount());
            statement.setString(4, entry.counterpart());
            statement.setString(5, entry.ref());
            statement.setString(6, entry.memo());
            statement.setLong(7, entry.createdAt());
            statement.executeUpdate();
        }
    }

    private static boolean baseline(Connection c, UUID player) throws SQLException {
        try (var statement = c.prepareStatement("SELECT 1 FROM money_ledger_balance WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static boolean unfinished(Connection c, UUID player, java.time.Instant since) throws SQLException {
        // 거래 기록의 시각은 UTC LocalDateTime으로 저장된다 (EconomyTransactionRepository.utc).
        var after = java.time.LocalDateTime.ofInstant(since, java.time.ZoneOffset.UTC);
        try (var statement = c.prepareStatement("""
                SELECT 1 FROM economy_transactions WHERE player_uuid = ? AND (state = 'INTENT' OR updated_at >= ?)
                UNION ALL
                SELECT 1 FROM bank_transfers b JOIN economy_transactions t ON t.tx_id = b.tx_id
                WHERE b.receiver_uuid = ? AND (t.state = 'INTENT' OR t.updated_at >= ?)""")) {
            statement.setString(1, player.toString());
            statement.setObject(2, after);
            statement.setString(3, player.toString());
            statement.setObject(4, after);
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static boolean integrityViolation(SQLException e) {
        return e.getSQLState() != null && e.getSQLState().startsWith("23");
    }

    private static void requireTransaction(Connection c) throws SQLException {
        if (c.getAutoCommit()) {
            throw new IllegalStateException("은행 장부 변경에는 트랜잭션이 필요합니다.");
        }
    }
}
