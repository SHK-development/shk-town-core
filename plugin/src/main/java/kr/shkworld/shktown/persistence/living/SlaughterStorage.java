package kr.shkworld.shktown.persistence.living;

import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/**
 * 도축 입장권·추가 도전권 잔액과 일일 구매·입장 횟수 (slaughter.md 4장). 모든 변경은 조건부 UPDATE이며 한 작업은
 * 한 DB 트랜잭션이다: 제한 초과·잔액 부족이면 아무것도 바꾸지 않는다. 메인 스레드에서 호출하지 않는다.
 *
 * <p>입장권은 거래·공유할 수 없도록 아이템이 아닌 DB 잔액이다 (개발자 T3). 만료 없음 (POLICIES-POL-035).
 */
public final class SlaughterStorage {
    static final String TICKET_BUY = "TICKET_BUY";
    static final String ENTRY = "ENTRY";

    /** 입장 결과. DAILY·PASS만 성공이며 입장권을 이미 차감했다. */
    public enum Entry { DAILY, PASS, NO_TICKETS, NO_ENTRIES }

    /** 오늘 기준 잔액과 사용량. */
    public record Wallet(int tickets, int passes, int entriesToday, int basicBoughtToday) {}

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/slaughter_wallets.sql", "/db/slaughter_daily.sql"));
    }

    public Wallet wallet(Connection connection, UUID id, long day) throws SQLException {
        int tickets = 0;
        int passes = 0;
        try (var statement = connection.prepareStatement(
                "SELECT tickets, passes FROM slaughter_wallets WHERE player_uuid = ?")) {
            statement.setString(1, id.toString());
            try (var rows = statement.executeQuery()) {
                if (rows.next()) {
                    tickets = rows.getInt(1);
                    passes = rows.getInt(2);
                }
            }
        }
        return new Wallet(tickets, passes, used(connection, id, ENTRY, day), used(connection, id, TICKET_BUY, day));
    }

    /**
     * 입장권 구매 기록. basic이면 오늘 기본 구매 한도(basicLimit) 안에서만 성공한다. 돈 출금은 호출자가 이 기록이
     * 성공한 뒤 메인 스레드에서 하고, 출금이 실패하면 {@link #revokeTickets}로 되돌린다 (일일 납품과 같은 예약 → 보상 순서).
     */
    public boolean grantTickets(Connection connection, UUID id, int amount, boolean basic, long day, int basicLimit)
            throws SQLException {
        positive(amount);
        return JdbcTransaction.run(connection, c -> {
            if (basic && !reserveDaily(c, id, TICKET_BUY, day, amount, basicLimit)) {
                return false;
            }
            ensureWallet(c, id);
            update(c, "UPDATE slaughter_wallets SET tickets = tickets + ? WHERE player_uuid = ?", amount, id.toString());
            return true;
        });
    }

    /** {@link #grantTickets}의 보상. 그 사이 입장권을 써서 잔액이 모자라면 false이며 아무것도 바꾸지 않는다. */
    public boolean revokeTickets(Connection connection, UUID id, int amount, boolean basic, long day) throws SQLException {
        positive(amount);
        return JdbcTransaction.run(connection, c -> {
            if (update(c, "UPDATE slaughter_wallets SET tickets = tickets - ? WHERE player_uuid = ? AND tickets >= ?",
                    amount, id.toString(), amount) != 1) {
                return false;
            }
            if (basic) {
                releaseDaily(c, id, TICKET_BUY, day, amount);
            }
            return true;
        });
    }

    /**
     * 입장: 입장권 tickets장을 차감하고, 오늘 입장 횟수가 dailyLimit 미만이면 그 횟수를, 아니면 추가 도전권 1장을
     * 쓴다 (추가 도전에도 일반 입장권이 필요하다, 개발자 2026-12-09). 실패하면 아무것도 바꾸지 않는다.
     */
    public Entry enter(Connection connection, UUID id, long day, int tickets, int dailyLimit) throws SQLException {
        positive(tickets);
        return JdbcTransaction.run(connection, c -> {
            if (update(c, "UPDATE slaughter_wallets SET tickets = tickets - ? WHERE player_uuid = ? AND tickets >= ?",
                    tickets, id.toString(), tickets) != 1) {
                return Entry.NO_TICKETS;
            }
            if (reserveDaily(c, id, ENTRY, day, 1, dailyLimit)) {
                return Entry.DAILY;
            }
            if (update(c, "UPDATE slaughter_wallets SET passes = passes - 1 WHERE player_uuid = ? AND passes >= 1",
                    id.toString()) == 1) {
                return Entry.PASS;
            }
            c.rollback();
            return Entry.NO_ENTRIES;
        });
    }

    /** 입장권이 아이템이라 DB에는 일일 구매량만 기록한다. 한도 안이면 true. 출금 실패 시 {@link #releasePurchase}로 되돌린다. */
    public boolean recordPurchase(Connection connection, UUID id, int amount, boolean basic, long day, int basicLimit)
            throws SQLException {
        positive(amount);
        return !basic || JdbcTransaction.run(connection, c -> reserveDaily(c, id, TICKET_BUY, day, amount, basicLimit));
    }

    public void releasePurchase(Connection connection, UUID id, int amount, boolean basic, long day) throws SQLException {
        positive(amount);
        if (basic) {
            JdbcTransaction.run(connection, c -> {
                releaseDaily(c, id, TICKET_BUY, day, amount);
                return null;
            });
        }
    }

    /** 입장 횟수(오늘 한도 또는 추가 도전권 1장)만 쓴다. 입장권 아이템은 호출자가 따로 차감한다. */
    public Entry enterSlot(Connection connection, UUID id, long day, int dailyLimit) throws SQLException {
        return JdbcTransaction.run(connection, c -> {
            if (reserveDaily(c, id, ENTRY, day, 1, dailyLimit)) {
                return Entry.DAILY;
            }
            if (update(c, "UPDATE slaughter_wallets SET passes = passes - 1 WHERE player_uuid = ? AND passes >= 1",
                    id.toString()) == 1) {
                return Entry.PASS;
            }
            return Entry.NO_ENTRIES;
        });
    }

    /** 입장 직후(텔레포트·생성 전) 실패를 되돌린다. 세션이 시작된 뒤에는 부르지 않는다 (환불 없음, 기획 §3.라.e). */
    public void cancelEntry(Connection connection, UUID id, long day, int tickets, Entry used) throws SQLException {
        if (used != Entry.DAILY && used != Entry.PASS) {
            throw new IllegalArgumentException("성공한 입장만 되돌릴 수 있습니다: " + used);
        }
        JdbcTransaction.run(connection, c -> {
            ensureWallet(c, id);
            update(c, "UPDATE slaughter_wallets SET tickets = tickets + ? WHERE player_uuid = ?", tickets, id.toString());
            if (used == Entry.DAILY) {
                releaseDaily(c, id, ENTRY, day, 1);
            } else {
                update(c, "UPDATE slaughter_wallets SET passes = passes + 1 WHERE player_uuid = ?", id.toString());
            }
            return null;
        });
    }

    /**
     * 운영진: 오늘 도축장 입장 사용 횟수만 0으로 되돌린다. 초기화 전 사용 횟수를 돌려준다 (기록 없음 = 0).
     * 추가 도전권·입장권 잔액과 입장권 구매 횟수는 건드리지 않는다. 이전 날 기록은 어차피 다음 입장 때 새 날로 바뀐다.
     */
    public int resetEntries(Connection connection, UUID id, long day) throws SQLException {
        return JdbcTransaction.run(connection, c -> {
            int before = 0;
            try (var statement = c.prepareStatement(
                    "SELECT used FROM slaughter_daily WHERE player_uuid = ? AND kind = ? AND day_number = ? FOR UPDATE")) {
                statement.setString(1, id.toString());
                statement.setString(2, ENTRY);
                statement.setLong(3, day);
                try (var rows = statement.executeQuery()) {
                    if (rows.next()) {
                        before = rows.getInt(1);
                    }
                }
            }
            update(c, "UPDATE slaughter_daily SET used = 0 WHERE player_uuid = ? AND kind = ? AND day_number = ?",
                    id.toString(), ENTRY, day);
            return before;
        });
    }

    /** 운영진 추가 도전권 지급. 지급 후 잔액. */
    public int addPasses(Connection connection, UUID id, int amount) throws SQLException {
        return JdbcTransaction.run(connection, c -> addPassesIn(c, id, amount));
    }

    /**
     * 추가 도전권 지급을 호출자의 트랜잭션 안에서 한다 (크레딧 상점: CD 차감과 함께 커밋·롤백). 지급 후 잔액.
     * 테이블은 호출자가 {@link #initialize}로 준비한다.
     */
    public int addPassesIn(Connection c, UUID id, int amount) throws SQLException {
        positive(amount);
        ensureWallet(c, id);
        update(c, "UPDATE slaughter_wallets SET passes = passes + ? WHERE player_uuid = ?", amount, id.toString());
        try (var statement = c.prepareStatement("SELECT passes FROM slaughter_wallets WHERE player_uuid = ?")) {
            statement.setString(1, id.toString());
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    /**
     * 하루 사용량을 amount만큼 늘린다. 다른 날 기록이면 새 날로 바꾸고 amount부터 센다. 한도를 넘거나 기록된 날보다
     * 이전 날(시계 역행)이면 0행이며 false다. 판정과 증가가 한 UPDATE라 동시 요청에서도 한도를 넘지 않는다.
     */
    private static boolean reserveDaily(Connection c, UUID id, String kind, long day, int amount, int limit)
            throws SQLException {
        if (amount > limit) {
            return false;
        }
        update(c, """
                INSERT INTO slaughter_daily (player_uuid, kind, day_number, used) VALUES (?, ?, -1, 0)
                ON DUPLICATE KEY UPDATE day_number = slaughter_daily.day_number
                """, id.toString(), kind);
        // used를 먼저 계산한다 (MySQL은 SET을 왼쪽부터 적용하므로 day_number는 아직 이전 값).
        return update(c, """
                UPDATE slaughter_daily
                SET used = CASE WHEN day_number = ? THEN used + ? ELSE ? END, day_number = ?
                WHERE player_uuid = ? AND kind = ? AND (day_number < ? OR (day_number = ? AND used + ? <= ?))
                """, day, amount, amount, day, id.toString(), kind, day, day, amount, limit) == 1;
    }

    private static void releaseDaily(Connection c, UUID id, String kind, long day, int amount) throws SQLException {
        update(c, """
                UPDATE slaughter_daily SET used = used - ?
                WHERE player_uuid = ? AND kind = ? AND day_number = ? AND used >= ?
                """, amount, id.toString(), kind, day, amount);
    }

    private static int used(Connection c, UUID id, String kind, long day) throws SQLException {
        try (var statement = c.prepareStatement(
                "SELECT used FROM slaughter_daily WHERE player_uuid = ? AND kind = ? AND day_number = ?")) {
            statement.setString(1, id.toString());
            statement.setString(2, kind);
            statement.setLong(3, day);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getInt(1) : 0;
            }
        }
    }

    private static void ensureWallet(Connection c, UUID id) throws SQLException {
        update(c, """
                INSERT INTO slaughter_wallets (player_uuid, tickets, passes) VALUES (?, 0, 0)
                ON DUPLICATE KEY UPDATE tickets = slaughter_wallets.tickets
                """, id.toString());
    }

    private static void positive(int amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("수량은 양수여야 합니다: " + amount);
        }
    }

    private static int update(Connection connection, String sql, Object... args) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < args.length; index++) {
                statement.setObject(index + 1, args[index]);
            }
            return statement.executeUpdate();
        }
    }
}
